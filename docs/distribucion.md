# Distribución local de Algora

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
