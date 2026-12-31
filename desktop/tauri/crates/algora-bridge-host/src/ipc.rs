use std::fmt;
use std::io::{self, BufRead, Read, Write};
use std::path::{Path, PathBuf};

pub const MAX_IPC_LINE_BYTES: usize = 16 * 1024;
pub const MAX_TOKEN_FILE_BYTES: usize = 256;
pub const CONTROL_TOKEN_NAME: &str = "bridge-control.token";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum IpcError {
    Offline(String),
    Security(String),
    Io(String),
    LineTooLong,
}

impl fmt::Display for IpcError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Offline(msg) => write!(f, "aplicación fuera de línea: {msg}"),
            Self::Security(msg) => write!(f, "validación de seguridad IPC fallida: {msg}"),
            Self::Io(msg) => write!(f, "error IPC: {msg}"),
            Self::LineTooLong => write!(f, "línea IPC excede el límite"),
        }
    }
}

impl std::error::Error for IpcError {}

pub fn default_socket_path() -> Option<PathBuf> {
    if let Ok(explicit) = std::env::var("ALGORA_BRIDGE_SOCK") {
        let trimmed = explicit.trim();
        if !trimmed.is_empty() {
            return Some(PathBuf::from(trimmed));
        }
    }
    if let Ok(runtime) = std::env::var("XDG_RUNTIME_DIR") {
        let trimmed = runtime.trim();
        if !trimmed.is_empty() {
            return Some(PathBuf::from(trimmed).join("algora-desktop").join("bridge.sock"));
        }
    }
    let home = std::env::var("HOME").ok()?;
    let trimmed = home.trim();
    if trimmed.is_empty() {
        return None;
    }
    Some(
        PathBuf::from(trimmed)
            .join(".cache")
            .join("algora-desktop")
            .join("bridge.sock"),
    )
}

/// Lee una línea NDJSON acotada (sin consumir memoria ilimitada ante emisor hostil).
pub fn read_bounded_line<R: BufRead>(reader: &mut R, max_bytes: usize) -> Result<Option<Vec<u8>>, IpcError> {
    let mut out = Vec::new();
    loop {
        let available = reader.fill_buf().map_err(|e| IpcError::Io(e.to_string()))?;
        if available.is_empty() {
            if out.is_empty() {
                return Ok(None);
            }
            return Ok(Some(out));
        }
        if let Some(pos) = available.iter().position(|&b| b == b'\n') {
            if out.len() + pos > max_bytes {
                return Err(IpcError::LineTooLong);
            }
            out.extend_from_slice(&available[..pos]);
            reader.consume(pos + 1);
            if out.last() == Some(&b'\r') {
                out.pop();
            }
            return Ok(Some(out));
        }
        let len = available.len();
        if out.len() + len > max_bytes {
            return Err(IpcError::LineTooLong);
        }
        out.extend_from_slice(available);
        reader.consume(len);
    }
}

#[cfg(unix)]
pub mod unix {
    use super::*;
    use std::fs::OpenOptions;
    use std::os::unix::fs::{FileTypeExt, MetadataExt, OpenOptionsExt, PermissionsExt};
    use std::os::unix::net::UnixStream;
    use std::time::Duration;

    fn current_uid() -> u32 {
        unsafe { libc::geteuid() }
    }

    pub fn verify_private_dir(dir: &Path) -> Result<(), IpcError> {
        let meta = std::fs::symlink_metadata(dir)
            .map_err(|_| IpcError::Offline("directorio de socket ausente".to_string()))?;
        if meta.file_type().is_symlink() || !meta.is_dir() {
            return Err(IpcError::Security("directorio de socket no válido o symlink".to_string()));
        }
        if meta.uid() != current_uid() {
            return Err(IpcError::Security("propietario inesperado en directorio de socket".to_string()));
        }
        if meta.permissions().mode() & 0o077 != 0 {
            return Err(IpcError::Security("permisos inseguros en directorio de socket".to_string()));
        }
        Ok(())
    }

    pub fn verify_private_socket(sock_path: &Path) -> Result<(), IpcError> {
        let parent = sock_path
            .parent()
            .ok_or_else(|| IpcError::Security("ruta de socket sin directorio padre".to_string()))?;
        verify_private_dir(parent)?;
        let meta = std::fs::symlink_metadata(sock_path)
            .map_err(|_| IpcError::Offline("socket ausente".to_string()))?;
        if meta.file_type().is_symlink() || !meta.file_type().is_socket() {
            return Err(IpcError::Security("ruta no es un socket Unix regular".to_string()));
        }
        if meta.uid() != current_uid() {
            return Err(IpcError::Security("propietario inesperado en socket".to_string()));
        }
        if meta.permissions().mode() & 0o077 != 0 {
            return Err(IpcError::Security("permisos inseguros en socket".to_string()));
        }
        Ok(())
    }

    pub fn read_control_token(sock_path: &Path) -> Result<String, IpcError> {
        let parent = sock_path
            .parent()
            .ok_or_else(|| IpcError::Security("ruta de socket sin directorio padre".to_string()))?;
        let token_path = parent.join(CONTROL_TOKEN_NAME);
        let mut opts = OpenOptions::new();
        opts.read(true).custom_flags(libc::O_NOFOLLOW);
        let mut file = opts
            .open(&token_path)
            .map_err(|_| IpcError::Offline("token de control ausente".to_string()))?;
        let meta = file
            .metadata()
            .map_err(|e| IpcError::Io(e.to_string()))?;
        if !meta.is_file() || meta.nlink() != 1 || meta.uid() != current_uid() {
            return Err(IpcError::Security("archivo de token inválido".to_string()));
        }
        if meta.permissions().mode() & 0o077 != 0 {
            return Err(IpcError::Security("permisos inseguros en token de control".to_string()));
        }
        if meta.len() == 0 || meta.len() > MAX_TOKEN_FILE_BYTES as u64 {
            return Err(IpcError::Security("tamaño de token inválido".to_string()));
        }
        let mut buf = Vec::with_capacity(MAX_TOKEN_FILE_BYTES + 1);
        std::io::Read::by_ref(&mut file)
            .take((MAX_TOKEN_FILE_BYTES + 1) as u64)
            .read_to_end(&mut buf)
            .map_err(|e| IpcError::Io(e.to_string()))?;
        if buf.is_empty() || buf.len() > MAX_TOKEN_FILE_BYTES {
            return Err(IpcError::Security("tamaño de token fuera de límite".to_string()));
        }
        let token = String::from_utf8(buf)
            .map_err(|_| IpcError::Security("token no es UTF-8 válido".to_string()))?;
        let trimmed = token.trim();
        if trimmed.len() < 32 || !trimmed.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(IpcError::Security("formato de token inválido".to_string()));
        }
        Ok(trimmed.to_string())
    }

    #[cfg(target_os = "linux")]
    pub fn verify_peer_uid(stream: &UnixStream) -> Result<(), IpcError> {
        use std::os::unix::io::AsRawFd;
        let mut cred = libc::ucred {
            pid: 0,
            uid: u32::MAX,
            gid: u32::MAX,
        };
        let mut len = std::mem::size_of::<libc::ucred>() as libc::socklen_t;
        let rc = unsafe {
            libc::getsockopt(
                stream.as_raw_fd(),
                libc::SOL_SOCKET,
                libc::SO_PEERCRED,
                (&mut cred as *mut libc::ucred).cast(),
                &mut len,
            )
        };
        if rc != 0 || len as usize != std::mem::size_of::<libc::ucred>() {
            return Err(IpcError::Security("no se pudo verificar SO_PEERCRED".to_string()));
        }
        if cred.uid != current_uid() {
            return Err(IpcError::Security("UID del servidor IPC no coincide con el usuario actual".to_string()));
        }
        Ok(())
    }

    #[cfg(not(target_os = "linux"))]
    pub fn verify_peer_uid(_stream: &UnixStream) -> Result<(), IpcError> {
        Ok(())
    }

    pub fn connect_and_auth(sock_path: &Path, extension_id: &str) -> Result<UnixStream, IpcError> {
        verify_private_socket(sock_path)?;
        let token = read_control_token(sock_path)?;
        let mut stream = UnixStream::connect(sock_path)
            .map_err(|e| IpcError::Offline(e.to_string()))?;
        stream
            .set_read_timeout(Some(Duration::from_millis(250)))
            .map_err(|e| IpcError::Io(e.to_string()))?;
        stream
            .set_write_timeout(Some(Duration::from_secs(5)))
            .map_err(|e| IpcError::Io(e.to_string()))?;
        verify_peer_uid(&stream)?;
        let auth = serde_json::json!({
            "type": "AUTH",
            "protocolVersion": crate::protocol::PROTOCOL_VERSION,
            "token": token,
            "extensionId": extension_id,
        });
        let mut line = serde_json::to_vec(&auth).map_err(|e| IpcError::Io(e.to_string()))?;
        line.push(b'\n');
        stream
            .write_all(&line)
            .map_err(|e| IpcError::Io(e.to_string()))?;
        stream.flush().map_err(|e| IpcError::Io(e.to_string()))?;
        Ok(stream)
    }

    pub fn is_would_block(err: &io::Error) -> bool {
        matches!(err.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut)
    }
}
