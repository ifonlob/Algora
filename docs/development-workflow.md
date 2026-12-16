# Contribuir a Algora

`develop` integra cambios y `main` contiene revisiones estables. Abre un pull request (PR) a `develop` para contribuir. Marcar un PR como listo, integrarlo y publicar una versión son decisiones separadas.

## Inicio

1. Describe el problema, el alcance y un criterio de aceptación observable. Consulta [ROADMAP.md](../ROADMAP.md) para el seguimiento, [SPEC.md](../SPEC.md) para requisitos, [ARCHITECTURE.md](../ARCHITECTURE.md) y [los contratos técnicos](arquitectura.md) para invariantes, y [DESIGN.md](../DESIGN.md) para interfaz.
2. Comprueba el estado del repositorio con `git status --short --branch`. Crea una rama desde `develop` actualizado, en tu fork si no tienes permisos de escritura. Usa un nombre breve como `fix/r-107-proteger-plan-personal` o `docs/guia-de-pruebas`. Mantén un PR por cambio coherente.
3. En un checkout cuyo `origin` sea `github.com/ifonlob/Algora`, puedes usar `scripts/task start docs/guia-de-pruebas`: actualiza referencias y crea o reutiliza un worktree. Si reutilizas uno, revisa su estado antes de editar. En un fork usa Git y GitHub directamente para crear la rama y apuntar el PR a `ifonlob/Algora:develop`.

## Entrega

1. Para un defecto reproducible, añade una prueba que falle por la causa esperada y repítela tras corregirlo. Usa datos desechables. Ejecuta `scripts/task check` o las comprobaciones directas de la [guía de verificación](verificacion.md), más las que cubran el cambio. Para persistencia, aislamiento y empaquetado incluye una revisión específica de riesgos y recuperación.
2. Revisa `git diff`, `git diff --cached` y los archivos sin seguimiento. Comprueba credenciales y material privado en **todos** los commits salientes: quitar un archivo en el último commit no lo retira del historial. El [detector de publicación](../scripts/ci/publication.py) lee el índice y detecta patrones conocidos; no sustituye la revisión.
3. Usa commits acotados, por ejemplo `fix(backup): preservar el plan personal`. Abre un borrador con la [plantilla de PR](../.github/PULL_REQUEST_TEMPLATE.md). Incluye objetivo, comandos, resultados reales, servicios simulados y límites. No compartas copias privadas, claves ni trazas con datos personales.
4. Comprueba que los resultados de CI corresponden al último commit del PR y que no quedan bloqueos antes de pedir revisión. Un PR listo no está integrado.

Si tienes acceso de escritura al repositorio de Algora y `gh` autenticado, `scripts/task pr --dry-run TÍTULO ARCHIVO` comprueba el destino sin publicar (requiere acceso de red). `scripts/task pr TÍTULO ARCHIVO` publica sin forzar y crea o actualiza el PR de esa rama a `develop`; no integra. El archivo debe existir y no estar vacío, y el árbol debe estar limpio. `scripts/task ci` consulta checks, `scripts/task review` muestra también revisión y archivos, y `scripts/task ready` exige que el HEAD local coincida con el publicado y que **CI Gate** y los checks hayan pasado. En un fork no uses estos auxiliares: restringen el remoto y el origen del PR de forma deliberada.

## Fallos de CI

Abre los checks del PR en GitHub o consulta `gh pr checks` desde la rama. En la ejecución de Actions, identifica la revisión, el job y el primer fallo causal. Si se puede, reproduce con el mismo comando, versiones y fixtures. Compara con `develop` para distinguir regresión, fallo preexistente, dependencia no disponible e incidencia de infraestructura.

Si la causa está en el cambio, corrige en el mismo PR y vuelve a comprobar. No debilites aserciones o controles ni relances jobs sin una hipótesis. Si persiste un bloqueo, deja el PR en borrador y explica cómo reproducirlo, qué se ha podido comprobar y qué falta. Una cancelación, una omisión o un fallo de infraestructura no son un aprobado.

## Actions y reglas de integración

- [**Algora CI**](../.github/workflows/ci.yml) se ejecuta en PR y pushes a `main` y `develop`, en `merge_group` y manualmente. **CI Gate** agrega los cinco jobs sin filtros de rutas. La integración usa PostgreSQL 17 nuevo, datos sintéticos y red de solo loopback. Consulta [su alcance](verificacion.md#comprobaciones-locales-y-ci) antes de usarla como evidencia.
- [**Capacidad del runner**](../.github/workflows/runner.yml) es manual y exige el sandbox efectivo. La disponibilidad de namespaces, systemd de usuario y cgroups delegados no está garantizada en una VM estándar. Si falla por infraestructura, usa una VM desechable compatible y una revisión de confianza; no conectes un runner persistente ni un equipo personal a PR públicos.
- El job Maven puede guardar su caché. La integración con PostgreSQL y Chromium solo la lee, porque `package -DskipTests` no prepara todos los artefactos de pruebas. Si falta Maven, el wrapper descarga la versión fijada y comprueba su SHA-256. Una caché vacía no elimina la necesidad de acceso a las dependencias.
- Para configurar reglas de rama, exige PR y el check **CI Gate** de **Algora CI**, protege contra borrado y force-push y revisa que no se solapen reglas incompatibles. No hagas obligatorio un workflow manual ni un check con filtros de rutas. Esta recomendación no describe la configuración vigente de GitHub.
- [Dependabot](../.github/dependabot.yml) configura propuestas mensuales a `develop` para Maven, npm, Actions y Compose. Revisa el rango de dependencias, el impacto y los checks antes de integrar actualizaciones. No trates la auditoría npm como una auditoría de todo el producto.

## Distribución y evolución

La [guía de distribución](distribucion.md) describe requisitos, preparación, checksums, instalación y recuperación. `scripts/prepare-release.sh` empaqueta una revisión de `HEAD`; para una entrega formal usa una revisión de confianza con historial y etiquetas disponibles. Revisa los asuntos de commit que aparecerán en el changelog antes de compartir el paquete.

[**Preparar distribución**](../.github/workflows/release.yml) ejecuta el empaquetado en PR que afectan a sus entradas, bajo demanda con una versión SemVer y para etiquetas `v…`. Comprueba los checksums externos e internos y conserva el artefacto siete días. Crear un artefacto no crea una etiqueta ni una publicación, no demuestra que el runner funcione en el equipo de destino y no despliega la aplicación. La publicación y cualquier despliegue requieren una decisión explícita. Antes de exponer la aplicación fuera de loopback, revisa autenticación, aislamiento, gestión de secretos, migraciones y recuperación.
