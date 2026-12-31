# Registro de riesgos residuales y hoja de ruta hacia distribución pública

Este documento resume los riesgos abiertos que deben mantenerse visibles antes de cualquier publicación pública de **Algora Desktop**.

## 1. Registro de riesgos residuales

| ID | Descripción | Severidad | Estado / Mitigación actual |
|---|---|---|---|
| **R-DIST-01** | **Prueba manual con Orca (`50.3-0ubuntu0.1`) pendiente** en COSMIC/Wayland sobre la ventana WebKitGTK (`algora`) | Media | Suites WCAG 2.2 AA automatizadas `24/24` en verde; se requiere sesión humana con Orca antes de declarar conformidad WCAG completa |
| **R-DIST-02** | **Windows y macOS sin certificar en SO real** (ni instaladores MSI/NSIS ni `.dmg`/`.app` firmados) | Media | Workflow manual preparatorio en `.github/workflows/desktop-packages.yml` marcado explícitamente como `SIN_CERTIFICAR_EN_SO_REAL` |
| **R-DIST-03** | **Ausencia de `appimagetool` / `mksquashfs` en el entorno Linux local** | Baja | Se genera y verifica `algora-desktop-<ver>-linux-x86_64.appdir.tar.gz` determinista; `--build-appimage` falla explícitamente si falta `appimagetool` |
| **R-DIST-04** | **Firmas oficiales pendientes** (Authenticode Windows, Developer ID + notarización macOS, clave GPG/Cosign de release pública) | Alta (solo para distribución pública) | No se fabrican ni simulan firmas; ninguna release pública se emite hasta disponer de identidad de firma verificable |
| **R-DIST-05** | **Publicación en Chrome Web Store / AMO pendiente** | Media (solo para distribución pública) | Empaquetado determinista ZIP de extensión `0.1.0` verificado en CI; carga privada controlada para uso personal |
| **R-DIST-06** | **Notificación al operador (§4 autorización `2026-12-31`) por permiso `"nativeMessaging"`** | Media (antes de distribución pública) | Borrador redactado en [`adr-comunicacion-extension-native-messaging.md`](adr-comunicacion-extension-native-messaging.md); debe remitirse antes de publicar `0.2.0` |
| **R-DIST-07** | **G2-B bloqueada (`#136` abierta)** | Externa | `lookup=false`, `receipt=false`, controles fail-closed verificados (`M35–M52`) |
| **R-DIST-08** | **Auditorías de IA no sustituyen auditoría humana externa** | Informativa | Declarado explícitamente en todos los dictámenes y memorias de certificación |

## 2. Hoja de ruta por fases hacia distribución pública

1. **Fase P1 — Cierre de accesibilidad y validación personal (actual):**
   - Completar actualización segura de la instalación personal Linux Pop!_OS COSMIC/Wayland + Brave (Fase 15) y verificación manual asistida con Orca.
2. **Fase P2 — Certificación nativa Windows y macOS:**
   - Ejecutar compilación y pruebas E2E en runners/equipos reales Windows 11 (WebView2, Named Pipes, registro `NativeMessagingHosts`) y macOS (WKWebView, `.app`/`.dmg`, `LaunchServices`).
   - Reemplazar las pruebas preparatorias por empaquetado completo y pruebas de instalación/upgrade/rollback en cada SO.
3. **Fase P3 — Identidad, firmas y canal de publicación:**
   - Emitir clave oficial de publicación, firma Authenticode (Windows) y Developer ID + notarización (macOS).
   - Remitir la notificación §4 al operador sobre `"nativeMessaging"` y esperar conformidad si se amplía alcance.
   - Publicar extensión oficial firmada en Chrome Web Store (y posteriormente AMO cuando el soporte Gecko deje de ser experimental).
4. **Fase P4 — Release pública verificable:**
   - Publicar artefactos junto con `SHA256SUMS`, SBOM CycloneDX 1.5, procedencia de build y notas de versión reproducibles.
   - Activar G2-B únicamente cuando el operador entregue claves públicas Ed25519 oficiales, contrato final de interoperabilidad y autorización expresa (`#136`).
