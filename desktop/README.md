# Algora Desktop · laboratorio #205

[Aceptación, retirada de UAT y migración personal](UAT.md) (en el repositorio).

**NO-GO para uso estable.** Rama independiente `feat/algora-desktop`.
Se incorporaron la base RES `f1c2929` y la corrección de restauración de #215. Continúan pendientes
las comprobaciones de usuario y la cadena real de firma y publicación.
Ningún comando de este
directorio publica, fusiona, aprueba G1 ni habilita funciones del juez.

## Instalación personal

Pop!_OS x86-64, `/proc` y pidfd, Python 3.12+ con PyGObject GTK 4.14+, OpenSSL 3, Java 21,
OpenJDK 17 para las soluciones, GCC/G++, Bubblewrap, systemd de usuario y
Docker Compose v2 con acceso a PostgreSQL 17. El acceso al daemon Docker tiene
privilegios elevados; el instalador no cambia grupos ni solicita sudo.
Para las prestaciones adicionales de clangd y GDB consulta `docs/distribucion.md`.
Instala Brave, Chrome o Chromium nativo (por ese orden de detección).

En Historial, selecciona una revisión y activa **Restaurar esta revisión**.
El foco comienza en **Cancelar**. Escape conserva tu borrador. Tab y Entrar
confirman la restauración; espera a que se cierre el diálogo antes de volver
a editar. Si aparece un error, revisa el borrador y el historial antes de
reintentar. En Plantillas, sustituir trabajo propio en práctica guarda una
revisión previa. En repaso la copia solo dura en el almacenamiento local de
esa sesión: usa **Recuperar código anterior** antes de terminar el repaso.

Una vez aprobado el canal, verifica por separado el kit del lanzador y la clave
pública Ed25519 del certificador según el procedimiento de abajo. Obtén por
canales independientes la huella SHA-256 del SPKI DER, la versión y el SHA-256
del núcleo (hexadecimal en minúsculas). La clave PEM debe ser propia y sin
escritura de grupo ni de terceros. Tras verificar y extraer en privado:

```sh
python3 -I algora-desktop/algora.py trust pin HUELLA CLAVE_PUBLICA VERSION SHA256_NUCLEO
algora-desktop/install
```

La primera instalación descarga la versión fijada. `trust.json` y `release.pub`
residen en `$XDG_CONFIG_HOME/algora-desktop/` (0700, por defecto
`~/.config/algora-desktop`). Conserva ambos con la configuración privada.
La instalación estable falla de forma segura si aún no existen esos materiales.
Repetir el instalador vuelve a registrar la instalación existente.

Desde Aplicaciones abre **Algora**. En el dock de COSMIC usa el menú contextual
de su icono para anclarla. Cierra la ventana después de guardar y de terminar
los envíos. El lanzador espera al navegador, al trabajo registrado en la base
y al cierre de Spring antes de terminar el runner y detener el PostgreSQL que
arrancó. No fuerces el cierre mientras espera. El navegador puede mantener
abiertas ventanas secundarias. Una segunda apertura avisa si la sesión sigue
ocupada. El arranque en frío necesita descargar la imagen si falta.
Si el cierre está esperando trabajo, abre de nuevo para retomar la sesión.
Tras 60 s de espera se puede aplazar el cierre. Los procesos se conservan:
consulta **Versión y estado** y vuelve a abrir cuando termine la operación.
Un candidato del puente vinculado a un envío en cola (`PAGE_VERDICT_PENDING`,
`IQ`) sin veredicto ni reserva de trabajo deja de bloquear el cierre una vez
superados los cinco minutos posteriores a su expiración. El historial queda
disponible para conciliación manual. El cierre no confirma el resultado, no
consulta al juez y no reintenta el envío.
Los plazos Docker se suman a esa espera. Si el navegador no responde, cierra
las ventanas de su perfil y reintenta. No mates procesos por puerto.

**Algora · Mantenimiento** está en Aplicaciones y en la acción contextual.
Permite consultar estado y versión, ver novedades, activar o desactivar las
actualizaciones al inicio, actualizar, crear copias, volver atrás, abrir los
registros o desinstalar. Cierra antes la ventana principal para las operaciones
exclusivas. Los diálogos usan botones GTK con texto, foco y navegación por
teclado. Tab y Mayús+Tab recorren los controles, Intro o Espacio activan
la acción y F6 vuelve al mensaje. Para actualizar, reparar, volver atrás
o retirar el lanzador se pide confirmar con una segunda activación.
Escape cancela la confirmación, solicita detener una tarea en el siguiente
punto seguro o cierra la ventana inactiva. Una fase ya iniciada puede acabar
antes de que se atienda la solicitud.

## Aislamiento y operación

- `$XDG_DATA_HOME/algora-desktop` (`~/.local/share/algora-desktop`): lanzador,
  versiones y tarballs por SHA-256, bloqueos, réplica `current.json` y perfil de navegador.
  Los accesos e iconos se instalan en `applications` e `icons/hicolor`.
- Configuración: `installation` contiene el secreto de PostgreSQL y determina
  el nombre de proyecto y volumen. **No lo borres**. Guarda el directorio
  completo, incluidos `committed.json` y `cluster`, con cada volcado.
  El primer arranque registra el identificador de PostgreSQL antes de iniciar
  Spring. Si falta o cambia, detén la operación y recupera el volumen y la
  configuración originales. No adoptes automáticamente un volumen nuevo ni
  copies el lanzador sobre perfiles antiguos sin identidad registrada.
  `settings.json` opcional:
  `{"browser":"brave-browser","jdk":"/ruta/jdk-17","clangd":"/ruta/clangd"}`.
  Mantén el mismo navegador y perfil. Nunca apuntes al perfil de uso habitual.
- `$XDG_STATE_HOME/algora-desktop` (`~/.local/state/algora-desktop`): estado de los servicios,
  registros rotativos, último control, copias JSON y `pg_dump -Fc`.
  `$XDG_RUNTIME_DIR/algora-desktop`: temporales del runner, Java y navegador.
- Spring sirve la web y API en `http://127.0.0.1:18741`, runner 28742,
  PostgreSQL 58435, proyecto Compose aleatorio persistente. El puerto web
  se reserva para Desktop porque `extension/manifest.portable.json` y
  `extension/src/protocol.js` solo admiten 8741 y 18741. No simultanear con
  Lima portátil en ese puerto. Si hay conflicto, no se mata al ocupante.
- La base empieza con el catálogo incluido en el JAR. La descarga automática
  de muestras está desactivada; puedes importar las fichas desde Algora. Para trasladar el
  cuaderno haz primero ambas copias del origen según
  `docs/procedimientos-actualizacion-v1.2.0.md`. Restaura el JSON en Ajustes
  solo sobre un destino deliberadamente vacío; restaurar sustituye datos.
  Conserva también el volcado completo, el secreto y el perfil en almacenamiento
  privado cifrado. Nunca adjuntes estos ficheros a una incidencia.
- El desinstalador quita accesos, iconos y código del lanzador. Conserva
  versiones, volúmenes, configuración, registros, perfil y copias. Para
  recuperar el acceso repite `desktop/install`. Si se pierde el secreto,
  recupera su copia antes de intentar arrancar.

### Reparar sin perder el cuaderno

1. Cierra las ventanas de Algora. Si hay un cierre pendiente se comprueban
   PID, tiempo de creación, directorio y marca privada de los hijos. Solo
   se señalizan los procesos recuperados mediante pidfd. No borres
   `services.json`, `database.json` ni los bloqueos durante la recuperación.
2. Usa **Reparar instalación**. Verifica el SHA-256 del tarball local,
   aparta la extracción dañada en `quarantine-*`, regenera binarios y
   accesos y conserva la selección de base. Si el lanzador está dañado,
   repite el instalador del kit verificado. Si falta el tarball, suministra
   al instalador el archivo exacto y el SHA-256 de la versión instalada.
3. La falta de `current.json` se resuelve desde `committed.json`. Si se
   pierde el registro confirmado o cambia el secreto, restaura la configuración
   privada del último estado confirmado. No improvises un selector.
   Desde el checkout revisado, con el hash del inventario custodiado por separado:

   ```sh
   python3 desktop/recover_config.py COPIA.inventory SHA256_INVENTARIO DIRECTORIO_NUEVO
   ```

   El programa valida el conjunto y deja tres ficheros en `inspection/`.
   No arranca PostgreSQL ni cambia el perfil. Antes de usar esos ficheros
   comprueba identidad del volumen, fecha, base activa, versión máxima y
   escrituras posteriores. No reemplaces una configuración más reciente.
4. Si Spring murió durante un trabajo, cierra las ventanas y vuelve a abrir.
   Cuando solo quede el runner propio y no haya otros clientes ni API activa,
   el lanzador lo detendrá. Spring marcará las ejecuciones interrumpidas al
   reiniciar. Comprueba el historial antes de repetirlas. Si persiste el aviso
   de volumen o identidad, conserva las copias y solicita revisión.

## Arquitectura y juez

Se usa el tarball de `scripts/prepare-release.sh`. `scripts/dev` necesita
fuentes, Vite, Maven y el entorno de desarrollo. `scripts/start-release.sh`
inicia Compose y termina ambos hijos juntos; el adaptador conserva su contrato
de entorno y arranca los procesos directamente para controlar el orden de parada,
los logs y la base de destino. Reutiliza Compose, Flyway, el runner, la API
de backup y las comprobaciones de `scripts/portable/activate.py` sin invocar
su instalador root ni su intercambio de bases en el invitado.

Chromium en modo aplicación usa el motor ya instalado y el perfil MV3 nativo.
Tauri con WebKitGTK no ofrece ese entorno de extensión; Electron incorpora otro
motor y su propia política de parches y soporte parcial de extensiones. Un
acceso web normal no garantiza la separación de perfil ni la ventana.
El navegador usa un proxy SOCKS5 sin servidor (`127.0.0.1:0`), sin alternativa
directa salvo `http://127.0.0.1:18741`, `https://aceptaelreto.com:443` y
`https://code.jquery.com:443` (necesario únicamente para cargar `jquery-1.11.0.min.js`
en el diálogo de inicio de sesión y los formularios de ¡Acepta el reto!; el resto
de dominios, incluidos `fonts.googleapis.com`, HTTP, otros puertos y subdominios,
permanecen bloqueados). Abre los demás enlaces en tu navegador habitual.
Esta medida reduce conexiones de fondo; no constituye un cortafuegos.

La edición portátil del puente es la única candidata en ese puerto. Se mantiene
D+ manual; el puente experimental requiere aprobación privada específica.
La acción «Ajustes con barra de extensiones» abre otra ventana del perfil
Algora mientras está en marcha. Ciérrala al terminar para permitir el cierre
de los servicios. Tras instalar o reinstalar la extensión MV3 con Algora ya
abierta, recarga la ventana de Algora una vez (`Ctrl+R`) para que el navegador
inyecte `content_algora.js`. Una extensión descomprimida puede cambiar de ID al
cambiar de ruta: no se traslada ni empareja automáticamente. Consultar
`docs/guia-extension-juez-bridge.md` y `docs/juez-oficial-autorizacion-y-operacion.md`.
Los ensayos del juez requieren su protocolo autorizado independiente. Si aparece
`solo_local`, registra ruta, puerto efectivo, Host, Origin y Sec-Fetch-Site sin
cookies ni secretos en #125; nunca desactives el filtro.

## Canal estable y recuperación

Al activar la opción automática y provisionar la clave se consulta la última
release de GitHub al abrir, como máximo una vez cada 24 horas. De fábrica
no se consulta el canal durante el arranque. La consulta manual
muestra notas publicadas; la activación requiere además firma válida, versión,
digest del asset, ejecución `push` satisfactoria de `release.yml` para el tag
y commit correspondientes, revisión del tarball y manifiesto interno. No hay
actualización de `develop` ni ejecución de artefactos de PR. El adaptador
se mantiene por separado del núcleo y se renueva con el kit revisado.

El responsable, **solo tras la certificación**, coteja el artefacto con la salida
de la CI del tag, prepara `desktop.json` con `desktop/certification.py ARCHIVO RUN INFORME
--ci-zip ORIGINAL.zip --certification-approved`, revisa sus campos y firma exactamente esos bytes
fuera de CI con Ed25519 (firma binaria `desktop.sig`, `openssl pkeyutl -sign -rawin`).
El informe es un acta JSON con `decision` igual a `GO`, `evidence` (referencia
al expediente revisado), `repository`, `version`, `commit`, `run` numérico,
`kit_sha256`, `artifact_sha256` y `sha256` del núcleo aceptado. El certificador
exige coincidencia exacta. La autenticidad del acta y la suficiencia de las
pruebas son responsabilidad de los revisores y del firmante.
El ZIP debe ser la descarga original de Actions, sin recomprimir, del artefacto
`algora-distribucion` de ese run. El certificador verifica su digest y compara
los bytes del núcleo y `desktop-kit.tgz` con los del ZIP. En una publicación
autorizada se adjuntarían ambos junto a `desktop.json` y `desktop.sig`. El workflow no produce
esa aprobación ni custodia claves. El firmante acredita la correspondencia
del digest con la CI y la aprobación forense; el cliente verifica su firma
y contrasta la ejecución en GitHub. Se exige `desktop_protocol: 1`,
`platform: linux-x86_64`, `kit_sha256`, `artifact_sha256` y `report_sha256`.
Si Actions aún lista el ZIP debe coincidir; cuando devuelve una lista vacía,
la evidencia del ZIP es la certificación firmada. No aceptar una clave del propio asset.

Antes de extraer, usar una copia independiente y revisada del verificador:
`python3 -I desktop/verify_kit.py DIRECTORIO CLAVE_PUBLICA VERSION_ESPERADA HUELLA`.
El directorio privado debe contener los cuatro archivos. Contrastar la versión
por un canal independiente para impedir la reproducción de una entrega vieja.
Conservar la clave privada fuera de GitHub, preferiblemente en dispositivo de
firma con acceso restringido y copia cifrada separada. Registrar huella, custodio,
SHA, run y aprobación. Ante compromiso, suspender el canal y sustituir la
clave pública por vía independiente antes de reactivarlo. Un rollback explícito
conserva el máximo de versión conocido en el selector; el instalador no protege
contra un atacante que controle el perfil y restaure a la vez todo su estado.

Con la aplicación cerrada y desde un kit independiente de confianza:

```sh
python3 -I algora-desktop/algora.py trust revoke HUELLA_ACTIVA
python3 -I algora-desktop/algora.py trust rotate NUEVA_HUELLA NUEVA_PUBLICA VERSION SHA256_NUCLEO
```

`revoke` corta la confianza de ese cliente. `rotate` también sirve directamente
para una rotación programada: revoca la anterior y rechaza huellas revocadas,
versiones inferiores al mínimo y cambios de hash para el mismo mínimo.
Una interrupción entre ficheros bloquea la verificación por discrepancia;
comprueba la política y repite la rotación si aún consta la raíz anterior.
Las actualizaciones automáticas requieren nueva activación. No hay revocación
remota ni retirada automática de binarios instalados: si pudo ejecutarse
código comprometido, aísla el equipo y recupera desde un entorno limpio.

Se exporta el JSON y un volcado completo antes de migrar una copia restaurada.
Reserva como mínimo cinco veces el tamaño de la base más 256 MiB tanto en
estado como en el volumen PostgreSQL. Es una estimación; conserva el origen
si el espacio se agota. Cada conjunto completo contiene `.json`, `.dump` y
`.inventory` con identidad, recuentos, espacio y hashes. Descarta como fuente
de restauración cualquier `.part` o conjunto incompleto. También es imprescindible
el archivo privado `.recovery`: contiene **el secreto de PostgreSQL**, `cluster`
y `committed.json` del instante de la copia. Mantén todo el conjunto cifrado
al trasladarlo. No lo adjuntes a incidencias. Si falta el selector, verifica
los hashes del inventario contra una copia externa fiable y recupera las tres
cadenas con sus nombres originales y permisos 0600 en un entorno separado.
Examina primero las escrituras posteriores: volver al selector de una copia
anterior puede ocultar progreso y rebajar el máximo de versión conocido.
Valida de nuevo la política de confianza desde un canal independiente.
El lanzador comprueba
los hashes antes de migrar y coteja la base restaurada con la original.
Se comparan las tablas, la generación, el esquema y los tres perfiles. Solo se
reemplaza el selector después del cierre satisfactorio. Una interrupción
anterior deja el selector previo. Al volver atrás se clonan **los datos actuales**;
si el binario anterior exige otro esquema se rechaza para evitar pérdidas.
Tras una migración incompatible se necesita una recuperación supervisada con
copias y conciliación de los cambios posteriores. Las bases anteriores,
candidatas fallidas y copias se conservan; vigila el espacio antes de actualizar.

## Laboratorio desechable

Desde la raíz, define `TMPDIR` en un directorio nuevo privado. Usa la versión
de JDK 17 real de tu sistema. Los tests no necesitan claves de publicación.

```sh
python3 desktop/package.py "$TMPDIR/kit.tar.gz"
python3 -m unittest discover -s desktop -v
node --test extension/tests/*.test.mjs
scripts/prepare-release.sh 1.2.0-desktop.206 "$TMPDIR/out"
curl -fLsS https://github.com/ifonlob/Algora/releases/download/v1.1.1/algora-1.1.1.tar.gz -o "$TMPDIR/old.tar.gz"
python3 desktop/integration.py "$TMPDIR"/out/*.tar.gz "$TMPDIR/old.tar.gz" /ruta/jdk-17
python3 desktop/smoke.py "$TMPDIR"/out/*.tar.gz /ruta/jdk-17
python3 desktop/wayland.py google-chrome brave-browser chromium
python3 desktop/accessibility.py
python3 desktop/dock.py
python3 desktop/dev_probe.py /ruta/jdk-17
scripts/prepare-release.sh 1.2.1 "$TMPDIR/segundo"
python3 desktop/signed.py "$TARBALL_PREVIO" "$TMPDIR"/segundo/*.tar.gz /ruta/jdk-17
```

`integration.py` usa HOME temporal, puertos 29751/29752/59451 y destruye
exclusivamente su propio proyecto aleatorio. Comprueba el hash histórico
documentado de 1.1.1. El modo `desktop/install TAR SHA256` acepta únicamente
un candidato `-desktop.N` al inicializar un entorno vacío. Es confianza local
explícita para laboratorio; no acredita una versión estable.
`smoke.py` abre Chrome sobre una instalación temporal en 29761/29762/59461
y termina exclusivamente el navegador de esa prueba. `wayland.py` verifica
la identidad del compositor con un servidor HTTP local efímero; admite rutas
absolutas. Se registran alias `.desktop` ocultos para el ID que generan Chrome
y Brave con el perfil `Algora`, además del lanzador visible `algora.desktop`.
Para `signed.py` establece `TARBALL_PREVIO` en el tarball local
`algora-1.2.0-desktop.205.tar.gz` generado sobre `b178695`. La segunda
compilación debe tener un JAR diferente de esquema V23. `1.2.1` es
un identificador de prueba local. Se usan los puertos 29781/29782/59481.
`dev_probe.py` requiere las dependencias de `frontend` y caché Maven ya
preparadas. Usa una copia temporal de HEAD y puertos 29871–29873 y 59871.
Orca, Xvfb, xdotool, AT-SPI, D-Bus, Pillow y COSMIC permiten las pruebas
gráficas anidadas. Si ya hay otro Orca activo, posponer la prueba sin
reemplazarlo. No ejecutes estas pruebas sobre un perfil personal.
