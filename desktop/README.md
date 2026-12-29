# Algora Desktop · laboratorio #205

**NO-GO para uso estable.** Rama independiente `feat/algora-desktop`. Se necesita
la base final de la certificación transversal G2-A++, repetir las pruebas y
obtener la aprobación del responsable de publicación. Ningún comando de este
directorio publica, fusiona, aprueba G1 ni habilita funciones del juez.

## Instalación personal

Pop!_OS x86-64, Python 3.12+ con PyGObject GTK 4, OpenSSL 3, Java 21,
OpenJDK 17 para las soluciones, GCC/G++, Bubblewrap, systemd de usuario y
Docker Compose v2 con acceso a PostgreSQL 17. El acceso al daemon Docker tiene
privilegios elevados; el instalador no cambia grupos ni solicita sudo.
Para las prestaciones adicionales de clangd y GDB consulta `docs/distribucion.md`.
Instala Brave, Chrome o Chromium nativo (por ese orden de detección).

Una vez aprobado el canal, verifica por separado el kit del lanzador y la clave
pública Ed25519 del certificador. Coloca la clave PEM pública con nombre
`release.pub` en `$XDG_CONFIG_HOME/algora-desktop/` (directorio privado 0700,
por defecto `~/.config/algora-desktop`). Ejecuta `desktop/install` una vez
(`algora-desktop/install` dentro del kit extraído).
La instalación estable falla de forma segura si aún no existen esos materiales.
Repetir el instalador vuelve a registrar la instalación existente.

Desde Aplicaciones abre **Algora**. En el dock de COSMIC usa el menú contextual
de su icono para anclarla. Cierra la ventana después de guardar y de terminar
los envíos. El lanzador espera al navegador, al trabajo registrado en la base
y al cierre de Spring antes de terminar el runner y detener el PostgreSQL que
arrancó. No fuerces el cierre mientras espera. El navegador puede mantener
abiertas ventanas secundarias. Una segunda apertura avisa si la sesión sigue
ocupada. El arranque en frío necesita descargar la imagen si falta.

**Algora · Mantenimiento** está en Aplicaciones y en la acción contextual.
Permite consultar estado y versión, ver novedades, activar o desactivar las
actualizaciones al inicio, actualizar, crear copias, volver atrás, abrir los
registros o desinstalar. Cierra antes la ventana principal para las operaciones
exclusivas. Los diálogos usan botones GTK con texto, foco y navegación por
teclado. Los errores de dependencia se muestran sin abrir terminal.

## Aislamiento y operación

- `$XDG_DATA_HOME/algora-desktop` (`~/.local/share/algora-desktop`): lanzador,
  versiones por SHA-256, selector atómico `current.json` y perfil de navegador.
  Los accesos e iconos se instalan en `applications` e `icons/hicolor`.
- Configuración: `installation` contiene el secreto de PostgreSQL y determina
  el nombre de proyecto y volumen. **No lo borres**. `settings.json` opcional:
  `{"browser":"brave-browser","jdk":"/ruta/jdk-17","clangd":"/ruta/clangd"}`.
  Mantén el mismo navegador y perfil. Nunca apuntes al perfil de uso habitual.
- `$XDG_STATE_HOME/algora-desktop` (`~/.local/state/algora-desktop`): bloqueo,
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
No se añaden puentes JS nativos, permisos, proxies ni excepciones de seguridad.

La edición portátil del puente es la única candidata en ese puerto. Se mantiene
D+ manual; sin carga automática, credenciales, emparejamiento, consultas WS ni
flags G1. Una extensión descomprimida puede cambiar de ID al cambiar de ruta:
no se traslada ni empareja automáticamente. Consultar
`docs/guia-extension-juez-bridge.md` y `docs/juez-oficial-autorizacion-y-operacion.md`.
Los ensayos del juez requieren su protocolo autorizado independiente. Si aparece
`solo_local`, registra ruta, puerto efectivo, Host, Origin y Sec-Fetch-Site sin
cookies ni secretos en #125; nunca desactives el filtro.

## Canal estable y recuperación

Como máximo una vez cada 24 horas al abrir se consulta la última release de
GitHub. La opción automática está apagada inicialmente. La consulta manual
muestra notas publicadas; la activación requiere además firma válida, versión,
digest del asset, ejecución `push` satisfactoria de `release.yml` para el tag
y commit correspondientes, revisión del tarball y manifiesto interno. No hay
actualización de `develop` ni ejecución de artefactos de PR. El adaptador
se mantiene por separado del núcleo y se renueva con el kit revisado.

El responsable, **solo tras la certificación**, coteja el artefacto con la salida
de la CI del tag, prepara `desktop.json` con `desktop/certification.py ARCHIVO RUN INFORME
--certification-approved`, revisa sus campos y firma exactamente esos bytes
fuera de CI con Ed25519 (firma binaria `desktop.sig`, `openssl pkeyutl -sign -rawin`).
Adjunta ambos al tarball en la release estable. El workflow actual no produce
esa aprobación ni custodia claves. El firmante acredita la correspondencia
del digest con la CI y la aprobación forense; el cliente verifica su firma
y contrasta la ejecución en GitHub. No aceptar una clave del propio asset.

Se exporta el JSON y un volcado completo antes de migrar una copia restaurada.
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
python3 desktop/test_desktop.py
node --test extension/tests/*.test.mjs
scripts/prepare-release.sh 1.2.0-desktop.205 "$TMPDIR/out"
curl -fLsS https://github.com/ifonlob/Algora/releases/download/v1.1.1/algora-1.1.1.tar.gz -o "$TMPDIR/old.tar.gz"
python3 desktop/integration.py "$TMPDIR"/out/*.tar.gz "$TMPDIR/old.tar.gz" /ruta/jdk-17
python3 desktop/smoke.py "$TMPDIR"/out/*.tar.gz /ruta/jdk-17
python3 desktop/wayland.py google-chrome brave-browser chromium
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
