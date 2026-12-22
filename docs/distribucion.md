# Distribución local de Algora

## Notas de 1.1.0 · candidato de la PR #107

**Estado: certificación abierta.** Para el uso ordinario conserva la instalación
estable. El candidato añade los nueve servicios del editor enumerados en el
CHANGELOG. La compatibilidad con el juez es aproximada: el invitado compila
Java con JDK 17 y `--release 7`, y C/C++ con GCC de Debian.

| Anfitrión | Paquete ZIP | Evidencia | Pendiente |
|---|---|---|---|
| Ubuntu 25.10 x86-64 | linux-x86_64 | Aplicación y motores nativos, web del ZIP | VM local: equipo sin KVM |
| Ubuntu 24.04 x86-64 | linux-x86_64 | **VM Debian 13 real en KVM**: instalación, editor, navegación, depurador, aislamiento/perfiles/cancelación en el invitado, parada, actualización y desinstalación ([ejecución](https://github.com/ifonlob/Algora/actions/runs/50832514230/job/156883568598)) | — |
| Ubuntu 24.04 ARM64 | linux-aarch64 | Lanzador y web sintética en CI | El runner alojado no expuso `/dev/kvm`; falta un invitado ARM64 operativo |
| Windows 11 x64 y ARM64 | windows-x64, windows-arm64 | Web sintética en Windows Server 2025 x64. `windows-11-arm` arrancó Windows 11 Enterprise ARM64, build 26200, pero no confirmó WSL 2 | Ambos equipos con WSL 2 |
| macOS Intel | macos-x86_64 | Lima arrancó Debian 13 e instaló el candidato. La sonda Java fue intermitente: pasó en una asignación y en otras agotó el plazo de compilación de 8 s bajo cuota de 1 CPU en el runner compartido (también un HTTP 503 del worker semántico). El arranque reintenta una vez la sonda ante `TIME_LIMIT`, sin cambiar plazos ni cuotas | Suite real completa en un Mac con capacidad suficiente |
| macOS Apple Silicon | macos-arm64 | Lanzador y web sintética (Chromium); el runner alojado no expuso el hipervisor | VM Lima en un Mac con virtualización |
| Debian, Fedora, Arch y Pop!_OS | linux-x86_64, linux-aarch64 | Empaquetado | Instalación y ejecución en cada anfitrión y arquitectura disponible |

Referencias: [CI inicial](https://github.com/ifonlob/Algora/actions/runs/50672615188)
y [distribución inicial](https://github.com/ifonlob/Algora/actions/runs/50672615204).
`doctor` y Chromium con respuestas simuladas no demuestran que los compiladores
funcionen. Debian como invitado acredita el invitado en KVM x86-64, no Debian
como anfitrión ni la arquitectura ARM64. En la VM verificada, el perfil C++
requería montar las cabeceras UAPI del kernel (`/usr/lib/linux`): en Debian,
`/usr/include/x86_64-linux-gnu/asm/types.h` enlaza a esa ruta.

### Timeout Java en macOS Intel: análisis (bloqueado por infraestructura)

Hechos demostrados en los registros: el invitado arranca con VZ (macOS 15.8.3,
`kern.hv_support=1`); C y C++ superan sus sondas en las mismas ejecuciones; la
sonda Java agota el plazo de compilación de 8 s (`runner/server.py`, cuota
`CPUQuota=100%`) en dos intentos consecutivos en 5 de 6 asignaciones del
runner compartido `macos-15-intel`, y pasó en una. El fallo es intermitente
entre asignaciones, no determinista del código.

No hay evidencia recogida de OOM (sin muertes por memoria en los registros),
ni de throttling (nadie midió `cpu.stat`). La explicación compatible es un
arranque en frío de javac bajo cuota de 1 CPU en un runner compartido lento;
que el segundo intento también agote el plazo apunta más a CPU que a caché
fría, pero sin medición de CPU no se puede afirmar. Por eso no se amplían
plazos ni cuotas: el arranque reintenta la sonda una vez ante `TIME_LIMIT` y
ahora registra `wallMs`. Queda **bloqueado** hasta disponer de un Mac Intel
dedicado (los runners propios registrados son 0); repetir asignaciones hasta
obtener una favorable no acredita la plataforma.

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
python scripts/ci/candidate.py vm --disposable --folder entrega/candidatos --frozen
python scripts/ci/candidate.py vm --disposable --upgrade-from entrega-anterior/candidatos --folder entrega/candidatos --frozen
```

Los dos comandos son escenarios alternativos: usa una cuenta/equipo nuevo
para cada uno. Con `--upgrade-from` se exige un ZIP anterior con contenido
distinto. El arnés instala desde cero, usa los servicios reales, verifica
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
informes comprobados con `verified-27eedf4.sha256`; excluyen solo la duración
de respuestas y la ruta/línea de la nota «declared here» de libstdc++ en los
diagnósticos, que depende de la versión mayor de GCC del anfitrión (4
observaciones de Quick Fixes): no existe GCC 15 en los repositorios de
Debian 13 y esa nota no forma parte del contrato. La normalización solo
sustituye los segmentos de versión mayor y la posición línea:columna de las
rutas `/usr/lib/gcc/...`; conserva triplet, `../` y el nombre de la cabecera.
Auditada adversarialmente: cambiar la versión GCC, la línea o la columna
iguala la huella, pero cambiar la cabecera declarada, cualquier otro texto
del mensaje, la inserción, el rango, la severidad, el título o el código la
hacen distinta. Es equivalencia normalizada, no igualdad literal. No se
regeneran a partir
del candidato. Si alguna suite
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
