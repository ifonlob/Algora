# Evaluación de accesibilidad WCAG 2.2 AA — Algora Desktop autónoma

**Estado:** Verificación automatizada superada; evaluación manual asistida con Orca en COSMIC/Wayland **pendiente** de ejecución humana.  
**Referencia normativa:** WCAG 2.2 nivel AA.  
**Base evaluada:** Rama `feat/desktop-certification-mutants-reports` sobre `origin/develop` (`337331eafcfc51e372883243c86dabdba73fb70e`).

> Una suite automatizada en verde **no demuestra conformidad WCAG 2.2 AA completa**. Este informe distingue explícitamente las comprobaciones automatizadas verificadas de las pruebas manuales pendientes con lector de pantalla real.

## 1. Inventario de pantallas y recorridos críticos

| Pantalla / Flujo | Componente principal | Riesgos de accesibilidad relevantes |
|---|---|---|
| Asistente inicial (5 pasos) | `frontend/src/DesktopSetupWizard.tsx` | Gestión del foco en `<dialog>`, cierre con `Escape`, restauración del foco, estado de error no bloqueante |
| Ajustes · Navegador personal y puente | `frontend/src/JudgeSettings.tsx` | 12 estados honestos, etiquetas de radio/combobox, contraste en modo claro/oscuro, regiones `role="status"` |
| Diálogos de confirmación | `frontend/src/ConfirmDialog.tsx` | Sustitución de `window.confirm`, trap y retorno de foco, `aria-busy` durante acciones |
| Editor y práctica | `frontend/src/PracticeScreen.tsx`, `CodeEditor` | Navegación por teclado, contraste de botones/bordes (`>= 3:1`), reflujo a `320 px` / `360 px` |
| Popup MV3 de la extensión | `extension/popup.html` | Semántica, contraste y ausencia de desbordamiento en ventana compacta |

## 2. Comprobaciones automatizadas ejecutadas

Ejecutadas en Playwright Chromium (`--forbid-only --retries=0`) contra `vite preview` sobre el build de producción de `frontend`:

| Suite | Pruebas | Resultado | Criterios WCAG 2.2 cubiertos |
|---|---:|---|---|
| `frontend/tests/desktop-wizard-a11y.spec.ts` | 6 | **6/6 OK** | `1.4.3` Contraste mínimo, `1.4.10` Reflow (`360 px` y `1280 px`), `2.1.1`/`2.1.2` Teclado y sin trampa de foco, `2.3.3` Movimiento reducido, `2.4.3` Orden/retorno de foco, `4.1.2` Nombre/rol/estado |
| `frontend/tests/confirm-dialog-a11y.spec.ts` | 3 | **3/3 OK** | `2.1.1`, `2.1.2`, `2.4.3`, `4.1.2`, `4.1.3` Mensajes de estado |
| `frontend/tests/judge-bridge-settings.spec.ts` | 9 | **9/9 OK** | `1.3.1`, `2.4.6`, `3.3.1`, `4.1.2`, `4.1.3` |
| `frontend/tests/remediation-d-wcag.spec.ts` | 6 | **6/6 OK** | `1.4.3`, `1.4.10` (`320 px`), `1.4.11` Contraste no textual (bordes `.button >= 3:1`), `4.1.3` Live regions sin anidamiento |

### 2.1. Detalle de `desktop-wizard-a11y.spec.ts` (integrada en CI)

Desde esta entrega, `scripts/ci/browser.sh` ejecuta `tests/desktop-wizard-a11y.spec.ts` junto a `tests/confirm-dialog-a11y.spec.ts` dentro del trabajo `PostgreSQL 17 y Playwright` de GitHub Actions:

1. **Flujo completo de 5 pasos en modo autónomo:** navegación por encabezados (`Bienvenida`, `Navegador`, `Extensión`, `Conexión`, `Resumen`), deshabilitación honesta de navegadores ausentes (`Firefox`), selección de `Brave`, delegación externa mediante `openExternal` y cierre con guardado persistente.
2. **Ausencia en modo web convencional:** el asistente modal no se abre cuando `__ALGORA_DESKTOP__.autonomous` no está activo.
3. **Omisión y reapertura con retorno de foco:** `Escape` guarda `skipped: true`, y al reabrir desde Ajustes (`Volver a abrir asistente`) y pulsar `Escape`, el foco regresa exactamente al botón lanzador.
4. **Resistencia ante errores (`/desktop/wizard` HTTP 500):** el fallo muestra el mensaje de error sin atrapar el foco; el botón `Cerrar sin guardar` permite salir de forma segura.
5. **Estado `selectedMissing`, revocación y reflujo:** la tarjeta de navegador avisa cuando el navegador guardado no está disponible, anuncia que cambiar de navegador revocará la sesión activa del puente y no produce desbordamiento horizontal (`scrollWidth <= innerWidth + 1`) ni en `360 px` ni en `1280 px`, en temas claro y oscuro.
6. **Contraste WCAG 2.2 AA y movimiento reducido:** cálculo real de luminancia relativa WCAG (`>= 4.5:1`) sobre todos los textos visibles del diálogo del asistente y de la tarjeta `Navegador personal para ¡Acepta el reto!` tanto en modo `light` como `dark`, bajo `prefers-reduced-motion: reduce`.

## 3. Verificación manual con lector de pantalla (pendiente)

- **Entorno inspeccionado:** Pop!_OS `26.04 LTS` (`COSMIC`, `wayland-1`), **`orca 50.3-0ubuntu0.1`** instalado en el sistema.
- **Estado:** **NO ejecutado manualmente en esta pasada automatizada.** Se requiere una sesión interactiva humana con Orca activo sobre el shell autónomo WebKitGTK (`algora`) para certificar:
  - Anuncio correcto de cambios de estado `role="status"` / `aria-live` sin interrupciones ruidosas.
  - Lectura de paso activo (`aria-current`) y cierre con `Escape` en el asistente de 5 pasos.
  - Navegación con foco visible dentro del editor CodeMirror 6 y del depurador interactivo bajo Wayland/COSMIC.
  - Escalado de zoom al `200 %` y `400 %` sobre monitor real.

## 4. Limitaciones y criterios de cierre

- `axe-core` no está incluido en `frontend/package-lock.json` para evitar añadir dependencias innecesarias en esta fase; en su lugar se ejecutan aserciones DOM y de contraste WCAG por luminancia relativa reales en Playwright.
- Los defectos de contraste detectados previamente en modo oscuro (`--primary`/`--on-primary`, `--green`/`--on-green`) permanecen corregidos y protegidos por regresión en `desktop-wizard-a11y.spec.ts` y `remediation-d-wcag.spec.ts`.
