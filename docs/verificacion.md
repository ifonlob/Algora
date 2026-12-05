# Verificación de Algora

## Evidencia del flujo CI/CD (5 de diciembre de 2026)

Base `e4974b0`, rama `ci/github-actions-workflow`, Linux x86-64. `scripts/task check`: Maven verify (7 pruebas JUnit), instalación desde el lockfile, TypeScript, Vite y sintaxis del runner. `bash scripts/tests/task.sh`: Git real en un repositorio temporal con espacios, remoto bare y API gh simulada; creación, reutilización, preservación de cambios, rechazo de destinos no autorizados y límite de intentos. Los siete comandos aparecen en el registro local `/api/command` de OpenCode 2.4.5 consultado con la ubicación del worktree.

La integración se prueba con PostgreSQL 17 vacío y red de solo loopback. `python3 scripts/verify-sandbox.py` compiló y ejecutó las tres muestras reales y comprobó diagnósticos, tiempo, volumen de salida, namespace de red distinto, montaje de entradas de solo lectura, entorno sintético sin herencia, cancelación y retirada de la unidad. Esto no exhausta las garantías de memoria, procesos o reinicio; una prueba estática no acredita ninguna de ellas.

El estado remoto se consulta para el HEAD concreto del PR (`scripts/task ci`): la validación local, `actionlint`, ShellCheck y el registro de los comandos no sustituyen ese resultado. Para repetir las comprobaciones y diagnosticar omisiones o cancelaciones del **CI Gate**, consulta [la guía de desarrollo](development-workflow.md).

**Primera ejecución publicada, PR #2, `38447fb`:** [Algora CI](https://github.com/ifonlob/Algora/actions/runs/47545896754) pasó sus seis jobs, con 7 pruebas JUnit y 9 de navegador sin reintentos. La VM tenía bus systemd de usuario y controladores `memory` y `pids`; no tenía `bwrap` instalado y el usuario no pudo crear los namespaces de la sonda. No acredita ejecución de soluciones. La [preparación de distribución](https://github.com/ifonlob/Algora/actions/runs/47545896822) produjo un artefacto descargable: se verificaron el SHA del tar y sus 27 sumas internas. Dos compilaciones locales independientes de esa revisión y versión produjeron archivos idénticos.

**Sonda local ampliada:** se leyó `memory.max=402653184` y `pids.max=48` en dos cgroups propios. Tanto la cancelación HTTP como `SIGTERM` retiraron los dos procesos de prueba, la unidad, el cgroup y el temporal. Un servicio nuevo rechazó el identificador anterior y completó una muestra nueva. No se provocó agotamiento de recursos ni cierre abrupto.

## Reproducir

Compilación y pruebas de importación y comparación:

```bash
(cd backend && ./mvnw test)
(cd frontend && npm ci && npm run build)
python3 runner/server.py --check
```

La comprobación integral usa una **base desechable y sin trabajo personal**.
El script se niega a iniciar la prueba de borrado y restauración si ya hay
datos personales. Usa un nombre de base nuevo si ya existe el del ejemplo.
Primero detén otras instancias del frontend de este proyecto.

```bash
docker compose up -d --wait db
docker compose exec -T db createdb -U retolab retolab_pruebas_nueva
RETOLAB_ENV_FILE=/dev/null \
RETOLAB_JDBC_URL=jdbc:postgresql://127.0.0.1:55432/retolab_pruebas_nueva \
RETOLAB_WEB_PORT=5174 RETOLAB_API_PORT=8744 RETOLAB_RUNNER_PORT=8745 \
./scripts/dev
```

En otra terminal, ajusta los puertos y las credenciales si no usas los valores
locales del ejemplo:

```bash
python3 scripts/verificar.py --url http://127.0.0.1:8744 --base-desechable
```

Para navegador, levanta la aplicación sobre otra base de pruebas sin veredictos
declarados. En **Ajustes → Importación desde ¡Acepta el reto!**, ejecuta
**Actualizar todos los volúmenes y conceptos** y espera a que termine antes de
probar el catálogo. Playwright debe disponer de Chromium (`npx playwright
install chromium` desde `frontend/` si aún no está instalado).

```bash
cd frontend
RETOLAB_E2E_URL=http://127.0.0.1:5174 npm run test:e2e
```

Para verificar la caída del ejecutor, arranca el JAR
`backend/target/retolab-0.1.0.jar` con la base desechable y el puerto de API
configurados, sin proceso de ejecución ni `RETOLAB_RUNNER_TOKEN`. Usa
`scripts/verificar.py` con `--solo-fallo-ejecutor`.

### Proveedor IA usado en la prueba

Se usó `llama.cpp` **b12949** en CPU, con el modelo
[Qwen2.5-0.5B-Instruct-GGUF](https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF)
de la revisión `9217f5db79a29953eb74d5343926648285ec7e67`, cuantización `Q4_K_M`
(491 MB). El SHA-256 del archivo fue
`74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db`.
La API publicada por este motor documenta
[`/v1/models` y `/v1/chat/completions`](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md).
Tras descargar y comprobar el archivo `qwen2.5-0.5b-instruct-q4_k_m.gguf`, se puede
usar así en x86-64:

```bash
docker create --rm --name retolab-ia-local \
  -p 127.0.0.1:8746:8080 --cpus=4 --memory=3g \
  ghcr.io/ggml-org/llama.cpp@sha256:f3bf4308f17e330921de2d9e7777c07617ed645dfbe59e7f5cca79523e0cd214 \
  --model /model.gguf --alias retolab-verificacion --host 0.0.0.0 \
  --ctx-size 4096 --threads 4 --parallel 1
docker cp qwen2.5-0.5b-instruct-q4_k_m.gguf retolab-ia-local:/model.gguf
docker start retolab-ia-local
curl -fsS http://127.0.0.1:8746/v1/models
```

Reinicia la instancia de prueba con `RETOLAB_AI_URL=http://127.0.0.1:8746/v1`
y `RETOLAB_AI_MODEL=retolab-verificacion`. Para incluir el proveedor en la prueba
integral, añade `--con-ia-local` y usa una base desechable limpia. Esta prueba
comprueba el intercambio, el modelo y la revisión registrados, y la ausencia
de propuesta de código en nivel 3. El modelo pequeño sirve para verificar
la conexión; su calidad didáctica no se da por certificada. No se conectó a
OpenAI ni a otro proveedor de pago. `docker stop retolab-ia-local` termina
la instancia de prueba.

## Evidencia obtenida

| Escenario | Comprobación |
|---|---|
| Abrir un ID real, ver muestras, ejecutar | API, navegador y Java real. #595 (contador), #116 (único), #149 (EOF), #217 (centinela). |
| Reabrir sin perder trabajo | PostgreSQL real tras detener y arrancar Spring; borrador, sesión, repaso y veredicto conservados. |
| Restaurar revisión | Contenido exacto y UUID nuevo; se conserva `restored_from`. |
| Editar mientras se ejecuta | Bucle real en estado `RUNNING`; cambio de borrador, resultado asociado al código anterior; conflicto de guardado comprobado. |
| Diagnósticos | `javac`, excepción en ejecución, diferencia de salida y fallo real con ejecutor ausente. |
| Tiempo, salida y aislamiento | Bucle detenido por tiempo y por cancelación explícita, salida limitada, sin interfaces de red externas ni secretos del ejecutor en el proceso. Sin unidades ni directorios temporales sobrantes al terminar estas pruebas. |
| Formato de salida | Casos para espacio extra, salto final ausente, CRLF y caracteres Unicode. Cada entrada se procesó independientemente. |
| Importación idempotente | Dos importaciones de la ficha #595 con mismo ID de prueba y borrador conservado; descubrimiento real de 8 volúmenes y 749 títulos. |
| Filtrado de todo el catálogo | Los 749 retos devueltos por la API se encontraron combinando ID, volumen, uno de sus conceptos y su nivel. Diez tienen nivel revisado y 739 provisional. |
| Aceptación oficial | Las pruebas superadas no crearon un registro oficial. La declaración de prueba siguió asociada a la revisión original. |
| Primera pista | Pista local de nivel 1 sin propuesta de código; IA avanzada sin consentimiento desactivada. |
| Recomendación y progreso | Tres motivos visibles; evidencia derivada de una ejecución real sobre un reto revisado. |
| Copias de seguridad | Exportación, rechazo de restauración sobre trabajo existente, borrado explícito y restauración relacional JSON. `pg_dump` y `pg_restore` en otra base conservaron 16 revisiones, un veredicto declarado y una sesión de prueba. |

Las pruebas unitarias usan ZIP sintéticos para entradas incompletas y
comparación. La prueba de caída de autosave del navegador intercepta
solo el PUT del borrador; la recuperación y el guardado posterior usan
PostgreSQL real. Los demás resultados integrales se obtuvieron sin dobles del
ejecutor ni del catálogo.

Resultado tras la corrección del catálogo: **7 pruebas JUnit y 7 pruebas
Playwright superadas**. En el navegador se comprobó la búsqueda por ID con
`#` y por título, la combinación y limpieza de filtros, la recuperación al
regresar del editor y dos retos fuera de la selección inicial (#212 y #776).
A 390 px se comprobó la paginación y la búsqueda combinada sin desbordamiento.

Para la incorporación de C y C++, la comprobación del ejecutor compiló y
ejecutó programas en Java, C17 y C++11. Las 8 pruebas de Playwright pasaron
sobre PostgreSQL real. El recorrido nuevo resolvió la muestra pública de #595
en C y C++, comprobó un diagnóstico de G++, la descarga de `solution.cpp`
y la recuperación de los tres borradores al cambiar de lenguaje y recargar.
Las diez plantillas nativas se compilaron y ejecutaron dentro de la caja.
En una base desechable se comprobó la restauración de copias v1 y v2, y que
restaurar una revisión de C conserva los borradores de Java y C++.

Con PostgreSQL se comprobó que «Para repasar» encuentra tanto fechas futuras
como retos pendientes sin fecha. Al importar #776, su huella coincidió y
se conservó la estimación. Con una huella distinta simulada en la base
desechable, el reto volvió a «Sin clasificar» y dejó de aparecer en los filtros
de su estimación anterior.
