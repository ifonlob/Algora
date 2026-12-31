# Algora 1.2.0 · instalación y actualización

> **Estado actual: `NO-GO` para activación externa, fusión y publicación de `v1.2.0`.**
> - **Versión del producto:** `1.2.0` (esquema Flyway **V23**).
> - **Versión de la extensión MV3:** `0.1.0` (empaquetada aparte en perfiles `native` `:8741` y `portable` `:18741`).
> - `G0` ratificada (26-12-2026, sin ampliar). **`G1` PENDIENTE.** Sin proveedor real de titularidad (`hasOwnershipSource() == false`). Flags `lookup=false` y `assist=false` por defecto (la única excepción aislada es el test de contrato con juez simulado en loopback `extension/tests/real-bridge-contract.spec.mjs`).
> - **Trazabilidad:** estabilizado sobre candidato `#153` (`23dc7fd`), auditoría independiente `#154` (`4d2fdd7`) y preparación de certificación `#155` (`35a2e1a`), con correcciones de distribución en PR `#161`.

## Compatibilidad oficial (solo plataformas efectivamente probadas)

| Anfitrión x86-64 | Descarga | Requisitos |
|---|---|---|
| Ubuntu 24.04 LTS | `algora-1.2.0-linux-x86_64.zip` | KVM, QEMU, UEFI; ejecuta Debian 13 en Lima 2.3.1 |
| Linux x86-64 (verificado en Ubuntu 25.10 nativo; pruebas informales de desarrollo también en Pop!_OS) | `algora-1.2.0.tar.gz` | Instalación nativa, systemd de usuario, Bubblewrap, JDK, GCC, clangd, GDB y PostgreSQL 17 en Docker Compose |

**No se certifican** Windows, macOS, ARM64, Fedora, Arch, Debian como anfitrión
ni Pop!_OS como anfitrión de entrega formal. En navegadores, las suites
automatizadas MV3 cubren **Playwright Chromium** y **Brave Browser**; **Google
Chrome 151+** desactiva `--load-extension` por CLI y solo queda preparado para
carga descomprimida manual durante `G2` autorizado. El perfil del juez es
aproximado: OpenJDK 17 con `--release 7` y GCC para C17/C++11. Los resultados
del juez externo se declaran manualmente.

La última release oficialmente publicada en `main` es
[`v1.1.1`](https://github.com/ifonlob/Algora/releases/tag/v1.1.1).
Para `1.2.0` (aún pendiente de firma y publicación oficial en GitHub Releases),
descarga los artefactos y `SHA256SUMS` del workflow **Preparar distribución**
(`release.yml`): el tarball nativo (que incluye
`docs/guia-extension-juez-bridge.md`), el ZIP portátil **`linux-x86_64`** (el
script `scripts/portable/package.py` puede generar además los seis ZIP
multiplataforma en local) y los dos ZIP deterministas de la extensión MV3
(`algora-judge-bridge-native-0.1.0.zip` y
`algora-judge-bridge-portable-0.1.0.zip`). Verifica la línea del archivo
elegido en una carpeta nueva. El manifiesto permite detectar corrupción, no
sustituye una firma.

### ZIP · Ubuntu 24.04 LTS

Requiere un usuario normal con lectura y escritura en `/dev/kvm`, cuatro CPU
virtuales, 6 GiB de RAM para la VM, 32 GiB de disco, conexión inicial y
`qemu-system-x86`, `qemu-utils`, `ovmf`, `openssh-client`, `curl`, `tar`,
`unzip` y Bash. El puerto local 18741 debe estar libre.

```bash
grep '  algora-1.2.0-linux-x86_64.zip$' SHA256SUMS | sha256sum -c -
unzip algora-1.2.0-linux-x86_64.zip -d algora-1.2.0-vm
cd algora-1.2.0-vm
bash Algora.command doctor
bash Algora.command install
```

Abre `http://127.0.0.1:18741`. Ejecuta `bash Algora.command stop` y
`bash Algora.command start` para detener y volver a abrir. `uninstall`
retira la aplicación y conserva la VM con datos, copias y configuración.
No borres `~/.algora` si necesitas recuperarlos. `update` se ejecuta desde
el ZIP nuevo cuando ya hay una instalación portable. No ejecutes el lanzador
como root ni abras los puertos en el cortafuegos.

### Actualizar desde 1.0.0, 1.1.0 o 1.1.1 (→ V23) y volver atrás

1. Exporta el cuaderno desde Ajustes y guarda una copia privada fuera del
   directorio de instalación. Guarda aparte `.env`, credenciales y la versión
   anterior. Detén la aplicación antes de cambiar de versión.
2. Para pasar al ZIP, instala en la VM y restaura la exportación en un cuaderno
   vacío. Para el tarball, usa una carpeta nueva y un proyecto Compose distinto
   con puertos libres. Importar renueva la generación; actualizar directamente
   una base existente conserva su generación. Prueba antes la copia.
3. Verifica borradores, sesiones, revisiones, preferencias y observaciones.
   Si falla, detén la versión nueva, vuelve a la anterior con su base original
   o restaura una copia anterior en un volumen vacío. No arranques el binario
   antiguo sobre una base migrada (`1.0.0`/`1.1.0` usan V18; `1.1.1` usa V19 y
   conserva `close_fingerprint_v1`). La recuperación de activación del ZIP no
   sustituye un backup de los datos. No se exportan claves externas.
   Consulta los [procedimientos completos de actualización v1.2.0](procedimientos-actualizacion-v1.2.0.md).

#### Actualización del ZIP desde 1.1.0 o 1.1.1

Ejecuta `bash Algora.command update` desde la carpeta del **nuevo** ZIP.
Cierra las pestañas y no uses el cuaderno hasta que termine. Mantén espacio
libre en el invitado para otra base completa, el volcado y el registro de
PostgreSQL. Si desinstalaste la aplicación y conservaste la base, reinstala
primero la versión de origen. La versión 1.0.0 se distribuyó solo como tarball:
para pasar al ZIP usa la exportación e importación del apartado anterior.

El instalador detiene el servicio y guarda `backup-<id>.dump` y su SHA-256
en `/opt/algora` dentro del invitado Debian. Antes de migrar, restaura el
volcado en otra base y compara versión de esquema, generación y contenido de
las tablas. Intercambia los nombres en una sola transacción. Flyway actúa
sobre la copia. La base anterior queda aislada como `algora_saved_<id>`.
Se conservan los volcados y el historial de cambios; contienen datos privados.

Si falla la activación, el instalador intenta devolver el nombre `algora`
a la base original y aparta la migrada como `algora_failed_<id>`. Solo tras
comprobar la identidad de la base, versión, servicio, perfiles y generación
anuncia la recuperación. El comando de actualización devuelve error aunque
se haya recuperado la instalación anterior.

Si ves «Recuperación pendiente», **no arranques ni desinstales** el programa.
Conserva `/opt/algora/pending`, los directorios de las versiones y los volcados.
Comprueba el espacio, PostgreSQL y `journalctl -u algora` dentro del invitado.
Repite `bash Algora.command update` con el mismo ZIP: con un diario pendiente
esa ejecución solo recupera la versión anterior. Comprueba los datos antes
de volver a ejecutar `update` para actualizar. Si persiste el error, deja
el servicio detenido y solicita ayuda sin compartir copias ni credenciales.

Con V19, conserva la exportación original. Reexportarla con 1.0.0 o 1.1.0
elimina `close_fingerprint_v1`. Al restaurar esa reexportación se conservan
los resultados, pero el reintento de una operación sin huella da `409` porque
no se puede comprobar que los datos de cierre coincidan.

### Evidencias y límites

[Ubuntu 24.04 con KVM](https://github.com/ifonlob/Algora/actions/runs/51092198501/job/157764887333)
con rc.72: editor, depurador 22/22, aislamiento, cuotas, cancelación, AC y
persistencia, cambio de paquete, fallo de activación inducido y rollback.
Migración del JAR de 1.0.0 al del candidato, restauración JSON y recuperación
con `pg_restore` en PostgreSQL 17 temporal. En las 2.078 observaciones sin
tiempos, 2.074 fueron literales y cuatro equivalentes solo por la posición de
la declaración de `std::cout` en GCC 14 frente a GCC 15 (índices 56, 57, 78 y
79 de Quick Fixes). En Ubuntu 25.10 nativo: 2.078 literales. Un intento anterior
con rc.71 registró HTTP 503 en `no-namespace-member`; se conserva el
[informe fallido](https://github.com/ifonlob/Algora/actions/runs/51077464180/artifacts/17557385238).
No se reprodujo en las comprobaciones dirigidas ni en la certificación de rc.72.
El formulario de envío externo se simula; los servicios locales y el aprendizaje
se comprueban con motores reales.

El runner requiere un usuario sin privilegios, systemd y cgroups v2. Las cajas
Bubblewrap se ejecutan sin red. El análisis dispone de 512 MiB y 32 tareas;
la depuración de 384 MiB y 48 tareas. Ambos usan una CPU y no tienen swap.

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

## Tarball nativo · Linux x86-64 (Ubuntu 25.10)

Necesitas Java 21+, Python 3.10+, Docker con Compose y acceso a la imagen
PostgreSQL 17 fijada en `compose.yaml`. Para ejecutar soluciones necesitas
además una sesión de usuario systemd con cgroups v2, Bubblewrap, `/usr/bin/dash`,
OpenJDK 17 y las herramientas GCC/G++ de Debian/Ubuntu (`build-essential`).
El paquete incluye la web compilada: no requiere Node ni Maven para arrancar.
El análisis semántico de C/C++ requiere instalar clangd 20.1.8 aparte y fijar `RETOLAB_CLANGD_HOME`; consulta
`docs/editor-semantico.md` en el paquete. Java usa el OpenJDK 17 local.
La [depuración](depurador.md) requiere GDB con Python en C/C++ y el JDK
17 completo en Java. El paquete contiene los adaptadores, no los motores.

```bash
# En el directorio con el tar.gz y SHA256SUMS obtenidos de una fuente de confianza:
grep '  algora-1.2.0.tar.gz$' SHA256SUMS | sha256sum -c -
mkdir instalacion && tar -xzf algora-1.2.0.tar.gz -C instalacion
cd instalacion/algora-1.2.0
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
