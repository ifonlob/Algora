# Anexo F — CI/CD de Algora

## Algora CI (`.github/workflows/ci.yml`)

Se ejecuta en PR y pushes a `main` y `develop`, en `merge_group` y manualmente. Jobs:

| Job | Qué comprueba |
|---|---|
| Backend CI | Compilación y suites Maven, incluidas pruebas con PostgreSQL de Testcontainers |
| Frontend CI | TypeScript, build Vite y auditoría npm de producción (umbral alto/crítico) |
| Documentación y seguridad | Enlaces relativos, detección de material privado versionado (`scripts/ci/publication.py`), ShellCheck, comprobación de scripts con Git desechable y `gh` simulado |
| Runner Static CI | Sintaxis del runner e inventario de capacidades de la VM (no certifica aislamiento) |
| PostgreSQL 17 y Playwright | Aplicación y navegador reales con datos sintéticos, red de solo loopback y dobles controlados donde corresponde |

El **CI Gate** (`ci-result`) agrega los cinco jobs sin filtros de rutas y exige éxito de todos; una omisión o cancelación no es un aprobado.

## Preparar distribución (`.github/workflows/release.yml`)

Se ejecuta en PR que afectan a sus entradas, bajo demanda con una versión SemVer y para etiquetas `v…`.

- Empaqueta los archivos permitidos de `HEAD` con `scripts/prepare-release.sh`.
- Versión SemVer 2.0: parche para correcciones, menor para ampliaciones compatibles, mayor para rupturas. Preversiones y metadatos de compilación admitidos.
- En PR se genera una preversión `0.0.0-ci.N` para verificar el proceso.
- Comprueba checksums externos e internos y conserva el artefacto `algora-distribucion` siete días.
- **No crea etiquetas ni publicaciones, no demuestra que el runner funcione en el equipo de destino, no despliega la aplicación.** La publicación y cualquier despliegue requieren una decisión explícita.

## Capacidad del runner (`.github/workflows/runner.yml`)

Workflow manual que exige el sandbox efectivo. Ejecuta la sonda real (`scripts/verify-sandbox.py`). Si la VM no admite los controles, el resultado queda bloqueado o falla.

## Reglas de rama recomendadas

- Rama de integración: `develop`; rama estable: `main`.
- Una issue por rama, creada desde `develop`: `feature/<numero>-<slug>`.
- PR de rama de funcionalidad hacia `develop`; PR de cierre de sprint desde `develop` hacia `main`.
- Exigir PR y el check **CI Gate**; proteger contra borrado y force-push.

## Navegación

[Anterior: Anexo E — Copias privadas](copias.md) | [Índice: docs/README.md](../README.md) | [Siguiente: Anexo G — Bibliografía](bibliografia.md)
