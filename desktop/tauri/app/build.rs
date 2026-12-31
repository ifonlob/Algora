fn main() {
    tauri_build::try_build(
        tauri_build::Attributes::new().app_manifest(
            tauri_build::AppManifest::new()
                .commands(&["get_desktop_runtime", "open_external_url"]),
        ),
    )
    .expect("error al generar el manifiesto de permisos de Tauri 2");
}
