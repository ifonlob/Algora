use algora_policy::{
    build_external_browser_command, is_allowed_internal_navigation, is_same_origin_blob_url,
    parse_allowed_origin, sanitize_download_filename, validate_external_url,
    verify_browser_path_on_disk, AllowedOrigin,
};
use serde::Serialize;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use tauri::ipc::CapabilityBuilder;
use tauri::webview::DownloadEvent;
use tauri::{Manager, State, Webview, WebviewUrl, WebviewWindowBuilder};
use url::Url;

const DEFAULT_DESKTOP_URL: &str = "http://127.0.0.1:18741";
const APP_ID: &str = "algora";

struct DesktopState {
    allowed_origin: AllowedOrigin,
    external_browser: Option<String>,
    version: String,
    #[cfg(feature = "e2e-probe")]
    probe_log: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct DesktopRuntimeInfo {
    autonomous: bool,
    engine: &'static str,
    app_id: &'static str,
    version: String,
}

#[cfg(feature = "e2e-probe")]
fn probe_log_event(path: &Option<String>, event: &str, detail: &str) {
    use std::fs::OpenOptions;
    use std::io::Write;
    use std::time::{SystemTime, UNIX_EPOCH};

    let Some(log_path) = path else {
        return;
    };
    let wall = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs_f64())
        .unwrap_or(0.0);
    let line = serde_json::json!({
        "wall": wall,
        "event": event,
        "detail": detail,
    })
    .to_string();

    let mut opts = OpenOptions::new();
    opts.create(true).append(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        opts.mode(0o600).custom_flags(libc::O_NOFOLLOW);
    }
    if let Ok(mut fh) = opts.open(log_path) {
        let _ = writeln!(fh, "{line}");
    }
}

#[cfg(not(feature = "e2e-probe"))]
fn probe_log_event(_path: &(), _event: &str, _detail: &str) {}

fn open_external_impl(
    raw_url: &str,
    configured_browser: Option<&str>,
    #[cfg(feature = "e2e-probe")] probe_log: &Option<String>,
    #[cfg(not(feature = "e2e-probe"))] probe_log: &(),
) -> Result<(), String> {
    let validated = validate_external_url(raw_url).map_err(|e| {
        probe_log_event(probe_log, "external_rejected", raw_url);
        e.to_string()
    })?;
    let verified_browser: Option<String> = match configured_browser.filter(|s| !s.trim().is_empty()) {
        Some(raw_browser) => {
            #[cfg(not(target_os = "macos"))]
            let verified = verify_browser_path_on_disk(raw_browser)
                .map(|p| p.to_string_lossy().into_owned())
                .map_err(|e| {
                    probe_log_event(probe_log, "external_rejected", raw_url);
                    e.to_string()
                })?;
            #[cfg(target_os = "macos")]
            let verified = algora_policy::validate_browser_executable(raw_browser).map_err(|e| {
                probe_log_event(probe_log, "external_rejected", raw_url);
                e.to_string()
            })?;
            Some(verified)
        }
        None => None,
    };
    let (exe, args) =
        build_external_browser_command(&validated, verified_browser.as_deref()).map_err(|e| {
            probe_log_event(probe_log, "external_rejected", raw_url);
            e.to_string()
        })?;
    #[cfg(feature = "e2e-probe")]
    if probe_log.is_some() {
        probe_log_event(probe_log, "external_open_delegated", validated.as_str());
        return Ok(());
    }
    let mut child = Command::new(exe)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .spawn()
        .map_err(|e| format!("no se pudo abrir el navegador externo: {e}"))?;
    std::thread::spawn(move || {
        let _ = child.wait();
    });
    Ok(())
}

fn ensure_caller_allowed(webview: &Webview, state: &DesktopState) -> Result<(), String> {
    let url = webview.url().map_err(|e| e.to_string())?;
    if !is_allowed_internal_navigation(&url, &state.allowed_origin) {
        return Err("origen no autorizado".to_string());
    }
    Ok(())
}

#[tauri::command]
fn get_desktop_runtime(
    webview: Webview,
    state: State<'_, DesktopState>,
) -> Result<DesktopRuntimeInfo, String> {
    ensure_caller_allowed(&webview, &state)?;
    Ok(DesktopRuntimeInfo {
        autonomous: true,
        engine: "tauri2",
        app_id: APP_ID,
        version: state.version.clone(),
    })
}

#[tauri::command]
fn open_external_url(
    url: String,
    webview: Webview,
    state: State<'_, DesktopState>,
) -> Result<(), String> {
    ensure_caller_allowed(&webview, &state)?;
    #[cfg(feature = "e2e-probe")]
    {
        open_external_impl(&url, state.external_browser.as_deref(), &state.probe_log)
    }
    #[cfg(not(feature = "e2e-probe"))]
    {
        open_external_impl(&url, state.external_browser.as_deref(), &())
    }
}

fn resolve_download_dir(tauri_download_dir: Option<PathBuf>) -> Option<PathBuf> {
    #[cfg(feature = "e2e-probe")]
    if let Ok(raw) = std::env::var("ALGORA_DOWNLOAD_DIR") {
        let p = PathBuf::from(raw.trim());
        if p.is_absolute() {
            return Some(p);
        }
    }
    if let Some(dir) = tauri_download_dir {
        if dir.is_absolute() {
            return Some(dir);
        }
    }
    if let Ok(raw) = std::env::var("XDG_DOWNLOAD_DIR") {
        let p = PathBuf::from(raw.trim());
        if p.is_absolute() {
            return Some(p);
        }
    }
    std::env::var_os("HOME").map(|h| PathBuf::from(h).join("Downloads"))
}

fn build_unique_download_path(dir: &PathBuf, suggested: &str) -> Option<PathBuf> {
    let safe_name = sanitize_download_filename(suggested);
    let candidate = dir.join(&safe_name);
    if std::fs::symlink_metadata(&candidate).is_err() {
        return Some(candidate);
    }
    let (stem, ext) = match safe_name.rsplit_once('.') {
        Some((s, e)) if !s.is_empty() && !e.is_empty() => (s, format!(".{e}")),
        _ => (safe_name.as_str(), String::new()),
    };
    for idx in 1..=999 {
        let alt = dir.join(format!("{stem}-{idx}{ext}"));
        if std::fs::symlink_metadata(&alt).is_err() {
            return Some(alt);
        }
    }
    let fallback = dir.join(format!("algora-descarga-{}", std::process::id()));
    if std::fs::symlink_metadata(&fallback).is_err() {
        Some(fallback)
    } else {
        None
    }
}

fn build_init_script(allowed_origin: &str) -> String {
    let quoted_origin = serde_json::to_string(allowed_origin)
        .unwrap_or_else(|_| "\"http://127.0.0.1:18741\"".to_string());
    format!(
        r#"(function() {{
  'use strict';
  if (window.location.origin !== {quoted_origin}) return;
  if (window.__ALGORA_DESKTOP__) return;
  Object.defineProperty(window, '__ALGORA_DESKTOP__', {{
    value: Object.freeze({{
      autonomous: true,
      engine: 'tauri2',
      appId: '{APP_ID}',
      getRuntime: function() {{
        return window.__TAURI_INTERNALS__.invoke('get_desktop_runtime');
      }},
      openExternal: function(url) {{
        return window.__TAURI_INTERNALS__.invoke('open_external_url', {{ url: String(url || '') }});
      }}
    }}),
    writable: false,
    configurable: false,
    enumerable: false
  }});
}})();"#
    )
}

pub fn run() {
    #[cfg(target_os = "linux")]
    {
        glib::set_prgname(Some(APP_ID));
        glib::set_application_name("Algora");
    }

    let raw_url = std::env::var("ALGORA_DESKTOP_URL")
        .unwrap_or_else(|_| DEFAULT_DESKTOP_URL.to_string());
    let allowed_origin = match parse_allowed_origin(&raw_url) {
        Ok(origin) => origin,
        Err(err) => {
            eprintln!("Algora Desktop rechazó ALGORA_DESKTOP_URL: {err}");
            std::process::exit(2);
        }
    };
    let target_url = Url::parse(allowed_origin.as_str()).expect("origen ya validado");
    let external_browser = std::env::var("ALGORA_EXTERNAL_BROWSER")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());

    #[cfg(feature = "e2e-probe")]
    let probe_log = std::env::var("ALGORA_EXTERNAL_LOG")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    #[cfg(not(feature = "e2e-probe"))]
    let probe_log = ();

    let nav_allowed = allowed_origin.clone();
    let dl_allowed = allowed_origin.clone();
    let cap_origin = format!("{}/*", allowed_origin.as_str());
    let nav_log = probe_log.clone();
    let win_browser = external_browser.clone();
    let win_log = probe_log.clone();
    let dl_log = probe_log.clone();
    let single_log = probe_log.clone();
    let init_script = build_init_script(allowed_origin.as_str());
    let state_origin = allowed_origin.clone();
    #[cfg(feature = "e2e-probe")]
    let state_probe_log = probe_log.clone();

    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(move |app, _args, _cwd| {
            probe_log_event(&single_log, "single_instance_focused", "");
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.unminimize();
                let _ = window.show();
                let _ = window.set_focus();
            }
        }))
        .invoke_handler(tauri::generate_handler![
            get_desktop_runtime,
            open_external_url
        ])
        .setup(move |app| {
            app.manage(DesktopState {
                allowed_origin: state_origin,
                external_browser,
                version: app.package_info().version.to_string(),
                #[cfg(feature = "e2e-probe")]
                probe_log: state_probe_log,
            });

            // Capacidad mínima dinámica vinculada exclusivamente al origen loopback exacto.
            let capability = CapabilityBuilder::new("algora-local-origin")
                .window("main")
                .local(false)
                .remote(cap_origin)
                .permission("allow-get-desktop-runtime")
                .permission("allow-open-external-url");
            app.add_capability(capability)?;

            let default_download_dir = app.path().download_dir().ok();
            let _window = WebviewWindowBuilder::new(
                app,
                "main",
                WebviewUrl::External(target_url.clone()),
            )
            .title("Algora")
            .inner_size(1280.0, 820.0)
            .min_inner_size(900.0, 620.0)
            .resizable(true)
            .devtools(cfg!(debug_assertions))
            .initialization_script(&init_script)
            .on_navigation(move |url| {
                if is_allowed_internal_navigation(url, &nav_allowed)
                    || is_same_origin_blob_url(url, &nav_allowed)
                {
                    return true;
                }
                // Nunca abrir el navegador personal desde on_navigation (redirecciones/iframes sin gesto).
                probe_log_event(&nav_log, "nav_blocked", url.as_str());
                false
            })
            .on_new_window(move |url, _features| {
                probe_log_event(&win_log, "popup_blocked", url.as_str());
                if validate_external_url(url.as_str()).is_ok() {
                    let _ = open_external_impl(url.as_str(), win_browser.as_deref(), &win_log);
                }
                tauri::webview::NewWindowResponse::Deny
            })
            .on_download(move |_webview, event| {
                match event {
                    DownloadEvent::Requested { url, destination } => {
                        let scheme_ok = is_same_origin_blob_url(&url, &dl_allowed)
                            || url.scheme() == "data"
                            || is_allowed_internal_navigation(&url, &dl_allowed);
                        if !scheme_ok {
                            probe_log_event(&dl_log, "download_blocked", url.as_str());
                            return false;
                        }
                        let Some(dir) = resolve_download_dir(default_download_dir.clone()) else {
                            return false;
                        };
                        if std::fs::create_dir_all(&dir).is_err() {
                            return false;
                        }
                        let suggested = destination
                            .file_name()
                            .and_then(|n| n.to_str())
                            .unwrap_or("algora-descarga.txt")
                            .to_string();
                        let Some(safe_dest) = build_unique_download_path(&dir, &suggested) else {
                            return false;
                        };
                        *destination = safe_dest.clone();
                        probe_log_event(
                            &dl_log,
                            "download_allowed",
                            safe_dest.file_name().and_then(|n| n.to_str()).unwrap_or(""),
                        );
                        true
                    }
                    DownloadEvent::Finished { url: _, path, success } => {
                        probe_log_event(
                            &dl_log,
                            if success { "download_finished" } else { "download_failed" },
                            path.as_ref()
                                .and_then(|p| p.file_name())
                                .and_then(|n| n.to_str())
                                .unwrap_or(""),
                        );
                        true
                    }
                    _ => true,
                }
            })
            .build()?;
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("error al iniciar Algora Desktop");
}
