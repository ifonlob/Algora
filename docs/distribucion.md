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
| Ubuntu 24.04 ARM64 | linux-aarch64 | Lanzador y web sintética en CI | Paridad en KVM (invitado ARM64) |
| Windows 11 x64 y ARM64 | windows-x64, windows-arm64 | Web sintética en Windows Server 2025 x64 solamente | Ambos equipos con WSL 2 |
| macOS Intel y Apple Silicon | macos-x86_64, macos-arm64 | Lanzador y web sintética (Chromium) en ambos perfiles de CI | VM Lima en ambos equipos |
| Debian, Fedora y Arch | linux-x86_64, linux-aarch64 | Empaquetado | Instalación y ejecución en cada anfitrión |

Referencias: [CI inicial](https://github.com/ifonlob/Algora/actions/runs/50672615188)
y [distribución inicial](https://github.com/ifonlob/Algora/actions/runs/50672615204).
`doctor` y Chromium con respuestas simuladas no demuestran que los compiladores
funcionen. Debian como invitado acredita el invitado en KVM x86-64, no Debian
como anfitrión ni la arquitectura ARM64. En la VM verificada, el perfil C++
requería montar las cabeceras UAPI del kernel (`/usr/lib/linux`): en Debian,
`/usr/include/x86_64-linux-gnu/asm/types.h` enlaza a esa ruta.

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
el estado futuro de APT ni de la distribución descargada por WSL. El invitado
usa clangd 19; las métricas locales con clangd 20.1.8 no son extrapolables.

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
