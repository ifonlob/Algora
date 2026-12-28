# Verificación de Algora

Esta guía separa las comprobaciones locales, la integración con PostgreSQL y Chromium, y la ejecución en el sandbox. Usa [los requisitos](../SPEC.md) y [las invariantes](../ARCHITECTURE.md) para elegir qué verificar. No uses un cuaderno personal, una copia privada ni credenciales reales como datos de prueba. Los comandos se ejecutan desde la raíz salvo indicación contraria.

## Comprobaciones locales y CI

Para #102, consulta los [oráculos, medidas y comprobaciones del depurador](depurador.md).
Las sondas con GDB/JDI, las pruebas de caída y Orca requieren un host Linux compatible.

En Linux, usa Git, Bash, JDK 21, Node 24, Python 3.10+ y Docker operativo para las pruebas Maven que levantan PostgreSQL 17 con Testcontainers. El compilador Java del sandbox es independiente del JDK del backend.

```bash
scripts/task check
```

El comando comprueba el diff (incluido el índice y la diferencia entre `HEAD` y `origin/develop`), ejecuta Maven `verify`, reinstala las dependencias web desde el lockfile, comprueba los tipos, compila Vite y valida sintaxis del runner y sus scripts. Requiere el `origin` de Algora y la referencia `origin/develop`. En un fork o sin esa referencia, ejecuta las comprobaciones directamente:

```bash
(cd backend && bash mvnw -B -DfailIfNoTests=true verify)
(cd frontend && npm ci && npm run build)
python3 -m compileall -q runner
bash -n scripts/task
sh -n runner/sandbox.sh
```

Para aislar una regresión, por ejemplo, usa `(cd backend && bash mvnw -B -Dtest=RestorationTest test)`. El build web no ejecuta Playwright. Ninguno de estos comandos comprueba por sí solo el sandbox efectivo.

| Job de [Algora CI](../.github/workflows/ci.yml) | Qué comprueba |
|---|---|
| Backend CI | Compilación y suites Maven, incluidas las pruebas con PostgreSQL de Testcontainers (`JudgeAuditRegressionTest`, `ImporterSourceLimitTest`, `OfficialCloseConcurrencyTest`, entre otras). |
| Frontend CI | TypeScript, build Vite y auditoría npm de producción con umbral alto/crítico. |
| Extensión MV3 | Pruebas unitarias (`manifest-security`, `protocol`, `popup-ux`, `pairing-lock`), `popup-ui.spec.mjs`, `bridge-mv3.spec.mjs` (incluida duplicación nativa y replay S8) y empaquetado determinista `native`/`portable`. |
| Documentación y seguridad | Destinos relativos versionados y patrones de material privado con `python3 scripts/ci/publication.py` (lee el índice, no el árbol de trabajo; no valida fragmentos). ShellCheck (`scripts/ci/*.sh`, `scripts/cert/*.sh`, etc.) y `GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_NOSYSTEM=1 bash scripts/tests/task.sh`: Git real desechable y `gh` simulado, sin publicar. |
| Runner Static CI | Sintaxis y sonda de capacidades de la VM; no ejecuta soluciones ni certifica aislamiento. |
| PostgreSQL 17 y Playwright | Aplicación y navegador reales con datos sintéticos, red de solo loopback y dobles controlados donde corresponde. |
| CI Gate | Exige éxito de los seis jobs; una omisión o cancelación no es un aprobado. |

Para la estabilización y certificación de **Algora v1.2.0**, consulta también
[certificacion-v1.2.0.md](certificacion-v1.2.0.md),
[procedimientos-actualizacion-v1.2.0.md](procedimientos-actualizacion-v1.2.0.md),
[protocolo-g2-interactivo-v1.2.0.md](protocolo-g2-interactivo-v1.2.0.md) y
[titularidad-y-autorizacion-g1.md](titularidad-y-autorizacion-g1.md) y
[dossier-auditoria-2-v1.2.0.md](dossier-auditoria-2-v1.2.0.md), además del
arnés de mutantes `python3 scripts/cert/verify-mutants.py`.

## Integración aislada con PostgreSQL y Chromium

Usa el job **PostgreSQL 17 y Playwright** de CI como referencia. Para reproducirlo en una VM Linux desechable, usa una revisión de confianza, Docker, `ip`, `jq`, `curl`, `nsenter`, `setpriv`, `psql`, `pg_isready` y permisos para entrar al namespace de red. Descarga y compila las dependencias antes de aislar la red:

```bash
(cd backend && bash mvnw -B -DskipTests package)
(cd frontend && npm ci && npm run build && ./node_modules/.bin/playwright install --with-deps chromium)
```

En una shell Bash, crea un contenedor nuevo. Las credenciales de este ejemplo son solo para la fixture sin puertos publicados. `sudo` se usa para entrar al namespace; el script vuelve al usuario normal y recibe un entorno limpio.

```bash
(
  set -euo pipefail
  db=$(docker run -d --network none --tmpfs /var/lib/postgresql/data \
    -e POSTGRES_DB=algora_ci -e POSTGRES_USER=algora_ci -e POSTGRES_PASSWORD=ci-only \
    postgres:17-bookworm@sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7)
  trap 'docker rm -fv "$db" >/dev/null' EXIT
  pid=$(docker inspect --format '{{.State.Pid}}' "$db")
  sudo nsenter --net="/proc/$pid/ns/net" -- \
    setpriv --reuid="$(id -u)" --regid="$(id -g)" --clear-groups --no-new-privs \
    env -i HOME="$HOME" PATH="$PATH" CI=true bash scripts/ci/browser.sh
)
```

[`browser.sh`](../scripts/ci/browser.sh) rechaza redes distintas de loopback y bases que no estén vacías o no sean PostgreSQL 17. Levanta Spring y la web compilada; Flyway aplica el esquema. Las etapas comparten la misma base y tienen un orden fijo:

| Fixture o prueba | Evidencia y límite |
|---|---|
| [`persistence.py`](../scripts/ci/persistence.py) | API real: protección de un plan como único dato personal, carrera entre guardar y restaurar, cambio de generación e historial. No prueba la recuperación del volumen físico. |
| [`catalog-fixture.sql`](../scripts/ci/catalog-fixture.sql) y [Playwright](../frontend/tests) | Filtrado y paginación, editor y recuperación, tutor, práctica, decisiones adaptativas y plantillas por esquema. Chromium usa un worker y CI no reintenta. Algunos casos interceptan HTTP para controlar fallos o respuestas; el catálogo sembrado no prueba descargas de la fuente oficial. |
| [`learning-chronology.sql`](../scripts/ci/learning-chronology.sql) y [`learning-chronology.sh`](../scripts/ci/learning-chronology.sh) | Fechas y evidencias controladas frente al dashboard real: un repaso anterior no consolida; el posterior solo cuenta si cumple los demás requisitos. |
| [`run_snapshot.py`](../scripts/ci/run_snapshot.py) | El runner HTTP controlado fija el orden de respuestas para verificar atribución tardía a código, pruebas y perfil originales. Comprueba comparación, truncamientos, errores y separación del veredicto oficial. No ejecuta compiladores. |

El job no llama al tutor remoto, no importa el catálogo oficial y no prueba el sandbox. Para repetirlo, crea otra base vacía; no vuelvas a sembrar un cuaderno usado. Para una prueba de navegador dirigida, usa el frontend de una instancia desechable con Chromium instalado. Por ejemplo, con la ficha inicial #149 y sin proveedor activo:

```bash
RETOLAB_E2E_URL=http://127.0.0.1:5174 npm --prefix frontend run test:e2e -- \
  tests/ci-tutor.spec.ts --grep 'la pista local' --retries=0
```

Revisa las precondiciones antes de seleccionar otros casos: algunos dependen de la fixture SQL, de muestras reales o de un runner disponible.

## Sandbox real

Usa una VM desechable Debian/Ubuntu de confianza, sin datos ni secretos, con Python, Bubblewrap, `/usr/bin/dash`, OpenJDK 17, GCC y G++, namespaces habilitados y systemd de usuario con cgroups v2 y controladores `memory` y `pids` delegados. Ejecuta como usuario no root:

```bash
systemctl --user show-environment >/dev/null
python3 runner/server.py --check
python3 scripts/verify-sandbox.py
```

El primer probe del runner comprueba qué perfiles pueden compilar y ejecutar. La [sonda del sandbox](../scripts/verify-sandbox.py) levanta su propio runner temporal y prueba Java, C y C++, diagnóstico de compilación, plazo, límite de salida, namespace de red separado, montajes de solo lectura y entorno sin herencia de secretos. Comprueba `memory.max` y `pids.max`, cancelación HTTP, apagado ordenado (`SIGTERM`) y recuperación tras `SIGKILL` del runner: verifica la retirada de descendientes, unidad, cgroup y temporales, y que un trabajo nuevo funcione tras reiniciar. No simula la caída del host ni agota memoria o tareas. La recuperación de trabajos persistidos en el backend se comprueba por separado en `JobRecoveryTest`.

El workflow manual [Capacidad del runner](../.github/workflows/runner.yml) ejecuta la sonda real. Si la VM no admite los controles, el resultado queda bloqueado o falla: no desactives Bubblewrap ni ejecutes soluciones directamente. C17 y C++11 usan compiladores locales; `javac --release 7` con OpenJDK 17 no reproduce una JVM 7. Para probar ese perfil usa un JDK 7 completo y verificado, con `RETOLAB_SANDBOX_JDK7`, y registra qué perfil se anunció. Ningún perfil local reproduce todos los límites ni las pruebas privadas del juez.

## Prueba integral con muestras públicas

A diferencia de CI, [`scripts/verificar.py`](../scripts/verificar.py) usa el importador, el runner y el catálogo público reales. Necesita acceso autorizado a la fuente pública y al menos 20 fichas con muestras; la cobertura depende de la fuente en el momento de la prueba. En un checkout limpio sin `.env` ni credenciales heredadas, reserva un proyecto Compose nuevo y puertos libres. Ejemplo para una VM de pruebas:

```bash
export COMPOSE_PROJECT_NAME=algora-verificacion-local
export RETOLAB_DB_PORT=55444 RETOLAB_API_PORT=8744 RETOLAB_WEB_PORT=5174 RETOLAB_RUNNER_PORT=8745
export RETOLAB_DB_USER=retolab RETOLAB_DB_PASSWORD=solo-prueba-local
export RETOLAB_JDBC_URL=jdbc:postgresql://127.0.0.1:55444/retolab
export RETOLAB_LOAD_SAMPLES=true RETOLAB_ENV_FILE=/dev/null
export RETOLAB_AI_URL=http://127.0.0.1:1 RETOLAB_AI_MODEL='' RETOLAB_AI_KEY=''
./scripts/dev
```

Desde otra terminal, con la instancia ya arrancada:

```bash
python3 scripts/verificar.py --url http://127.0.0.1:8744 --base-desechable
```

La prueba exige un espacio personal vacío. Crea y borra datos sintéticos: comprueba guardado y conflictos, Java real, atribución de resultados, restauración de revisión, dos importaciones idempotentes, seguimiento y restauración JSON. Para el escenario `--solo-fallo-ejecutor`, usa otra base nueva y arranca solo el JAR que construyó Maven, con los mismos ajustes de base y API, pero sin runner ni `RETOLAB_RUNNER_TOKEN`; verifica fallo sin veredicto y conservación de la revisión. Para repetir cualquier recorrido usa un proyecto y volumen nuevos. `Ctrl+C` detiene el arranque de desarrollo; `docker compose stop db` con el proyecto de prueba seleccionado conserva su volumen. Nunca borres un volumen personal para preparar una prueba.

## Instalador portable: actualización y recuperación (#129)

Con Docker, JDK 21 y cada tarball publicado de 1.0.0 y 1.1.0, ejecuta
`python3 -Bu scripts/tests/portable_rollback.py ANTERIOR.tar.gz CANDIDATO.tar.gz`.
La prueba verifica el SHA-256 anterior y usa los dos JAR por HTTP, un PostgreSQL
17 desechable y el código de activación del ZIP. Sustituye el gestor de servicios
y redirige las herramientas PostgreSQL al contenedor. Inyecta fallos al copiar,
restaurar, ejecutar DDL, activar, comprobar generación y recuperar. Interrumpe
el proceso inmediatamente después de ambos intercambios. Comprueba OID, esquema,
generación, tablas exportadas, BKT, Elo, reintento y sumas de los volcados.

El flujo manual **Preparar distribución** instala el ZIP publicado de 1.1.0
en un invitado real sobre Ubuntu 24.04 x86-64 con KVM. Induce el fallo solo
después de que respondan los perfiles y PostgreSQL confirme V19, comprueba la
vuelta al OID original en V18 y reintenta con el ZIP candidato sin instrumentar.
El tarball 1.0.0 se prueba además con `upgrade.py` en otro clúster del invitado.

## Estrategia de pruebas

Elige la prueba más pequeña que observe el requisito. Ante un defecto reproducible, comprueba primero que falla por la causa esperada y luego que el mismo caso pasa. Usa dobles para ordenar respuestas y simular desconexiones; usa PostgreSQL 17 real para restricciones, carreras y rollback, Chromium para coordinación entre pestañas, y el sandbox para límites y limpieza efectivos. Para fechas y estados asíncronos, fija el reloj o las filas y espera eventos, no pausas arbitrarias. Completa cambios visuales con ambos temas, teclado, foco y anchuras representativas según [los criterios de diseño](../DESIGN.md#26-verificación-visual-y-definition-of-done).

### Pruebas basadas en propiedades

Conserva casos de regresión pequeños, semillas reproducibles y un oráculo independiente. Empieza con pruebas parametrizadas de JUnit o fixtures explícitas:

- **Comparación:** CRLF se normaliza a LF según `lf-exacto-v1`; espacios, Unicode y salto final siguen siendo significativos. No exijas idempotencia fuera del dominio sin CR aislado: `\r\r\n` puede necesitar dos pasadas. Una prueba sin salida esperada no acredita corrección.
- **Persistencia y copias:** restaurar no modifica revisiones históricas ni borra otros lenguajes. Prueba relaciones inválidas, plan como único dato, escrituras con generación antigua y fallo sin escrituras parciales. `RestorationTest` cubre formatos antiguos, anclas Elo portables en v5 y rechazo de copias sobre los límites de filas y bytes; las credenciales se excluyen y el permiso remoto no se restaura.
- **Catálogo:** repetir un lote válido conserva identidades y datos personales; un lote parcial no borra información válida. Prueba cambios de huella, invalidación de estimaciones provisionales y protección de clasificaciones revisadas. Las suites `Importer*Test`, `CatalogCoverageInventoryTest` y `ClassificationReviewTest` permiten comprobar estas reglas sin depender de un recuento en vivo.
- **Aprendizaje:** prueba bordes de 60/30 días, revisiones distintas, evidencia deduplicada, autonomía y repaso posterior. Los fallos de infraestructura y la evidencia no elegible no se convierten en negativos. Con fixtures y reloj fijo verifica la reconstrucción de proyecciones, los desempates, la correspondencia elección/práctica y que un cambio de reto no reatribuya evidencias. Los tests de BKT, Elo, FSRS e híbrido verifican reglas y reconstrucción mecánica, no calibración, paridad con bibliotecas de referencia ni eficacia pedagógica.

### Identificación de proveedor y claves del tutor

La práctica y la pista inicial funcionan sin configurar IA. Para probar el transporte con un servidor local compatible, configura `RETOLAB_AI_URL` (base de la API, por ejemplo `http://127.0.0.1:8746/v1`) y `RETOLAB_AI_MODEL` en la instancia desechable antes de arrancar. Comprueba `/v1/models` y un modelo que soporte la respuesta estructurada de `/v1/chat/completions`. Ejecuta el recorrido integral sobre una base nueva añadiendo `--con-ia-local`; comprueba intercambio, revisión y modelo registrados, y ausencia de propuesta de código en nivel 3. Se ha comprobado el intercambio con llama.cpp y Qwen2.5-0.5B-Instruct, no su calidad pedagógica.

En **Ajustes → Tutor y privacidad** se puede configurar una clave temporal de NVIDIA o usar la configuración de arranque del servidor. Guardar una clave no autoriza el envío de código. La clave temporal reside en el proceso del backend y viaja solo como autenticación al destino configurado, no como contexto ni dentro de la copia. Para comprobar alta, retirada y cancelación ante cambio de proveedor usa credenciales sintéticas y un doble. Las pruebas de contrato no acreditan el endpoint alojado, la cuota ni el coste. No cambies de proveedor ni envíes información real para superar una prueba.

### T05 · Intercalaciones del proveedor

PR #126, #125 (F-012, F-016, F-017, INV-10 e INV-14). [Modelo de confirmación](arquitectura.md#t05--confirmación-y-revocación-del-proveedor-125). Desde la raíz, `python3 scripts/tests/t05.py` enumera las permutaciones de reserva, fin SQL, publicación, sustitución, limpieza, captura y devolución de lectura, admisión e intercambio. Cruza fijo/temporal, alta/retirada, commit/rollback de cada operación y presencia/ausencia de limpieza. Excluye órdenes incompatibles con los bloqueos y la exigencia de inactividad. Son **152 064 combinaciones admisibles** del modelo acotado, no ejecuciones JDBC. Los controles negativos introducen por separado la confirmación obsoleta y la comparación con la referencia física; ambos deben detectarse.

Desde `backend/`, con JDK 21, Docker y Testcontainers:

```sh
./mvnw -B -ntp -Dtest=WorkspaceProviderRevocationTest,ChatProviderTest,TutorTest test
./mvnw -B -ntp -DfailIfNoTests=true verify
```

`WorkspaceProviderRevocationTest` arranca PostgreSQL 17 con Flyway y un proveedor HTTP sintético en loopback. `CommitGate` retiene el hilo **después** del commit físico, antes de publicar o limpiar. Los límites de espera detectan bloqueos; los órdenes los fijan barreras, no pausas temporizadas. Para reproducir el RED inicial, ejecutar solo esa clase en `b053c91` (producto `2000e2c` más pruebas): 21 casos, 12 fallos, cero errores. La implementación está en `348b9f0`.

| Orden observado | Oráculo |
|---|---|
| B1: commit de `configure` o `remove` de G1 → commit de `delete` o `restore` → soltar primero uno u otro hilo (2 × 2 × 2) | MockMvc: `409 espacio_cambiado`; ni siquiera al limpiar primero cambia la versión fija observada en G2. Antes hubo seis falsos éxitos y dos rotaciones tras rechazo. |
| B2: `delete` o `restore` → limpieza retenida o sin notificación local (2 × 2) | Renovar permiso y consentir la versión publicada: `QUEUED → DONE`, una consulta de modelos y una petición al modelo fijo, sin la credencial temporal. Antes: cuatro `CANCELED`. |
| Reserva G1 de alta o retirada → reemplazo con commit o rollback (2 × 2) | La reserva impide una admisión avanzada o escritura competidora en G1. Si gana G2, su consulta y nueva configuración funcionan incluso antes de finalizar G1. Si se revierte la sustitución, se aplica exactamente la versión reservada. |
| Publicación antes de la sustitución | Otra conexión lee la versión aplicada y `FOR UPDATE NOWAIT` devuelve SQLSTATE `55P03` en la sección de confirmación. Al liberar el bloqueo, el borrado sí puede sustituir el espacio. |
| Rollback, lecturas y transporte | Fallo diferido de commit con trabajo pendiente, rollback exterior, `rollbackOnly` silencioso, GET antiguo, dos proveedores sobre la misma base y cambio durante `/models`. Ninguna lectura revoca una versión ni se reenvía código al proveedor sustituto. |

El 23-12-2026 se contrastó también con Tomcat y el planificador de Spring en una JVM, PostgreSQL 17.12 desechable y HTTP sintético. Reproducción: registrar las barreras de prioridad máxima en las transacciones de las peticiones seleccionadas (`Db.write` y `Db.replace`), sin modificar resultados JDBC. Retener PUT y borrado, liberar PUT: `409 espacio_cambiado`. Configurar G2 antes de soltar el borrado: `200`, versión conservada. Restaurar una copia vacía reteniendo su limpieza, reactivar `allowAi` y solicitar una pista de nivel 3 para #116 con el `providerVersion` de `/services`: `202 → DONE` antes de liberar la restauración, dos intercambios sin cabecera de credencial y versión estable. Esta sonda externa complementa las pruebas versionadas; `ChatProviderTest` y `TutorTest` usan dobles.

Regresión local con el producto `348b9f0` y las pruebas de `3d3c398`: `verify` contó 556 casos, cero fallos o errores y una omisión (`algora.benchmark` opcional); 27 de ciclo de vida, 3 de transporte y 6 de tutor superados. `npm run build`, runner `python3 -m unittest discover -s runner` (38), `portable.py` (2), `scripts/tests/task.sh` y los dos manifiestos de `scripts/ci` (`debug` y `consolidation`, 4 cada uno) correctos. Los manifiestos privados de #104 se verificaron con `sha256sum --strict -c`: `frozen.sha256` desde el repositorio (35/35) y `verified-27eedf4.sha256` desde la carpeta de evidencias (78/78). Es una comprobación de integridad, no una recertificación del corpus.

T17: dos órdenes, **7/7 en cada uno**. Para cada orden usar dos bases PostgreSQL 17 nuevas (`editor_flow`, `editor_resume`), desactivar la carga de muestras, aplicar `scripts/ci/editor-samples.sql` tras Flyway, conectar Vite al backend desechable y al runner local aislado y verificar que `/workspace` coincide con la generación SQL. Desde `frontend/`, con `RETOLAB_E2E_URL` y `ALGORA_E2E_GENERATION` de cada instancia, ejecutar `npm run test:e2e -- --forbid-only --retries=0` con estos argumentos:

- `editor_flow`: abrir por API una sesión heredada de #117. Ejecutar `tests/confirm-ac.spec.ts` (2) y `tests/flujo-real.spec.ts --grep-invert 'sesión abandonada'` (4) en invocaciones separadas. Invertir el orden en la segunda pasada.
- `editor_resume`: `tests/flujo-real.spec.ts --grep 'sesión abandonada'` (1). Con #217 sin actividad previa se comprueba la elección nueva y su repetición idempotente.

Regresiones #144 y #145: en un worktree limpio con los requisitos de [G2](recuperacion-g2.md),
ejecutar `python3 scripts/g2.py prepare` y `python3 scripts/g2-regressions.py`. Este último
usa dos bases nuevas de PostgreSQL 17 en memoria, muestras sintéticas de `editor-samples.sql`
y el runner local. Primero ejecuta la sesión abandonada aislada y las comprobaciones de
Historial. Después ejecuta `flujo-real.spec.ts` completo en `editor_flow`. El segundo
escenario deja #217 suspendido; si se vuelve a ofrecer debe retomarse con `/resume` y
conservar su identidad. Cuando no existe una sesión suspendida para la misma modalidad,
se exige `/choice` con el ID de la decisión mostrada. En ambos casos se comprueba `previous`.
La generación del proxy debe coincidir con la de la base creada antes de cargar las muestras.
No se ejecuta el importador remoto. Los entornos se retiran al terminar, incluso si falla Playwright.

### Contexto y consentimiento del tutor (R-109)

`TutorTest`, `ChatProviderTest` y [`ci-tutor.spec.ts`](../frontend/tests/ci-tutor.spec.ts) cubren distintos niveles del contrato. Comprueba destino y consentimiento por consulta; cambiar código, lenguaje, adjunto o preferencias exige confirmar de nuevo. La ficha y muestras públicas solo se adjuntan si corresponden a la fuente de la consulta. Notas, enunciado privado y objetivo del plan quedan fuera. Comprueba también revocación, respuesta estructurada inválida y rechazo de una propuesta obsoleta. Una respuesta del tutor no altera la revisión sin una acción explícita ni crea evidencia de habilidad.

### Evaluación del tutor

Versiona corpus autorizado o sintético, instrucciones, esquema y rúbrica. Incluye Java, C y C++, niveles de ayuda, errores, falta de evidencia, casos límite, complejidad, restricciones como «sin sort» y texto no confiable tratado como datos. Separa tres resultados: **transporte y recuperación** (timeout, cuota, truncamiento y cancelación), **contrato y privacidad** (esquema, contexto autorizado y efectos), y **calidad pedagógica** (corrección, graduación, claridad, continuidad del enfoque y ausencia de spoilers). Compara modelos con los mismos casos y parámetros documentados y revisión humana o referencia independiente; el éxito HTTP o el JSON válido no certifican la enseñanza.

## Resultados de referencia y cómo informar

- La [primera ejecución pública de CI](https://github.com/ifonlob/Algora/actions/runs/47545896754) pasó sus seis jobs en `38447fb`. La VM no pudo crear los namespaces de la sonda y no acreditó ejecución de soluciones. La [preparación de distribución](https://github.com/ifonlob/Algora/actions/runs/47545896822) produjo un artefacto con checksums del tar y de sus archivos internos.
- En una comprobación anterior sobre un host compatible, la sonda real compiló y ejecutó muestras de los tres lenguajes. La cancelación y `SIGTERM` retiraron los procesos, la unidad, el cgroup y los temporales. Ese resultado no incluye la prueba de `SIGKILL` de la sonda actual.
- En PostgreSQL 17 y Chromium se comprobó recuperación del borrador, restauración con revisión nueva, protección del plan y de pestañas antiguas, y cambio entre recomendaciones sin perder el borrador ni duplicar elecciones. Los dobles de red y del juez se cuentan por separado; superar muestras locales no equivale a una aceptación oficial.

Al informar en un PR, indica revisión, entorno, comandos, fixtures, resultados y limitaciones. Separa éxitos, fallos, omisiones y bloqueos y distingue servicios reales de dobles. No adjuntes volcados, trazas de datos privados ni credenciales. Vincula al check de la revisión evaluada: los resultados de referencia no acreditan el estado actual. Véase [el flujo de contribuciones](development-workflow.md).
