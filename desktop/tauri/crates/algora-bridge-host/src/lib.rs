pub mod framing;
pub mod ipc;
pub mod protocol;

use crate::framing::{read_frame, write_frame, MAX_CONTROL_MSG_BYTES, MAX_DATA_MSG_BYTES};
use crate::protocol::{
    is_valid_extension_id, parse_backend_event, parse_client_message, validate_caller_origin_arg,
    ClientMessage, HostMessage, ProtocolError, PROTOCOL_VERSION,
};
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU16, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

#[derive(Debug, Clone)]
pub struct HostConfig {
    pub socket_path: Option<PathBuf>,
    pub caller_extension_id: Option<String>,
    pub allowed_extension_id: Option<String>,
}

impl HostConfig {
    pub fn from_args<I: IntoIterator<Item = String>>(args: I) -> Result<Self, String> {
        let mut socket_path = ipc::default_socket_path();
        let mut caller_extension_id = None;
        let mut allowed_extension_id = None;
        let mut socket_seen = false;
        let mut allowed_seen = false;
        let mut caller_seen = false;
        let mut iter = args.into_iter();
        while let Some(arg) = iter.next() {
            if arg == "--socket" {
                if socket_seen {
                    return Err("argumento duplicado: --socket".to_string());
                }
                let value = iter.next().ok_or_else(|| "falta valor para --socket".to_string())?;
                socket_path = Some(PathBuf::from(value));
                socket_seen = true;
            } else if let Some(value) = arg.strip_prefix("--socket=") {
                if socket_seen {
                    return Err("argumento duplicado: --socket".to_string());
                }
                socket_path = Some(PathBuf::from(value));
                socket_seen = true;
            } else if arg == "--allowed-extension-id" {
                if allowed_seen {
                    return Err("argumento duplicado: --allowed-extension-id".to_string());
                }
                let value = iter
                    .next()
                    .ok_or_else(|| "falta valor para --allowed-extension-id".to_string())?;
                if !is_valid_extension_id(&value) {
                    return Err("extension-id inválido".to_string());
                }
                allowed_extension_id = Some(value);
                allowed_seen = true;
            } else if let Some(value) = arg.strip_prefix("--allowed-extension-id=") {
                if allowed_seen {
                    return Err("argumento duplicado: --allowed-extension-id".to_string());
                }
                if !is_valid_extension_id(value) {
                    return Err("extension-id inválido".to_string());
                }
                allowed_extension_id = Some(value.to_string());
                allowed_seen = true;
            } else if arg.starts_with("chrome-extension://") {
                if caller_seen {
                    return Err("argumento duplicado: chrome-extension://".to_string());
                }
                match validate_caller_origin_arg(&arg) {
                    Some(id) => {
                        caller_extension_id = Some(id);
                        caller_seen = true;
                    }
                    None => return Err("origen de invocación de extensión inválido".to_string()),
                }
            }
        }
        if let (Some(caller), Some(allowed)) = (&caller_extension_id, &allowed_extension_id) {
            if caller != allowed {
                return Err("identificadores de extensión incompatibles".to_string());
            }
        }
        Ok(Self {
            socket_path,
            caller_extension_id,
            allowed_extension_id,
        })
    }
}

struct SharedState {
    shutdown: AtomicBool,
    app_online: AtomicBool,
    bridge_port: AtomicU16,
    extension_id: Mutex<Option<String>>,
    stdout: Mutex<BufWriter<io::Stdout>>,
}

impl SharedState {
    fn send(&self, msg: &HostMessage) -> Result<(), String> {
        let payload = serde_json::to_vec(msg).map_err(|e| e.to_string())?;
        let mut out = self.stdout.lock().map_err(|_| "stdout mutex poisoned".to_string())?;
        write_frame(&mut *out, &payload, MAX_DATA_MSG_BYTES).map_err(|e| e.to_string())
    }
}

pub fn handle_client_frame<W: Write>(
    raw: &[u8],
    config: &HostConfig,
    app_online: bool,
    bridge_port: Option<u16>,
    hello_authorized: bool,
    out: &mut W,
) -> Result<Option<String>, String> {
    let mut authorized_ext: Option<String> = None;
    let reply = match parse_client_message(raw) {
        Ok(ClientMessage::Hello {
            request_id,
            extension_id,
            ..
        }) => {
            let has_constraint =
                config.caller_extension_id.is_some() || config.allowed_extension_id.is_some();
            let caller_ok = config
                .caller_extension_id
                .as_deref()
                .map(|c| c == extension_id)
                .unwrap_or(true);
            let allow_ok = config
                .allowed_extension_id
                .as_deref()
                .map(|a| a == extension_id)
                .unwrap_or(true);
            if !has_constraint || !caller_ok || !allow_ok {
                HostMessage::error(
                    Some(request_id),
                    "extension_mismatch",
                    "Identificador de extensión no autorizado.",
                )
            } else {
                authorized_ext = Some(extension_id);
                HostMessage::HelloAck {
                    protocol_version: PROTOCOL_VERSION,
                    request_id,
                    app_online,
                    bridge_port: if app_online { bridge_port } else { None },
                    extension_authorized: true,
                }
            }
        }
        Ok(ClientMessage::Ping { request_id, .. }) => HostMessage::Pong {
            protocol_version: PROTOCOL_VERSION,
            request_id,
        },
        Ok(ClientMessage::GetStatus { request_id, .. }) => HostMessage::HelloAck {
            protocol_version: PROTOCOL_VERSION,
            request_id,
            app_online,
            bridge_port: if app_online { bridge_port } else { None },
            extension_authorized: hello_authorized,
        },
        Ok(ClientMessage::Ack { .. }) => {
            return Ok(None);
        }
        Err(ProtocolError::InvalidVersion(_)) => {
            HostMessage::error(None, "unsupported_version", "Versión de protocolo no admitida.")
        }
        Err(err) => HostMessage::error(None, "invalid_message", &err.to_string()),
    };
    let payload = serde_json::to_vec(&reply).map_err(|e| e.to_string())?;
    write_frame(out, &payload, MAX_DATA_MSG_BYTES).map_err(|e| e.to_string())?;
    Ok(authorized_ext)
}

pub fn run_stdio_loop(config: HostConfig) -> Result<(), String> {
    let shared = Arc::new(SharedState {
        shutdown: AtomicBool::new(false),
        app_online: AtomicBool::new(false),
        bridge_port: AtomicU16::new(0),
        extension_id: Mutex::new(None),
        stdout: Mutex::new(BufWriter::new(io::stdout())),
    });

    #[cfg(unix)]
    let ipc_handle = {
        let shared_ipc = Arc::clone(&shared);
        let sock_path = config.socket_path.clone();
        std::thread::spawn(move || run_ipc_watcher(shared_ipc, sock_path))
    };

    let mut stdin = io::stdin().lock();
    loop {
        match read_frame(&mut stdin, MAX_CONTROL_MSG_BYTES) {
            Ok(Some(raw)) => {
                let online = shared.app_online.load(Ordering::SeqCst);
                let port = match shared.bridge_port.load(Ordering::SeqCst) {
                    0 => None,
                    p => Some(p),
                };
                let hello_auth = shared
                    .extension_id
                    .lock()
                    .map(|g| g.is_some())
                    .unwrap_or(false);
                let mut reply_buf = Vec::new();
                match handle_client_frame(&raw, &config, online, port, hello_auth, &mut reply_buf) {
                    Ok(maybe_ext) => {
                        if let Some(ext) = maybe_ext {
                            if let Ok(mut guard) = shared.extension_id.lock() {
                                *guard = Some(ext);
                            }
                        }
                        if !reply_buf.is_empty() {
                            if let Ok(mut out) = shared.stdout.lock() {
                                if out.write_all(&reply_buf).and_then(|_| out.flush()).is_err() {
                                    break;
                                }
                            }
                        }
                    }
                    Err(_) => break,
                }
            }
            Ok(None) => break,
            Err(err) => {
                let _ = shared.send(&HostMessage::error(None, "frame_error", &err.to_string()));
                break;
            }
        }
    }

    shared.shutdown.store(true, Ordering::SeqCst);
    #[cfg(unix)]
    let _ = ipc_handle.join();
    Ok(())
}

#[cfg(unix)]
fn run_ipc_watcher(shared: Arc<SharedState>, sock_path: Option<PathBuf>) {
    let Some(path) = sock_path else {
        return;
    };
    let fast_poll = std::env::var("ALGORA_BRIDGE_FAST_POLL").ok().as_deref() == Some("1");
    let backoffs: &[u64] = if fast_poll {
        &[50, 100, 150, 200]
    } else {
        &[200, 500, 1000, 2000, 5000]
    };
    let mut attempt = 0usize;

    while !shared.shutdown.load(Ordering::SeqCst) {
        let ext_id = shared
            .extension_id
            .lock()
            .ok()
            .and_then(|g| g.clone())
            .unwrap_or_default();
        if ext_id.is_empty() {
            std::thread::sleep(Duration::from_millis(if fast_poll { 25 } else { 100 }));
            continue;
        }
        match ipc::unix::connect_and_auth(&path, &ext_id) {
            Ok(stream) => {
                attempt = 0;
                let mut reader = BufReader::new(stream);
                let mut connected_announced = false;
                while !shared.shutdown.load(Ordering::SeqCst) {
                    match read_backend_line_polling(&mut reader, &shared.shutdown) {
                        PollLine::Line(line) => match parse_backend_event(&line) {
                            Ok(event) => {
                                if !connected_announced {
                                    // Exigir BRIDGE_READY como primer evento del backend antes de reenviar nada.
                                    if let HostMessage::BridgeReady { bridge_port, .. } = &event {
                                        shared.bridge_port.store(*bridge_port, Ordering::SeqCst);
                                        shared.app_online.store(true, Ordering::SeqCst);
                                        connected_announced = true;
                                    } else {
                                        break;
                                    }
                                }
                                if shared.send(&event).is_err() {
                                    shared.shutdown.store(true, Ordering::SeqCst);
                                    return;
                                }
                            }
                            Err(_) => {
                                // Evento malformado del servidor local -> cerrar fail-closed.
                                break;
                            }
                        },
                        PollLine::Timeout => continue,
                        PollLine::Eof | PollLine::Error => break,
                    }
                }
                let was_online = shared.app_online.swap(false, Ordering::SeqCst);
                shared.bridge_port.store(0, Ordering::SeqCst);
                if (connected_announced || was_online) && !shared.shutdown.load(Ordering::SeqCst) {
                    let _ = shared.send(&HostMessage::error(
                        None,
                        "app_offline",
                        "Algora Desktop no está en ejecución.",
                    ));
                }
            }
            Err(_) => {
                shared.app_online.store(false, Ordering::SeqCst);
                shared.bridge_port.store(0, Ordering::SeqCst);
            }
        }
        let sleep_ms = backoffs[attempt.min(backoffs.len() - 1)];
        attempt = attempt.saturating_add(1);
        let mut slept = 0u64;
        while slept < sleep_ms && !shared.shutdown.load(Ordering::SeqCst) {
            let chunk = (sleep_ms - slept).min(50);
            std::thread::sleep(Duration::from_millis(chunk));
            slept += chunk;
        }
    }
}

#[cfg(unix)]
enum PollLine {
    Line(Vec<u8>),
    Timeout,
    Eof,
    Error,
}

#[cfg(unix)]
fn read_backend_line_polling<R: Read>(reader: &mut BufReader<R>, shutdown: &AtomicBool) -> PollLine {
    use std::io::BufRead;
    let mut out = Vec::new();
    loop {
        if shutdown.load(Ordering::SeqCst) {
            return PollLine::Eof;
        }
        match reader.fill_buf() {
            Ok(available) => {
                if available.is_empty() {
                    return if out.is_empty() {
                        PollLine::Eof
                    } else {
                        PollLine::Line(out)
                    };
                }
                if let Some(pos) = available.iter().position(|&b| b == b'\n') {
                    if out.len() + pos > ipc::MAX_IPC_LINE_BYTES {
                        return PollLine::Error;
                    }
                    out.extend_from_slice(&available[..pos]);
                    reader.consume(pos + 1);
                    if out.last() == Some(&b'\r') {
                        out.pop();
                    }
                    return PollLine::Line(out);
                }
                let len = available.len();
                if out.len() + len > ipc::MAX_IPC_LINE_BYTES {
                    return PollLine::Error;
                }
                out.extend_from_slice(available);
                reader.consume(len);
            }
            Err(e) if ipc::unix::is_would_block(&e) => {
                if shutdown.load(Ordering::SeqCst) {
                    return PollLine::Eof;
                }
                return if out.is_empty() {
                    PollLine::Timeout
                } else {
                    continue;
                };
            }
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => return PollLine::Error,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::framing::{read_frame, write_frame, FrameError};
    use std::io::Cursor;

    const EXT_A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const EXT_B: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    #[test]
    fn framing_roundtrip_and_strict_bounds() {
        let mut buf = Vec::new();
        let payload = br#"{"type":"PING","protocolVersion":1,"requestId":"req-1"}"#;
        write_frame(&mut buf, payload, MAX_CONTROL_MSG_BYTES).unwrap();
        let mut cursor = Cursor::new(buf);
        assert_eq!(
            read_frame(&mut cursor, MAX_CONTROL_MSG_BYTES).unwrap(),
            Some(payload.to_vec())
        );
        assert_eq!(read_frame(&mut cursor, MAX_CONTROL_MSG_BYTES).unwrap(), None);

        // Empty frame rejected
        let mut empty = Cursor::new(0u32.to_le_bytes());
        assert_eq!(
            read_frame(&mut empty, MAX_CONTROL_MSG_BYTES),
            Err(FrameError::EmptyFrame)
        );

        // Oversized frame rejected
        let mut big = Cursor::new(((MAX_CONTROL_MSG_BYTES as u32) + 1).to_le_bytes());
        assert!(matches!(
            read_frame(&mut big, MAX_CONTROL_MSG_BYTES),
            Err(FrameError::TooLarge { .. })
        ));

        // Truncated header & body rejected
        let mut trunc_h = Cursor::new([1u8, 2u8]);
        assert_eq!(
            read_frame(&mut trunc_h, MAX_CONTROL_MSG_BYTES),
            Err(FrameError::TruncatedHeader)
        );
        let mut trunc_b = Cursor::new([5u8, 0, 0, 0, b'{', b'}']);
        assert_eq!(
            read_frame(&mut trunc_b, MAX_CONTROL_MSG_BYTES),
            Err(FrameError::TruncatedBody)
        );
    }

    #[test]
    fn protocol_rejects_duplicate_keys_unknown_fields_bad_version_and_caller_mismatch() {
        assert!(matches!(
            parse_client_message(
                br#"{"type":"PING","protocolVersion":1,"requestId":"r1","requestId":"r2"}"#
            ),
            Err(ProtocolError::Frame(FrameError::DuplicateKey(_)))
        ));
        assert!(parse_client_message(
            br#"{"type":"PING","protocolVersion":1,"requestId":"r1","extra":true}"#
        )
        .is_err());
        assert!(matches!(
            parse_client_message(br#"{"type":"PING","protocolVersion":2,"requestId":"r1"}"#),
            Err(ProtocolError::InvalidVersion(2))
        ));
        assert!(parse_client_message(br#"{"type":"PING","protocolVersion":1,"requestId":"r1"} trailing"#).is_err());
        assert!(parse_client_message(b"\xff\xfe").is_err());

        let cfg = HostConfig {
            socket_path: None,
            caller_extension_id: Some(EXT_A.to_string()),
            allowed_extension_id: None,
        };
        let hello_b = format!(
            r#"{{"type":"HELLO","protocolVersion":1,"requestId":"r1","extensionId":"{EXT_B}"}}"#
        );
        let mut out = Vec::new();
        let res = handle_client_frame(hello_b.as_bytes(), &cfg, false, None, false, &mut out).unwrap();
        assert!(res.is_none());
        let mut cur = Cursor::new(out);
        let frame = read_frame(&mut cur, MAX_DATA_MSG_BYTES).unwrap().unwrap();
        let v: serde_json::Value = serde_json::from_slice(&frame).unwrap();
        assert_eq!(v["type"], "ERROR");
        assert_eq!(v["code"], "extension_mismatch");

        let hello_a = format!(
            r#"{{"type":"HELLO","protocolVersion":1,"requestId":"r2","extensionId":"{EXT_A}"}}"#
        );
        let mut out2 = Vec::new();
        let res2 = handle_client_frame(hello_a.as_bytes(), &cfg, true, Some(18741), false, &mut out2).unwrap();
        assert_eq!(res2.as_deref(), Some(EXT_A));
        let mut cur2 = Cursor::new(out2);
        let frame2 = read_frame(&mut cur2, MAX_DATA_MSG_BYTES).unwrap().unwrap();
        let v2: serde_json::Value = serde_json::from_slice(&frame2).unwrap();
        assert_eq!(v2["type"], "HELLO_ACK");
        assert_eq!(v2["appOnline"], true);
        assert_eq!(v2["bridgePort"], 18741);

        // Sin ninguna restricción de extensión (caller ni allowed) debe fallar cerrado.
        let open_cfg = HostConfig {
            socket_path: None,
            caller_extension_id: None,
            allowed_extension_id: None,
        };
        let mut out3 = Vec::new();
        let res3 = handle_client_frame(hello_a.as_bytes(), &open_cfg, false, None, false, &mut out3).unwrap();
        assert!(res3.is_none());
        let mut cur3 = Cursor::new(out3);
        let frame3 = read_frame(&mut cur3, MAX_DATA_MSG_BYTES).unwrap().unwrap();
        let v3: serde_json::Value = serde_json::from_slice(&frame3).unwrap();
        assert_eq!(v3["type"], "ERROR");
        assert_eq!(v3["code"], "extension_mismatch");

        // GetStatus refleja hello_authorized real (false antes de HELLO, true después).
        let status_msg = br#"{"type":"GET_STATUS","protocolVersion":1,"requestId":"s1"}"#;
        let mut out4 = Vec::new();
        handle_client_frame(status_msg, &cfg, false, None, false, &mut out4).unwrap();
        let mut cur4 = Cursor::new(out4);
        let f4: serde_json::Value = serde_json::from_slice(&read_frame(&mut cur4, MAX_DATA_MSG_BYTES).unwrap().unwrap()).unwrap();
        assert_eq!(f4["extensionAuthorized"], false);

        // Argumentos contradictorios (caller != allowed) rechazados en arranque.
        assert!(HostConfig::from_args([
            format!("chrome-extension://{EXT_A}/"),
            format!("--allowed-extension-id={EXT_B}"),
        ])
        .is_err());

        // Argumentos duplicados rechazados en arranque.
        assert!(HostConfig::from_args([
            format!("--allowed-extension-id={EXT_A}"),
            format!("--allowed-extension-id={EXT_A}"),
        ])
        .is_err());
        assert!(HostConfig::from_args([
            format!("--allowed-extension-id={EXT_A}"),
            "--allowed-extension-id".to_string(),
            EXT_B.to_string(),
        ])
        .is_err());
        assert!(HostConfig::from_args([
            format!("chrome-extension://{EXT_A}/"),
            format!("chrome-extension://{EXT_A}/"),
        ])
        .is_err());
        assert!(HostConfig::from_args([
            "--socket=/tmp/a.sock".to_string(),
            "--socket".to_string(),
            "/tmp/b.sock".to_string(),
        ])
        .is_err());

        // Backend Pong con requestId inválido rechazado.
        assert!(parse_backend_event(
            format!(r#"{{"type":"PONG","protocolVersion":1,"requestId":"{}"}}"#, "x".repeat(80)).as_bytes()
        )
        .is_err());
    }

    #[cfg(unix)]
    #[test]
    fn partial_backend_line_exits_promptly_on_shutdown() {
        use std::os::unix::net::UnixStream;
        let (mut server, client) = UnixStream::pair().unwrap();
        client.set_read_timeout(Some(Duration::from_millis(100))).unwrap();
        server.write_all(br#"{"type":"BRIDGE_READY""#).unwrap();
        let shutdown = AtomicBool::new(false);
        let flag = Arc::new(shutdown);
        let flag_tx = Arc::clone(&flag);
        std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(60));
            flag_tx.store(true, Ordering::SeqCst);
        });
        let mut reader = BufReader::new(client);
        assert!(matches!(read_backend_line_polling(&mut reader, &flag), PollLine::Eof));
    }

    #[cfg(unix)]
    #[test]
    fn unix_socket_auth_and_permissions_enforced() {
        use std::os::unix::fs::PermissionsExt;
        use std::os::unix::net::UnixListener;

        let dir = std::env::temp_dir().join(format!("algora-nm-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::set_permissions(&dir, std::fs::Permissions::from_mode(0o700)).unwrap();

        let sock = dir.join("bridge.sock");
        let token_path = dir.join(ipc::CONTROL_TOKEN_NAME);
        let token = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        std::fs::write(&token_path, token).unwrap();
        std::fs::set_permissions(&token_path, std::fs::Permissions::from_mode(0o600)).unwrap();

        let listener = UnixListener::bind(&sock).unwrap();
        std::fs::set_permissions(&sock, std::fs::Permissions::from_mode(0o644)).unwrap();
        assert!(ipc::unix::connect_and_auth(&sock, EXT_A).is_err(), "debe rechazar socket 0644");

        std::fs::set_permissions(&sock, std::fs::Permissions::from_mode(0o600)).unwrap();
        let server = std::thread::spawn(move || {
            let (stream, _) = listener.accept().unwrap();
            let mut r = BufReader::new(stream);
            let line = ipc::read_bounded_line(&mut r, ipc::MAX_IPC_LINE_BYTES)
                .unwrap()
                .unwrap();
            let v: serde_json::Value = serde_json::from_slice(&line).unwrap();
            assert_eq!(v["type"], "AUTH");
            assert_eq!(v["token"], token);
            assert_eq!(v["extensionId"], EXT_A);
        });

        let _client = ipc::unix::connect_and_auth(&sock, EXT_A).unwrap();
        server.join().unwrap();
        let _ = std::fs::remove_dir_all(&dir);
    }
}
