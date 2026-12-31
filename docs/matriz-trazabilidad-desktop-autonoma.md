# Matriz de requisitos y trazabilidad — Algora Desktop autónoma

**Estado:** Fase 0/1/5 en progreso sobre `origin/develop` (`f791a5ae3ee61c97aa860207ee3cdce290b09e07`).  
**Leyenda:** `VERIFICADO` (evidencia directa ejecutada) · `EN_CURSO` · `BLOQUEADO_EXTERNO` · `PLANIFICADO`.

| Requisito / Fase | Descripción resumida | Diseño / Ubicación prevista | Pruebas / Mutantes | Estado |
|---|---|---|---|---|
| **F0-Pre** | Condición previa PR `#217` integrada, CI `52959818264` 7/7, `M107–M110`, instalación personal `f791a5a` | `origin/develop` (`f791a5a`), `~/.config/algora-desktop/` | CI `52959818264`, `preflight-only` 110/110, `desktop` unittest, MV3 `52/52` | `VERIFICADO` |
| **F0-Arch** | Auditoría AS-IS/TO-BE, dependencias, límites de confianza, rollback | [`arquitectura-desktop-autonoma.md`](arquitectura-desktop-autonoma.md) | `scripts/ci/publication.py` | `VERIFICADO` |
| **F1-Motor** | Comparativa con PoCs reales (Brave AS-IS, Electron, Tauri 2) en COSMIC/Wayland | [`adr-motor-escritorio.md`](adr-motor-escritorio.md) | Harness reproducible `run_benchmarks.py` (cold/warm1/warm2 + CM6) | `VERIFICADO` (Tauri 2 `ACEPTADO`) |
| **F2-Shell** | App autónoma (`es.algora.desktop`), icono, single-instance, sin barra web, bloqueo navegación, arranque offline sin navegadores | Capa de escritorio elegida en F1 + supervisor de servicios | E2E navegación, lifecycle, `WAYLAND_DEBUG`, `M111+` | `PLANIFICADO` |
| **F3-Browser** | Detector y selector de navegador externo (niveles `certificado`/`compatible`/`experimental`/`no compatible`) sin leer datos privados | Backend/Desktop + `frontend/src/JudgeSettings.tsx` | Unit + integración + cambio de navegador revoca vinculación | `PLANIFICADO` |
| **F4-Wizard** | Asistente de primera instalación opcional, omitible, recuperable y WCAG 2.2 AA | `frontend/src/` (flujo inicial) | Playwright + foco/teclado + axe | `PLANIFICADO` |
| **F5-Bridge** | ADR Native Messaging (`["storage", "nativeMessaging"]`), host `algora-bridge-host`, socket `0600`, borrador §4 operador | [`adr-comunicacion-extension-native-messaging.md`](adr-comunicacion-extension-native-messaging.md) | Tests framing/esquema/UID/revocación persistente + `M111+` | `EN_CURSO` (ADR redactado) |
| **F6-Lifecycle** | Matriz de 19 escenarios de arranque, sueño/reanudación, caducidad, SW restart, desinstalación, cambio navegador/perfil y revocación | Host NM + `service_worker.js` + backend | Integración procesos reales + fixtures MV3 | `PLANIFICADO` |
| **F7-UX** | Estados claros y honestos en Ajustes + acciones contextuales + WCAG 2.2 AA | `frontend/src/JudgeSettings.tsx` | Playwright + teclado + Orca cuando disponible | `PLANIFICADO` |
| **F8-Regresion** | Preservación 100 % editor semántico, depurador, catálogo, motor adaptativo, copias, temas | Núcleo existente | Suites completas backend/frontend/runner/MV3/Playwright | `PLANIFICADO` |
| **F9-Dist** | `.deb`, AppImage (Linux ejecutados), procedimientos Windows/macOS, SBOM, SHA-256, sin publicación pública | Workflows y empaquetadores | Build + instalación limpia + upgrade + rollback | `PLANIFICADO` |
| **F10-Sec** | Modelo de amenazas STRIDE y pruebas adversariales locales | [`modelo-amenazas-desktop-autonoma.md`](modelo-amenazas-desktop-autonoma.md) | Pruebas negativas B1–B6 | `EN_CURSO` (modelo redactado) |
| **F11-Mut** | Preservación `M1–M110` + mutantes nuevos de escritorio, navegación, NM y revocación | `scripts/cert/verify-mutants.py` | Preflight + ejecución completa | `PLANIFICADO` |
| **F12-Compat** | Matriz SO × navegador con versiones exactas y alcance observado | Documentación de certificación | Evidencias por combinación real | `PLANIFICADO` |
| **F13-Perf** | Comparativa AS-IS Brave vs TO-BE (arranque, RAM RSS/PSS, CPU, IPC, limpieza) | ADR motor + informe rendimiento | Harness reproducible | `EN_CURSO` |
| **F14-Audit** | Auditoría independiente de solo lectura sobre SHA definitivo | Informe de auditoría final | Dictamen `GO` / `GO condicionado` / `NO-GO` | `PLANIFICADO` |
| **F15-Personal** | Backup verificado, actualización de instalación personal Pop!_OS COSMIC/Wayland + Brave y rollback probado | `~/.local/share/algora-desktop*` | 12 comprobaciones directas | `PLANIFICADO` |
| **G2-B** | Consulta `/ws/submission/{id}` y recibos Ed25519 (`#136`) | Fuera de alcance (`lookup=false`, `receipt=false`) | Controles fail-closed activos | `BLOQUEADO_EXTERNO` |
