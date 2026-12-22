# Distribución local de Algora

## Notas de 1.1.0 · candidato de la PR #107

**Estado: certificación abierta.** Para el uso ordinario conserva la instalación
estable. El candidato añade los nueve servicios del editor enumerados en el
CHANGELOG. La compatibilidad con el juez es aproximada: el invitado compila
Java con JDK 17 y `--release 7`, y C/C++ con GCC de Debian.

| Anfitrión | Paquete ZIP | Evidencia | Pendiente |
|---|---|---|---|
| Ubuntu 25.10 x86-64 | linux-x86_64 | Aplicación y motores nativos, web del ZIP | VM local: equipo sin KVM |
| Ubuntu 24.04 x86-64 | linux-x86_64 | **VM Debian 13 real en KVM**: instalación, editor, navegación, depurador, aislamiento/perfiles/cancelación, parada, actualización y desinstalación | Un 503 intermitente; falta AC y aprendizaje integral en el paquete |
| Ubuntu 24.04 ARM64 | linux-aarch64 | Lanzador y web sintética en CI | El runner alojado no expuso `/dev/kvm`; falta un invitado ARM64 operativo |
| Windows 11 x64 y ARM64 | windows-x64, windows-arm64 | Web sintética en Windows Server 2025 x64. `windows-11-arm` arrancó Windows 11 Enterprise ARM64, build 26200, pero no confirmó WSL 2 | Ambos equipos con WSL 2 |
| macOS Intel | macos-x86_64 | Debian arrancó con Lima/VZ; timeout de sonda y HTTP 503 en autocompletado Java | Diagnóstico y suite real en Mac dedicado |
| macOS Apple Silicon | macos-arm64 | Lanzador y web sintética (Chromium); el runner alojado no expuso el hipervisor | VM Lima en un Mac con virtualización |
| Debian, Fedora, Arch y Pop!_OS | linux-x86_64, linux-aarch64 | Empaquetado | Instalación y ejecución en cada anfitrión y arquitectura disponible |

Referencias: [CI inicial](https://github.com/ifonlob/Algora/actions/runs/50672615188)
y [distribución inicial](https://github.com/ifonlob/Algora/actions/runs/50672615204).
`doctor` y Chromium con respuestas simuladas no demuestran que los compiladores
funcionen. Debian como invitado acredita el invitado en KVM x86-64, no Debian
como anfitrión ni la arquitectura ARM64. En la VM verificada, el perfil C++
requería montar las cabeceras UAPI del kernel (`/usr/lib/linux`): en Debian,
`/usr/include/x86_64-linux-gnu/asm/types.h` enlaza a esa ruta.

### Evidencia funcional: `8477abc` (rc.71)

Incluye `2b81ecf` por `45349fb`. Frente a `224e08a` cambian el registro de
`wallMs`, la comparación y la documentación. [CI verde](https://github.com/ifonlob/Algora/actions/runs/51077463693);
distribución bloqueada. Recuento de observaciones sin `ms`, `pms`, `rms`,
no identidad binaria de archivos. Se comprobaron 35 hashes y 78 evidencias históricas.

| Informes | Literales / 2.078 | Equivalentes / 2.078 | Resultado |
|---|---:|---:|---|
| Ubuntu 25.10 nativo rc.68 | 2.078 | 2.078 | PostgreSQL desechable; migración y restauración desde 1.0.0, depurador 22/22 y R-101–103 |
| [KVM 224e08a](https://github.com/ifonlob/Algora/actions/runs/51068237465/artifacts/17553120169) | 2.074 | 2.078 | Cuatro notas de `std::cout` |
| [KVM 8477abc, intento 1](https://github.com/ifonlob/Algora/actions/runs/51077464180/artifacts/17557385238) | 2.073 | 2.077 | Además, índice 109 `no-namespace-member` caliente: HTTP 503, `exact=false`. Causa sin determinar. |
| [KVM 8477abc, intento 2](https://github.com/ifonlob/Algora/actions/runs/51077464180/artifacts/17558059018) | 2.074 | 2.078 | Misma versión; 109 devuelve HTTP 200 y `[]`. |

El tarball identifica el merge de prueba `999a73eef10b746a8d307ad63c0a48839ada68d3`,
con árbol `200aa155cff2b412054b36347d44f7f2a26f2935` idéntico a `8477abc`.
Los SHA-256 de los ZIP de informes, en orden de intento, son
`243e9fb4c13340ba248bb4e4e42dc53be369df6a6f65f6bb3b81f3501820b922` y
`fae9ff682617e89a56bc821888b6a8657fe8b92b37f51afc206d455623597315`.

**503: indisponibilidad puntual del servicio, causa interna indeterminada.**
En ambos intentos la consulta fría respondió 200; en caliente pasó de 503
(21,20 ms) a 200 (19,51 ms). `eval_quickfix.py` descarta el cuerpo de error
y `EditorApi` agrupa errores de transporte y respuestas no válidas en 503.
No hay traza del runner que permita atribuirlo a la VM o a clangd. No cambió
la ruta de análisis entre `224e08a` y `8477abc`.
Reproducción dirigida en Ubuntu 25.10 con el tarball rc.71, clangd 20.1.8
y PostgreSQL desechable: cinco pasadas de `ambiguity`, `no-namespace-member`
y `valid-shadow` en orden. Por caso: diagnóstico Java de cambio de motor
de `eval_quickfix.py`, luego dos pares `codeaction`/`diagnostics` C++,
offset 0. Las 75 peticiones respondieron 200; las diez acciones del caso
objetivo devolvieron `[]` como exige el holdout. No hay regresión reproducible
ni evidencia para cambiar el servicio o suavizar la evaluación.

El [job KVM](https://github.com/ifonlob/Algora/actions/runs/51077464180/job/157714227537)
aprobó depuración 22/22, R-101–103, recuperación tras fallo de activación,
actualización y reinstalación. El evaluador rechazó la suite completa (1.954
contadas por CI); el recuento anterior incluye sus 124 filas. Los 49 tests
de `LearningObservationCaptureTest` pasaron con Testcontainers tras el merge;
no sustituyen AC y aprendizaje de extremo a extremo en cada paquete.

SHA-256 del [artefacto rc.71](https://github.com/ifonlob/Algora/actions/runs/51077464180/artifacts/17555600742):
`b510f433cc4de0eac5cc572272cbb1846c02595b8cbf7551f67298d447a61553`.
Ambos `SHA256SUMS` comprobados:

```text
74f7b95d473cd8e726526ee15532fcde2157ace0e0330ca29214b17acee4d287  algora-1.1.0-rc.71.tar.gz
06acdc680c449f045e3f8b79d15bea49e26eaa4340588f6d0139c363645bef66  algora-1.1.0-rc.71-macos-x86_64.zip
6a8e6a05d5bb32525c0545e5aeaa0f0d1fa9e01cb139c3e87b46de307886af4a  algora-1.1.0-rc.71-windows-x64.zip
7d5e3d6524bbea23967f218eb7f08205e8ff5a5b8e3425e399928cd98a849b60  algora-1.1.0-rc.71-linux-aarch64.zip
a4797d6118d1149d09db679f196331d9891b1d78cd602e4c3a3e10d301924e0f  algora-1.1.0-rc.71-macos-arm64.zip
ea2cc7233dc22e655a3592a37a6d72fb873e76d3ccccd9e37ed908b2502fcaec  algora-1.1.0-rc.71-linux-x86_64.zip
f387bfa9517598f498e1f6534c70f1ffaf6fa1aeb4ac1afa4584872dcc3684ef  algora-1.1.0-rc.71-windows-arm64.zip
```

### Timeout Java en macOS Intel: causa sin determinar

[macOS 15.8.3, Lima/VZ](https://github.com/ifonlob/Algora/actions/runs/51077464180/job/157714227353):
14:17:57 `REINTENTO_SONDA causa=TIME_LIMIT wallMs=8342`; 14:18:15 ejecutor
disponible; 14:20:01 `editor=JAVA ... causa=TimeoutError`, HTTP 503 en
`verify_editor.py:37` (autocompletado). Son dos operaciones distintas.
`capture` mide hasta después de la limpieza y reinicia el reloj al recibir
`RUNNING`. Es compatible con el plazo de compilación (8 s frente a 2,5 s de
ejecución), pero el log no incluye `phase` ni aísla el tiempo de javac.

`CPUQuota=100%` es un techo, no CPU efectiva. No se midieron throttling,
presión de memoria, OOM, I/O ni coste de VZ. JVM fría, contención e incluso
un defecto del worker siguen siendo hipótesis. Bloqueado sin Mac dedicado.
Para discriminar, registrar en una pareja prefijada frío/caliente fase,
tiempos monotónicos de lanzamiento, javac, JVM, petición y limpieza; antes
de destruir cada cgroup guardar deltas de `cpu.stat` (`usage_usec`/tiempo
real, `nr_throttled`, `throttled_usec`), `memory.peak`, `memory.events`,
`io.stat` y presión del invitado y anfitrión. Separar worker y sonda.
Conservar ambos resultados con las mismas cuotas y plazos. No hay arreglo
de rendimiento demostrado ni base para atribuir el fallo al hipervisor.

### Reproducir la certificación en equipos dedicados

Usa una cuenta nueva en un equipo o VM desechable y el commit exacto indicado
por la PR. No debe existir `~/.algora` ni la distribución `Algora-Debian-1`;
el puerto de loopback 18741 debe estar libre. Descarga `algora-distribucion`
del workflow del commit y verifica ambos manifiestos. Se necesita Python
3.12+, `tar` y los requisitos de `LEEME.txt`. El arnés comprueba el SHA-256
antes de extraer el ZIP en una ruta con espacios y Unicode.

| Sistema que se quiere acreditar | Requisito que debe verificarse en el equipo |
|---|---|
| Windows 11 x64 y ARM64 | Anotar edición, build, arquitectura y `wsl --version`; comprobar WSL 2 funcionando. En VM requiere virtualización anidada del proveedor, no solo el binario `wsl.exe`. Confirmar `wsl --list --verbose` durante la prueba y que la aplicación responde tras salir del lanzador. |
| macOS Intel y Apple Silicon | Anotar `sw_vers`, `uname -m`, `sysctl kern.hv_support` y ejecutar el ZIP de la CPU real. Para Apple Silicon usar un Mac físico o un Mac dedicado con acceso real a Virtualization.framework. |
| Debian, Fedora, Arch, Ubuntu y Pop!_OS | Anotar `/etc/os-release`, `uname -m` y `uname -r`. Instalar QEMU de la arquitectura nativa y su firmware UEFI, comprobar lectura/escritura de `/dev/kvm` como el usuario que ejecutará el lanzador. Un contenedor de esa distribución no sustituye al anfitrión. |
| Invitado Linux ARM64 | Ejecutar en ARM64 con hipervisor funcional. El arnés registra las versiones de Debian y de las herramientas dentro del invitado y exige que `uname -m` sea `aarch64`. |

```text
gh run download 51077464180 -n algora-distribucion -D entrega
python scripts/ci/candidate.py vm --disposable --folder entrega/candidatos --frozen
gh run download 51077464180 -n algora-origen-actualizacion -D entrega-anterior/candidatos
python scripts/ci/candidate.py vm --disposable --upgrade-from entrega-anterior/candidatos --folder entrega/candidatos --frozen
```

Los dos comandos son escenarios alternativos: usa una cuenta/equipo nuevo
para cada uno. Con `--upgrade-from` se exige un ZIP anterior con contenido
distinto. El artefacto de origen solo incluye Linux x86-64. Para las demás
plataformas extrae un paquete anterior completo en `entrega-anterior` con
el ZIP nativo y su manifiesto en `candidatos/` (por ejemplo, descarga
`algora-distribucion` de la ejecución `51068237465` y verifica su SHA-256
`2f3122c2890c2e0375269edcfcc28f10b9250d2627f67e213739fd64e7f3bf87`).
El arnés instala desde cero, usa los servicios reales, verifica
compilación y ejecución Java/C/C++, depuración JDI/GDB, aislamiento, cuotas y
cancelación. Comprueba tres borradores con Unicode y CRLF, cierre del puerto
al parar, reanudación, actualización y conservación del cuaderno al
reinstalar tras desinstalar. Guarda la salida, el SHA-256 del ZIP y el commit.
En la actualización entre versiones, el arnés verifica el hash del paquete
activo antes y después. Provoca un fallo de activación en el invitado
desechable con el segundo paquete y exige que el instalador recupere el
primero y los datos testigo; luego instala el segundo paquete intacto.
Este fallo ocurre antes de migrar la base, por lo que no acredita la
recuperación después de una migración incompatible. Reinstalar el mismo ZIP
tampoco acredita cambios de versión.

`--frozen` reejecuta las diez suites contra el backend del invitado y exige
las huellas de las 2.078 observaciones de #105 en
`scripts/ci/editor-105-fingerprints.json`. Las huellas se derivaron de los
informes comprobados con `verified-27eedf4.sha256`. No regenerar desde el candidato.
En `8477abc` la regex sobre JSON igualaba incluso inserciones `/usr/lib/gcc/14/x`
y `/usr/lib/gcc/15/x`. La corrección restaura la huella estricta de #105
y solo convierte el mensaje completo de clangd GCC 14 `iostream:63:18` al de
GCC 15 `iostream:65:18` en `actions[0].diagnostic.message` de los índices
56/57 y 78/79 (`cout-namespace`, `crlf-cout`), con una única acción C++.
No se sustituyen columnas, otras rutas ni ediciones. Contrastar los JSON con
`python scripts/ci/audit_editor.py RUTA_CERT_105 evidencia-candidato/frozen`.
Este control independiente incluye las suites fallidas. Si alguna suite
difiere, conserva el informe y la versión de clangd/JDK/GCC: ni el éxito de
las sondas cortas ni un puerto disponible bastan para declarar paridad.
Los informes se guardan en `evidencia-candidato` (o en `--reports`), y en CI
se adjuntan por anfitrión.
Durante esa prueba, el invitado desechable crea un enlace temporal desde la
ruta fija del evaluador histórico al JDK 17 nativo del invitado. El evaluador
conserva su hash; el enlace se retira al terminar.

En un equipo designado para certificar, complementa el arnés con:

- Una sesión real por lenguaje desde el navegador: autocompletado, firmas,
  Hover, diagnósticos, Quick Fixes, navegación, renombrado, reglas del juez y
  depurador con breakpoint, inspección, paso y continuación. Compila y ejecuta
  un ejercicio con entradas y salidas Unicode y código con CRLF.
- Registra una sesión con observación adaptativa y resultado oficial, conserva
  la exportación y verifica la persistencia tras reiniciar y tras actualizar.
  Conserva los registros y clasifica cualquier divergencia como pendiente.

GitHub solo ofrece [estas imágenes estándar](https://docs.github.com/en/actions/reference/runners/github-hosted-runners):
Windows x64 es Windows Server; existe `windows-11-arm` pero la capacidad
WSL 2 se comprueba por separado. GitHub documenta que macOS arm64 alojado no
admite virtualización anidada. En Linux ARM64, el job debe tener `/dev/kvm`;
si el paso de instalación se omite, el job verde acredita solo esa detección.
No hay runners propios registrados en el repositorio. La alternativa es
ejecutar el arnés manualmente o registrar runners efímeros dedicados por
sistema/arquitectura (Windows 11 y Mac físicos o máquinas dedicadas,
y Linux con KVM). En un repositorio público, ejecuta únicamente revisiones
ya revisadas en dichos equipos; no les asignes automáticamente PR ajenas.
Docker no reproduce el hipervisor ni el SO anfitrión; QEMU sin aceleración
serviría para diagnosticar un invitado, sin acreditar el lanzador soportado
ni las cuotas y tiempos de la configuración KVM.

Primeras sondas alojadas: [Ubuntu ARM64 sin KVM](https://github.com/ifonlob/Algora/actions/runs/50838068182/job/156902928172),
[macOS Apple Silicon sin hipervisor](https://github.com/ifonlob/Algora/actions/runs/50838068182/job/156902928239)
y [Windows 11 ARM64 sin confirmación de WSL](https://github.com/ifonlob/Algora/actions/runs/50838068182/job/156902928268).
En [macOS Intel](https://github.com/ifonlob/Algora/actions/runs/50838068182/job/156902928037)
no se ampliaron los plazos del runner para dar por válida la respuesta Java.

### Instalación experimental y recuperación

1. En la ejecución de **Preparar distribución** del commit deseado descarga
   `algora-distribucion`. Dentro de `candidatos`, compara el SHA-256 del ZIP
   con su línea en `SHA256SUMS` (`Get-FileHash` en PowerShell, `shasum -a 256`
   en macOS, `sha256sum` en Linux). Usa un origen de confianza: el manifiesto
   adjunto detecta corrupción, no sustituye una firma.
2. Extrae en una carpeta privada. Reserva cuatro CPU virtuales, 6 GiB de RAM,
   32 GiB de disco y conexión para el primer arranque. Lee `LEEME.txt`.
   Linux requiere KVM accesible, QEMU, UEFI, Bash, OpenSSH, curl y tar;
   macOS, virtualización de Apple; Windows 11, WSL 2 actualizado con systemd.
3. En esa carpeta ejecuta `bash Algora.command doctor` o `.\Algora.cmd doctor`.
   Sustituye `doctor` por `install`. Abre `http://127.0.0.1:18741`.
   Usa `stop` antes de apagar y `start` para volver. `update` se ejecuta
   desde el paquete nuevo; `uninstall` conserva la VM con datos y configuración.
   No elimines la VM ni anules el registro de la distribución si contiene tu cuaderno.
4. Antes de cambiar de versión, exporta el cuaderno desde Ajustes, conserva una
   copia privada fuera de la VM y guarda aparte el `.env`. Desde 1.0.0 importa
   en un cuaderno vacío, comprueba sesiones, borradores, preferencias y repaso.
   No sobrescribas una base con actividad. Si falla, detén el candidato y abre
   la versión anterior con su base original. No se transfieren claves del tutor.

### Decisión técnica y límites de confianza

La dependencia no era solo `apt`: Python usa `fcntl`, sockets y señales POSIX;
los scripts usan Bash y dash. El runner necesita un UID no privilegiado,
`XDG_RUNTIME_DIR`, bus de usuario, unidades transitorias de systemd y cgroups v2.
Bubblewrap crea espacios de nombres sin red y monta en lectura el cargador ELF,
las bibliotecas multiarch, GCC, JDK, clangd y GDB con Python. Las rutas amd64
fijas impedían incluso seleccionar correctamente el JDK en ARM64.

Portar únicamente el lanzador nativo a Windows o macOS dejaría sin implementar
esos controles. Docker para PostgreSQL sigue siendo útil en desarrollo; un
contenedor ordinario no garantiza delegación de cgroups ni systemd de usuario.
No se exige Docker privilegiado ni acceso a su socket. Se eligió Linux dedicado
con Lima en macOS/Linux y una distribución WSL 2 propia en Windows. WSL comparte
kernel con otras distribuciones y su reenvío de localhost requiere comprobación
específica. El instalador administra el invitado; el runner se ejecuta sin root.
El límite de análisis es 512 MiB y 32 tareas; el de depuración, 384 MiB y 48
tareas; ambos con una CPU y sin swap. Una ABI desconocida debe fallar.

Los ZIP se construyen determinísticamente a partir del mismo tarball con
`python3 scripts/portable/package.py ARCHIVO.tar.gz DESTINO_NUEVO`.
Dos compilaciones de `cf78036` dieron los mismos siete SHA-256. Esto no fija
el estado futuro de APT ni de la distribución descargada por WSL. El primer
invitado usó clangd 19. El candidato x86-64 comprueba el SHA-256 del ZIP
oficial clangd 20.1.8 usado en #105; ARM64 conserva clangd 19 de Debian
hasta acreditar su variante. Las métricas locales no se extrapolan a la VM.

### Medidas locales del candidato inicial

Ubuntu 25.10 x86-64, servicios desechables, referencia #105: `compare_editor.py`
dio 2.078/2.078 observaciones idénticas. `eval_debug.py`: 22/22 directas y
22/22 HTTP; 26/26 procesos retirados tras SIGKILL. Aislamiento, perfiles y
cancelación superados. Playwright: 127 + 4 + 1 + 6 casos; se repitió el lote
de reanudación tras una colisión de directorios de trazas. Orca completó cinco
recorridos. Ráfaga: 600/600, p95 105 ms. Prueba sostenida: 1.954 peticiones,
cuatro trabajadores. Latencias de definición (100 muestras por celda, ms):

| Lenguaje | Frío p50/p95/p99 | Caliente p50/p95/p99 |
|---|---|---|
| Java | 1209,6 / 1285,8 / 1397,3 | 2,0 / 2,6 / 3,4 |
| C | 102,1 / 126,5 / 130,3 | 1,6 / 3,0 / 3,4 |
| C++ | 105,4 / 124,4 / 173,5 | 1,8 / 2,8 / 4,1 |

`python3 scripts/ci/upgrade.py PAQUETE_1.0.0.tar.gz CANDIDATO.tar.gz` comprueba
el hash oficial anterior y usa PostgreSQL 17 desechable. Se verificaron tanto
la apertura directa como la restauración, con tres borradores Unicode y CRLF,
cuatro revisiones, dos sesiones, un resultado oficial y una observación.
Se compararon todas las tablas, las preferencias, estados BKT sin la fecha
de cálculo y contadores Elo. Solo la restauración renueva la generación.

## Preparar desde el repositorio

En Linux con Git, Bash, GNU tar/coreutils, `unzip`, JDK 21 y Node 24 con npm,
desde una revisión de confianza:

```bash
./scripts/prepare-release.sh 1.2.0-rc.1 "$PWD/entrega-rc1"
cd entrega-rc1
sha256sum -c SHA256SUMS
tar -tzf algora-1.2.0-rc.1.tar.gz
```

El destino debe ser nuevo y su directorio padre debe existir. La compilación
usa los fuentes, auxiliares, guía y manifiestos de `HEAD`, el wrapper Maven y `npm ci`. Usa un
checkout limpio para preparar una entrega formal. El changelog del paquete
incluye la revisión y el `CHANGELOG.md` público de ese commit. No incorpora
automáticamente mensajes del historial de Git ni documentación local. La
versión del paquete puede diferir de las versiones internas del JAR y de npm.

Usa [SemVer 2.0](https://semver.org/lang/es/): parche para correcciones, menor
para ampliaciones compatibles y mayor para rupturas de contrato. Se admiten
preversiones y metadatos de compilación. `v` es un prefijo opcional de etiqueta.
En GitHub Actions, **Preparar distribución** acepta una versión manual o se
ejecuta al recibir una etiqueta `v…`. Los PR que cambian el empaquetado construyen
una preversión `0.0.0-ci.N` para verificar el proceso. Descarga el artefacto `algora-distribucion`
y descomprime el ZIP de Actions antes de verificarlo. El flujo conserva el
artefacto siete días; no crea etiquetas ni publicaciones. Las acciones se fijan
por SHA según la [guía de GitHub](https://docs.github.com/en/actions/reference/security/secure-use).

## Instalar y arrancar en Linux x86-64

Necesitas Java 21+, Python 3.10+, Docker con Compose y acceso a la imagen
PostgreSQL 17 fijada en `compose.yaml`. Para ejecutar soluciones necesitas
además una sesión de usuario systemd con cgroups v2, Bubblewrap, `/usr/bin/dash`,
OpenJDK 17 y las herramientas GCC/G++ de Debian/Ubuntu (`build-essential`).
El paquete incluye la web compilada: no requiere Node ni Maven para arrancar.
El análisis semántico de C/C++ requiere instalar clangd aparte; consulta
`docs/editor-semantico.md` en el paquete. Java usa el OpenJDK 17 local.
La [depuración](depurador.md) requiere GDB con Python en C/C++ y el JDK
17 completo en Java. El paquete contiene los adaptadores, no los motores.

```bash
# En el directorio con el tar.gz y SHA256SUMS obtenidos de una fuente de confianza:
sha256sum -c SHA256SUMS
mkdir instalacion && tar -xzf algora-1.2.0-rc.1.tar.gz -C instalacion
cd instalacion/algora-1.2.0-rc.1
sha256sum -c SHA256SUMS
install -m 600 .env.example .env
```

Edita tu `.env` local con un editor. Es configuración de shell de confianza.
Para una instalación nueva cambia `RETOLAB_DB_PASSWORD` antes del primer
arranque. Para una prueba independiente fija también `COMPOSE_PROJECT_NAME`
a un nombre nuevo y elige puertos libres en `RETOLAB_DB_PORT`,
`RETOLAB_API_PORT` y `RETOLAB_RUNNER_PORT`. De lo contrario Compose reutiliza
el proyecto `retolab` y su base si existen. Con `RETOLAB_LOAD_SAMPLES=false`
se posponen las descargas de muestras. El tutor remoto es opcional: puedes
añadir una clave temporal en **Ajustes → Tutor y privacidad**, o preparar
`RETOLAB_AI_URL`, `RETOLAB_AI_MODEL` y `RETOLAB_AI_KEY` en el `.env` local antes
de arrancar. Conserva las claves fuera del paquete.

```bash
./scripts/start-release.sh
```

Abre **http://127.0.0.1:8741** (o el `RETOLAB_API_PORT` elegido). Spring sirve
la web y `/api/v1` en el mismo puerto de loopback; `RETOLAB_WEB_PORT` solo se usa
en desarrollo. Comprueba el catálogo y **Ajustes → Compiladores locales**.
Si el runner no está disponible, consulta `.retolab/runner-rotativo.log`; el editor
puede seguir funcionando. Para incidencias del backend consulta
`.retolab/backend-rotativo.log`. Ambos registros rotan automáticamente.
Los archivos de versiones anteriores se conservan aparte.
`Ctrl+C` detiene el backend y el runner.
`docker compose stop db` pausa PostgreSQL y mantiene el volumen.

Antes de actualizar, exporta la copia privada del cuaderno desde Ajustes,
conserva la configuración local y verifica que puedes restaurar la copia en
un espacio desechable vacío. Extrae cada versión en un directorio nuevo. No
arranques un binario antiguo contra una base ya migrada: usa un proyecto y
volumen nuevos y una copia compatible. El archivo de distribución y sus
checksums comprueban integridad de los binarios; no respaldan tus datos ni
sustituyen una firma de procedencia.
