# 8. Despliegue y distribución

## Modelo de despliegue

Algora es una aplicación **local, privada y monousuario**, ligada a `127.0.0.1`. No se declara autenticación ni separación multiusuario en el estado actual. Antes de exponer la aplicación fuera de loopback, hay que revisar autenticación, aislamiento, gestión de secretos, migraciones y recuperación.

Los servicios se componen de:

- **PostgreSQL 17** (Docker Compose, imagen fijada en `compose.yaml`): base de datos del cuaderno, migraciones Flyway versionadas.
- **Backend** (Spring Boot 3.5, Java 21): API `/api/v1`, web compilada en release, integración con runner, importación y tutor.
- **Runner** (Python 3, Bubblewrap, cgroups v2, systemd de usuario): ejecución aislada de código.
- **Frontend** (React 19, Vite): en desarrollo se sirve desde Vite (puerto 5173) con proxy de `/api`; en release lo sirve Spring Boot.

Puertos por defecto: release `8741` (API + web), desarrollo `5173` (Vite).

## Servicios y contenedores

El fichero `compose.yaml` define el servicio de PostgreSQL 17. El backend y el runner se arrancan localmente con `./scripts/start-release.sh` (release) o `./scripts/dev` (desarrollo).

No se utilizan contenedores privilegiados para el motor local ni se cambia GRUB. El aislamiento de esta versión privada comparte el kernel Linux; no sustituye una máquina virtual dedicada para código anónimo, multiusuario o expuesto en red.

## Flyway y migraciones

Las migraciones Flyway están versionadas (V1–V16) y fijan dominio e integridad mediante claves y restricciones. Principios:

- Migraciones y compatibilidad por delante de cambios destructivos.
- Las copias v1–v3 siguen legibles (formato version-aware; restauran con cero observaciones).
- Cada migración aditiva evoluciona conjuntamente el formato de copia, validación, restauración, borrado y comprobación de destino vacío.
- No se reasignan resultados históricos ni se validan automáticamente pruebas y clasificaciones anteriores ante una nueva versión de fuente.

Migraciones relevantes del motor adaptativo:

| Migración | Contenido |
|---|---|
| V8 | Tabla `learning_observation` (R-601, `oportunidades-v1`); V7 reservado en otra línea |
| V10 | `bkt_shadow_snapshot` (maestría BKT, caché reconstruible) |
| V11 | `elo_anchor` (anclas de dificultad) y `elo_shadow_snapshot` (por compatibilidad, ya no se lee ni publica) |
| V12 | `practice_session.review_rating` (valoración de repaso, R-604) |
| V13 | `fsrs_shadow_snapshot` (estado FSRS-7, guarda anti-NaN con `CHECK` de rango y finitud) |
| V14 | `adaptive_decision` y `adaptive_choice` (captura de decisiones, R-610) |
| V15 | `official_result`: `declared_at`, `client_operation_id`, `session_id`, `corrects_id` (R-610 corrección A/B) |
| V16 | `practice_session.start_level`, `start_concept`, `start_classification_version` (foto inicial de sesión, R-611 fase 4) |

## CI/CD

### Algora CI (`.github/workflows/ci.yml`)

Se ejecuta en PR y pushes a `main` y `develop`, en `merge_group` y manualmente. Jobs:

1. **Backend CI**: compilación y pruebas Maven con PostgreSQL de Testcontainers.
2. **Frontend CI**: TypeScript, build Vite y auditoría npm de producción.
3. **Documentación y seguridad**: enlaces, material privado, ShellCheck, scripts con Git desechable.
4. **Runner Static CI**: sintaxis del runner e inventario de capacidades de la VM.
5. **PostgreSQL 17 y Playwright**: aplicación y navegador reales con datos sintéticos, red de solo loopback.

El **CI Gate** agrega los cinco jobs sin filtros de rutas; exige éxito de todos. La integración usa PostgreSQL 17 nuevo, datos sintéticos y red de solo loopback.

### Preparar distribución (`.github/workflows/release.yml`)

Se ejecuta en PR que afectan a sus entradas, bajo demanda con una versión SemVer y para etiquetas `v…`.

- Empaqueta los archivos permitidos de `HEAD` con `scripts/prepare-release.sh`.
- Versión SemVer 2.0: parche para correcciones, menor para ampliaciones compatibles, mayor para rupturas. Preversiones y metadatos de compilación admitidos.
- En PR se genera una preversión `0.0.0-ci.N` para verificar el proceso.
- Comprueba checksums externos e internos y conserva el artefacto `algora-distribucion` siete días.
- **No crea etiquetas ni publicaciones, no demuestra que el runner funcione en el equipo de destino, no despliega la aplicación.** La publicación y cualquier despliegue requieren una decisión explícita.

### Capacidad del runner (`.github/workflows/runner.yml`)

Workflow manual que exige el sandbox efectivo. Ejecuta la sonda real (`scripts/verify-sandbox.py`). Si la VM no admite los controles, el resultado queda bloqueado o falla: no se desactiva Bubblewrap ni se ejecutan soluciones directamente.

## Instalación y arranque

### Desde release v1.0.0

Descargar `algora-1.0.0.tar.gz` y `SHA256SUMS` de la release oficial. Verificar checksums, extraer, crear `.env` a partir de `.env.example`, cambiar `RETOLAB_DB_PASSWORD` y ejecutar `./scripts/start-release.sh`. Abrir `http://127.0.0.1:8741`.

### Desde código fuente

Clonar la etiqueta o la rama `develop`, crear `.env`, ejecutar `./scripts/dev`. Abrir `http://127.0.0.1:5173`.

## Actualización

Antes de actualizar:
1. Exportar la copia privada del cuaderno desde Ajustes.
2. Conservar el `.env` aparte.
3. Extraer cada versión en un directorio nuevo.
4. No arrancar un binario antiguo contra una base ya migrada: usar un proyecto y volumen nuevos y una copia compatible.
5. Verificar que se puede restaurar la copia en un espacio desechable vacío.

## Recuperación

### Copias privadas

Exportar el JSON del cuaderno desde Ajustes y guardarlo fuera del volumen. Excluye secretos, pero contiene el trabajo del usuario.

La restauración:
- Requiere un destino sin datos personales.
- Valida las relaciones en una transacción.
- Desactiva el permiso remoto del tutor.
- Protege frente a pestañas antiguas.
- `learning_observation` forma parte del espacio `PERSONAL` (espacio vacío y borrado).
- Las copias v1 y v2 siguen legibles; al restaurar una copia de versión 1 se añade Java a sus borradores y revisiones.
- `Backup.restore` considera ocupadas también las preferencias distintas de las predeterminadas (con excepción de impresiones automáticas mostradas sin elección).

### Recuperación de trabajos

| Trabajo | Estado al reiniciar el backend |
|---|---|
| Ejecución en compilación o ejecución | `FAILED` con diagnóstico de reinicio; conserva revisión, perfil, pruebas y resultados parciales confirmados |
| Ejecución en cancelación | `CANCELED` |
| Ejecución en cola | Puede procesarse con su revisión y pruebas originales; caduca a los 30 minutos |
| Consulta del tutor remota | `FAILED`; se necesita una consulta nueva y su consentimiento |
| Importación activa | Vuelve a `QUEUED` con el mismo identificador; se conserva el catálogo ya confirmado |

Tras una terminación abrupta, verificar o detener las unidades de systemd asociadas antes de eliminar temporales. El runner no reanuda trabajos de su memoria perdida.

## Verificaciones

### Tras la instalación

- [ ] `http://127.0.0.1:8741` responde (release) o `5173` (desarrollo).
- [ ] El catálogo lista fichas y los filtros se aplican.
- [ ] Ajustes → Compiladores locales muestra los perfiles disponibles.
- [ ] Se puede crear un borrador, ejecutar una muestra y ver el resultado.
- [ ] Los registros rotativos se escriben en `.retolab/`.

### Verificación post-despliegue (registro de evidencias)

El registro de evidencias —qué se ejecutó, contra qué servicios y con qué límites— vive en `docs/verificacion.md`. CI ejecuta las cinco jobs y el CI Gate; los resultados de referencia no acreditan el estado actual.

### Preparar distribución

El flujo comprueba el empaquetado en cambios pertinentes; descargar el artefacto `algora-distribucion` y descomprimir el ZIP de Actions antes de verificarlo (`sha256sum -c SHA256SUMS`, extraer y volver a verificar).

## Navegación

[Anterior: 07-pruebas.md](07-pruebas.md) | [Índice: docs/README.md](README.md) | [Siguiente: 09-manual-usuario.md](09-manual-usuario.md)
