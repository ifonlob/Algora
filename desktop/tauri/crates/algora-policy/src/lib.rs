use std::fmt;
use std::path::{Path, PathBuf};
use url::{Host, Url};

pub const MAX_EXTERNAL_URL_LEN: usize = 2048;
pub const MAX_DOWNLOAD_FILENAME_LEN: usize = 120;

/// Dominios externos expresamente permitidos para abrirse en el navegador personal.
pub const ALLOWED_EXTERNAL_HOSTS: &[&str] = &[
    "aceptaelreto.com",
    "www.aceptaelreto.com",
    "github.com",
    "chromewebstore.google.com",
    "addons.mozilla.org",
];

#[cfg(target_os = "linux")]
pub const ALLOWED_BROWSER_BINARIES: &[&str] = &[
    "brave-browser",
    "google-chrome",
    "google-chrome-stable",
    "chromium",
    "chromium-browser",
    "microsoft-edge",
    "microsoft-edge-stable",
    "vivaldi",
    "vivaldi-stable",
    "opera",
    "firefox",
];

#[cfg(target_os = "macos")]
pub const ALLOWED_BROWSER_BINARIES: &[&str] = &[
    "Brave Browser",
    "Google Chrome",
    "Chromium",
    "Microsoft Edge",
    "Vivaldi",
    "Opera",
    "Firefox",
];

#[cfg(target_os = "windows")]
pub const ALLOWED_BROWSER_BINARIES: &[&str] = &[
    "brave.exe",
    "chrome.exe",
    "chromium.exe",
    "msedge.exe",
    "vivaldi.exe",
    "opera.exe",
    "firefox.exe",
];

#[cfg(target_os = "linux")]
const TRUSTED_BROWSER_PREFIXES: &[&str] = &[
    "/usr/bin",
    "/usr/local/bin",
    "/usr/lib",
    "/usr/lib64",
    "/opt",
    "/snap/bin",
    "/var/lib/flatpak/exports/bin",
];

#[cfg(target_os = "macos")]
const TRUSTED_BROWSER_PREFIXES: &[&str] = &["/Applications", "/System/Applications"];

#[cfg(target_os = "windows")]
const TRUSTED_BROWSER_PREFIXES: &[&str] = &[r"C:\Program Files", r"C:\Program Files (x86)"];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AllowedOrigin {
    port: u16,
    serialized: String,
}

impl AllowedOrigin {
    pub fn port(&self) -> u16 {
        self.port
    }

    pub fn as_str(&self) -> &str {
        &self.serialized
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PolicyError {
    InvalidInternalOrigin(&'static str),
    InvalidExternalUrl(&'static str),
    InvalidBrowser(&'static str),
}

impl fmt::Display for PolicyError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidInternalOrigin(msg) => write!(f, "origen interno inválido: {msg}"),
            Self::InvalidExternalUrl(msg) => write!(f, "URL externa no permitida: {msg}"),
            Self::InvalidBrowser(msg) => write!(f, "navegador externo no válido: {msg}"),
        }
    }
}

impl std::error::Error for PolicyError {}

/// Valida estrictamente que el origen interno de la UI sea `http://127.0.0.1:<puerto>`.
pub fn parse_allowed_origin(raw: &str) -> Result<AllowedOrigin, PolicyError> {
    if raw.bytes().any(|b| b < 0x20 || b == 0x7f) {
        return Err(PolicyError::InvalidInternalOrigin("vacío o con caracteres de control"));
    }
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(PolicyError::InvalidInternalOrigin("vacío o con caracteres de control"));
    }
    let parsed = Url::parse(trimmed)
        .map_err(|_| PolicyError::InvalidInternalOrigin("formato de URL inválido"))?;
    if parsed.scheme() != "http" {
        return Err(PolicyError::InvalidInternalOrigin("solo se permite el esquema http"));
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(PolicyError::InvalidInternalOrigin("no se admiten credenciales en la URL"));
    }
    if parsed.host_str() != Some("127.0.0.1") {
        return Err(PolicyError::InvalidInternalOrigin("solo se admite el host exacto 127.0.0.1"));
    }
    let port = parsed
        .port()
        .ok_or(PolicyError::InvalidInternalOrigin("falta un puerto explícito entre 1 y 65535"))?;
    if port == 0 {
        return Err(PolicyError::InvalidInternalOrigin("el puerto debe estar entre 1 y 65535"));
    }
    if parsed.query().is_some() || parsed.fragment().is_some() || !matches!(parsed.path(), "" | "/") {
        return Err(PolicyError::InvalidInternalOrigin("no se admiten rutas, consultas ni fragmentos"));
    }
    Ok(AllowedOrigin {
        port,
        serialized: format!("http://127.0.0.1:{port}"),
    })
}

/// Permite la navegación embebida exclusivamente dentro del origen interno exacto.
pub fn is_allowed_internal_navigation(url: &Url, allowed: &AllowedOrigin) -> bool {
    url.scheme() == "http"
        && url.username().is_empty()
        && url.password().is_none()
        && url.host_str() == Some("127.0.0.1")
        && url.port() == Some(allowed.port)
}

/// Permite únicamente URLs `blob:` cuyo origen interno coincida exactamente con el origen local.
pub fn is_same_origin_blob_url(url: &Url, allowed: &AllowedOrigin) -> bool {
    if url.scheme() != "blob" {
        return false;
    }
    let Ok(inner) = Url::parse(url.path()) else {
        return false;
    };
    is_allowed_internal_navigation(&inner, allowed)
}

/// Valida URLs externas que pueden delegarse al navegador personal del usuario.
/// Fail-closed: únicamente `https://` en puerto 443 hacia la allowlist explícita de dominios.
pub fn validate_external_url(raw: &str) -> Result<Url, PolicyError> {
    if raw.is_empty() || raw.len() > MAX_EXTERNAL_URL_LEN {
        return Err(PolicyError::InvalidExternalUrl("longitud fuera de límite"));
    }
    if raw.bytes().any(|b| b <= 0x20 || b == 0x7f) {
        return Err(PolicyError::InvalidExternalUrl("contiene espacios o caracteres de control"));
    }
    if raw.starts_with('-') {
        return Err(PolicyError::InvalidExternalUrl("no puede comenzar por guion"));
    }
    let parsed = Url::parse(raw)
        .map_err(|_| PolicyError::InvalidExternalUrl("formato de URL inválido"))?;
    if parsed.scheme() != "https" {
        return Err(PolicyError::InvalidExternalUrl("solo se permiten enlaces https"));
    }
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(PolicyError::InvalidExternalUrl("no se admiten credenciales en la URL"));
    }
    if !matches!(parsed.port(), None | Some(443)) {
        return Err(PolicyError::InvalidExternalUrl("solo se permite el puerto estándar 443"));
    }
    match parsed.host() {
        Some(Host::Domain(domain)) => {
            let normalized = domain.trim_end_matches('.').to_ascii_lowercase();
            if normalized.is_empty() || !ALLOWED_EXTERNAL_HOSTS.contains(&normalized.as_str()) {
                return Err(PolicyError::InvalidExternalUrl("dominio fuera de la lista autorizada"));
            }
        }
        Some(Host::Ipv4(_)) | Some(Host::Ipv6(_)) => {
            return Err(PolicyError::InvalidExternalUrl("no se permiten direcciones IP literales"));
        }
        None => return Err(PolicyError::InvalidExternalUrl("falta el host")),
    }
    if parsed.as_str().starts_with('-') {
        return Err(PolicyError::InvalidExternalUrl("URL serializada inválida"));
    }
    Ok(parsed)
}

fn has_trusted_prefix(path: &Path) -> bool {
    TRUSTED_BROWSER_PREFIXES
        .iter()
        .any(|prefix| path.starts_with(Path::new(prefix)))
}

/// Comprueba sintácticamente el nombre o ruta del navegador externo.
pub fn validate_browser_executable(raw: &str) -> Result<String, PolicyError> {
    if raw.bytes().any(|b| b < 0x20 || b == 0x7f) {
        return Err(PolicyError::InvalidBrowser("vacío o con caracteres de control"));
    }
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(PolicyError::InvalidBrowser("vacío o con caracteres de control"));
    }
    if trimmed.starts_with('-') {
        return Err(PolicyError::InvalidBrowser("no puede comenzar por guion"));
    }
    if trimmed.split(['/', '\\']).any(|seg| seg == "." || seg == "..") {
        return Err(PolicyError::InvalidBrowser("no se admiten componentes relativos (., ..)"));
    }
    let candidate = Path::new(trimmed);
    let file_name = candidate
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or(PolicyError::InvalidBrowser("nombre de ejecutable no válido"))?;
    let is_absolute = candidate.is_absolute();
    let is_bare_name = candidate.components().count() == 1;
    if !is_absolute && !is_bare_name {
        return Err(PolicyError::InvalidBrowser("solo se admite nombre simple o ruta absoluta"));
    }
    if is_absolute && !has_trusted_prefix(candidate) {
        return Err(PolicyError::InvalidBrowser("ruta fuera de directorios confiables del sistema"));
    }
    if !ALLOWED_BROWSER_BINARIES.contains(&file_name) {
        return Err(PolicyError::InvalidBrowser("navegador no incluido en la lista admitida"));
    }
    Ok(trimmed.to_string())
}

/// Para rutas absolutas, verifica en disco que no sea un archivo escribible por terceros ni escape
/// de los directorios confiables tras resolver enlaces simbólicos.
#[cfg(target_os = "linux")]
fn is_valid_snap_wrapper(path: &Path, resolved: &Path) -> bool {
    path.parent() == Some(Path::new("/snap/bin")) && resolved == Path::new("/usr/bin/snap")
}

pub fn verify_browser_path_on_disk(exe: &str) -> Result<PathBuf, PolicyError> {
    let validated = validate_browser_executable(exe)?;
    let path = Path::new(&validated);
    if !path.is_absolute() {
        return Ok(path.to_path_buf());
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let resolved = std::fs::canonicalize(path)
            .map_err(|_| PolicyError::InvalidBrowser("no se pudo resolver la ruta del navegador"))?;
        if !has_trusted_prefix(&resolved) {
            return Err(PolicyError::InvalidBrowser("el destino real está fuera de directorios confiables"));
        }
        let meta = std::fs::metadata(&resolved)
            .map_err(|_| PolicyError::InvalidBrowser("no se pudo inspeccionar el binario del navegador"))?;
        if !meta.is_file() || (meta.permissions().mode() & 0o022 != 0) {
            return Err(PolicyError::InvalidBrowser("permisos inseguros en el binario del navegador"));
        }
        #[cfg(target_os = "linux")]
        if is_valid_snap_wrapper(path, &resolved) {
            return Ok(path.to_path_buf());
        }
        Ok(resolved)
    }
    #[cfg(not(unix))]
    {
        Ok(path.to_path_buf())
    }
}

/// Sanea nombres de archivo sugeridos para descargas `blob:` o `data:`.
pub fn sanitize_download_filename(raw: &str) -> String {
    let base = raw
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or("")
        .trim();
    let mut cleaned = String::with_capacity(base.len().min(MAX_DOWNLOAD_FILENAME_LEN));
    for ch in base.chars() {
        if cleaned.len() >= MAX_DOWNLOAD_FILENAME_LEN {
            break;
        }
        if ch.is_ascii_alphanumeric() || matches!(ch, '.' | '_' | '-') {
            cleaned.push(ch);
        } else {
            cleaned.push('_');
        }
    }
    let cleaned = cleaned.trim_matches('.').trim_matches('_').to_string();
    if cleaned.is_empty() || cleaned.contains("..") {
        "algora-descarga.txt".to_string()
    } else {
        cleaned
    }
}

/// Construye el comando seguro (sin shell) para abrir una URL externa en el navegador elegido.
pub fn build_external_browser_command(
    url: &Url,
    configured_browser: Option<&str>,
) -> Result<(String, Vec<String>), PolicyError> {
    let validated = validate_external_url(url.as_str())?;
    let url_arg = validated.as_str().to_string();

    if let Some(raw_browser) = configured_browser.filter(|s| !s.trim().is_empty()) {
        let exe = validate_browser_executable(raw_browser)?;
        #[cfg(target_os = "macos")]
        {
            return Ok(("open".to_string(), vec!["-a".to_string(), exe, url_arg]));
        }
        #[cfg(not(target_os = "macos"))]
        {
            return Ok((exe, vec![url_arg]));
        }
    }

    #[cfg(target_os = "linux")]
    {
        Ok(("xdg-open".to_string(), vec![url_arg]))
    }
    #[cfg(target_os = "macos")]
    {
        Ok(("open".to_string(), vec![url_arg]))
    }
    #[cfg(target_os = "windows")]
    {
        Ok(("explorer.exe".to_string(), vec![url_arg]))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn allowed_origin_accepts_canonical_loopback_ports() {
        let o1 = parse_allowed_origin("http://127.0.0.1:18741").unwrap();
        assert_eq!(o1.port(), 18741);
        assert_eq!(o1.as_str(), "http://127.0.0.1:18741");

        let o2 = parse_allowed_origin("http://127.0.0.1:8741/").unwrap();
        assert_eq!(o2.port(), 8741);
        assert_eq!(o2.as_str(), "http://127.0.0.1:8741");
    }

    #[test]
    fn allowed_origin_rejects_non_loopback_and_malformed() {
        for bad in [
            "",
            "http://localhost:18741",
            "http://0.0.0.0:18741",
            "http://127.0.0.1",
            "https://127.0.0.1:18741",
            "file:///etc/passwd",
            "http://user:pass@127.0.0.1:18741",
            "http://127.0.0.1:18741/app",
            "http://127.0.0.1:18741?a=1",
            "http://127.0.0.1:18741#hash",
            "http://127.0.0.1:0",
            "http://127.0.0.1:99999",
            "http://127.0.0.1.evil.test:18741",
            "http://127.0.0.1:18741\n",
        ] {
            assert!(parse_allowed_origin(bad).is_err(), "debía rechazar {bad:?}");
        }
    }

    #[test]
    fn internal_navigation_requires_exact_origin_and_no_credentials() {
        let allowed = parse_allowed_origin("http://127.0.0.1:18741").unwrap();
        assert!(is_allowed_internal_navigation(
            &Url::parse("http://127.0.0.1:18741/#/reto/116").unwrap(),
            &allowed
        ));
        assert!(is_allowed_internal_navigation(
            &Url::parse("http://127.0.0.1:18741/api/v1/services").unwrap(),
            &allowed
        ));
        for bad in [
            "http://127.0.0.1:8741/",
            "https://127.0.0.1:18741/",
            "http://localhost:18741/",
            "http://user@127.0.0.1:18741/",
            "http://127.0.0.1.evil.com:18741/",
            "https://aceptaelreto.com/problem/statement.php?id=116",
            "javascript:alert(1)",
            "file:///tmp/x.html",
            "data:text/html,hi",
        ] {
            let parsed = Url::parse(bad).unwrap();
            assert!(!is_allowed_internal_navigation(&parsed, &allowed), "debía bloquear {bad}");
        }
    }

    #[test]
    fn external_url_enforces_domain_allowlist_and_blocks_bypass() {
        let ok = validate_external_url("https://aceptaelreto.com/problem/statement.php?id=116").unwrap();
        assert_eq!(ok.host_str(), Some("aceptaelreto.com"));
        assert!(validate_external_url("https://www.aceptaelreto.com/doc/faq.php").is_ok());
        assert!(validate_external_url("https://aceptaelreto.com:443/problem/send.php?id=116").is_ok());
        assert!(validate_external_url("https://github.com/ifonlob/Algora").is_ok());
        assert!(validate_external_url("https://chromewebstore.google.com/").is_ok());
        assert!(validate_external_url("https://addons.mozilla.org/").is_ok());

        let too_long = format!("https://aceptaelreto.com/{}", "a".repeat(MAX_EXTERNAL_URL_LEN));
        for bad in [
            "",
            "http://aceptaelreto.com/",
            "https://aceptaelreto.com:8443/",
            "https://example.invalid/",
            "https://en.cppreference.com/w/cpp",
            "https://93.184.216.34/doc",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "data:text/html,<script>alert(1)</script>",
            "vbscript:msgbox(1)",
            "about:blank",
            "https://user:pass@aceptaelreto.com/",
            "https://127.0.0.1:18741/",
            "https://localhost./admin",
            "https://foo.localhost./",
            "https://printer.local./",
            "https://100.64.0.1/",
            "https://192.168.1.1/",
            "https://10.0.0.1/",
            "https://172.16.0.1/",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/",
            "https://[::127.0.0.1]/",
            "https://[::ffff:127.0.0.1]/",
            "https://aceptaelreto.com/a b",
            "https://aceptaelreto.com/\n",
            "-https://aceptaelreto.com/",
            too_long.as_str(),
        ] {
            assert!(validate_external_url(bad).is_err(), "debía rechazar {bad:?}");
        }
    }

    #[test]
    fn browser_command_validates_trusted_prefixes_and_blocks_traversal() {
        let url = Url::parse("https://aceptaelreto.com/problem/send.php?id=116").unwrap();
        #[cfg(target_os = "linux")]
        {
            let (exe, args) = build_external_browser_command(&url, Some("brave-browser")).unwrap();
            assert_eq!(exe, "brave-browser");
            assert_eq!(args, vec!["https://aceptaelreto.com/problem/send.php?id=116"]);

            let (exe2, args2) = build_external_browser_command(&url, Some("/usr/bin/google-chrome")).unwrap();
            assert_eq!(exe2, "/usr/bin/google-chrome");
            assert_eq!(args2, vec!["https://aceptaelreto.com/problem/send.php?id=116"]);
        }
        let (fallback, fargs) = build_external_browser_command(&url, None).unwrap();
        assert!(!fallback.is_empty());
        assert_eq!(fargs, vec!["https://aceptaelreto.com/problem/send.php?id=116"]);

        for bad_browser in [
            "--eval=id",
            "sh",
            "/bin/bash",
            "../brave-browser",
            "/tmp/evil/brave-browser",
            "/usr/bin/../../../tmp/brave-browser",
            "/usr/bin/./brave-browser",
            "brave-browser;rm -rf /",
            "brave-browser\n",
            "curl",
        ] {
            assert!(
                build_external_browser_command(&url, Some(bad_browser)).is_err(),
                "debía rechazar navegador {bad_browser:?}"
            );
        }
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn snap_wrapper_preserves_snap_bin_argv0_only_for_usr_bin_snap() {
        assert!(is_valid_snap_wrapper(
            Path::new("/snap/bin/chromium"),
            Path::new("/usr/bin/snap")
        ));
        assert!(is_valid_snap_wrapper(
            Path::new("/snap/bin/firefox"),
            Path::new("/usr/bin/snap")
        ));
        assert!(!is_valid_snap_wrapper(
            Path::new("/snap/bin/chromium"),
            Path::new("/tmp/evil-snap")
        ));
        assert!(!is_valid_snap_wrapper(
            Path::new("/snap/bin/subdir/chromium"),
            Path::new("/usr/bin/snap")
        ));
        assert!(!is_valid_snap_wrapper(
            Path::new("/usr/bin/chromium"),
            Path::new("/usr/bin/snap")
        ));
        assert!(validate_browser_executable("/snap/bin/chromium").is_ok());
        assert!(validate_browser_executable("/snap/bin/evil").is_err());
    }

    #[test]
    fn download_filename_is_sanitized_against_traversal() {
        assert_eq!(sanitize_download_filename("Main.java"), "Main.java");
        assert_eq!(sanitize_download_filename("../../etc/passwd"), "passwd");
        assert_eq!(sanitize_download_filename("..\\evil\\sol.c"), "sol.c");
        assert_eq!(sanitize_download_filename(".hidden"), "hidden");
        assert_eq!(sanitize_download_filename("a..b.txt"), "algora-descarga.txt");
        assert_eq!(sanitize_download_filename("   "), "algora-descarga.txt");
    }

    #[test]
    fn blob_url_requires_exact_same_internal_origin() {
        let allowed = parse_allowed_origin("http://127.0.0.1:18741").unwrap();
        assert!(is_same_origin_blob_url(
            &Url::parse("blob:http://127.0.0.1:18741/550e8400-e29b-41d4-a716-446655440000").unwrap(),
            &allowed
        ));
        for bad in [
            "blob:http://127.0.0.1:8741/550e8400-e29b-41d4-a716-446655440000",
            "blob:https://aceptaelreto.com/550e8400-e29b-41d4-a716-446655440000",
            "blob:null/550e8400-e29b-41d4-a716-446655440000",
            "http://127.0.0.1:18741/",
            "data:text/plain,hi",
        ] {
            assert!(!is_same_origin_blob_url(&Url::parse(bad).unwrap(), &allowed), "debía rechazar {bad}");
        }
    }
}
