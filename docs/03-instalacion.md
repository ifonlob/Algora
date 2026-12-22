# 3. Instalación y configuración

## Objetivo de esta sección

Documentar cómo preparar Algora desde la release publicada y desde el código fuente, usando exactamente los archivos y scripts reales del repositorio. Se distinguen la versión publicada (v1.1.0) del desarrollo actual en la rama `develop`.

## Requisitos previos

### Comunes a toda instalación

| Requisito | Detalle |
|---|---|
| Sistema | Linux x86-64 |
| Java | JDK 21+ para compilar el backend desde fuentes; no es necesario para arrancar la release (el JAR ya está compilado) |
| Python | 3.10+ para el runner |
| Bash, GNU tar, coreutils | Para extraer y verificar el paquete |
| `curl`, `unzip` | Para descargar y manejar artefactos |
| Docker con Compose | Acceso a la imagen de PostgreSQL 17 fijada en `compose.yaml` |
| Git | Solo para instalación desde código fuente |

### Para ejecutar soluciones (runner)

Usuario sin privilegios con sesión de systemd y cgroups v2, Bubblewrap, `/usr/bin/dash` y las bibliotecas de Debian/Ubuntu x86-64.

- Java: OpenJDK 17 o un JDK 7 completo configurado mediante `RETOLAB_SANDBOX_JDK7`.
- C/C++: GCC, G++, binutils y cabeceras (`build-essential` en Debian/Ubuntu).

### Para desarrollo desde fuentes

Además de lo anterior: JDK 21+ (no solo el runtime), Git, Node.js 22.12 o posterior de la serie 22 (o 24+) y npm. No es necesario instalar Maven: el wrapper `mvnw` descarga y verifica la ZIP fijada.

## Instalación nativa desde la release v1.1.0

Para el ZIP de Ubuntu 24.04 LTS x64, consulta la [guía de distribución](distribucion.md). Los pasos siguientes corresponden al tarball en Ubuntu 25.10 x64.

Descargar `algora-1.1.0.tar.gz` y `SHA256SUMS` de la [release oficial](https://github.com/ifonlob/Algora/releases/tag/v1.1.0). El paquete incluye la web compilada: no se necesita Node ni Maven para arrancarlo.

### Paso 1. Verificar e extraer

Desde el directorio de descarga:

```bash
grep '  algora-1.1.0.tar.gz$' SHA256SUMS | sha256sum -c -
mkdir instalacion && tar -xzf algora-1.1.0.tar.gz -C instalacion
cd instalacion/algora-1.1.0
sha256sum -c SHA256SUMS
install -m 600 .env.example .env
```

### Paso 2. Configurar `.env`

Editar `.env` (configuración de shell de confianza) y, al menos:

- Cambiar `RETOLAB_DB_PASSWORD` antes del primer arranque (instalación nueva).
- Si ya existe otra instalación, elegir un `COMPOSE_PROJECT_NAME` nuevo y puertos libres (`RETOLAB_DB_PORT`, `RETOLAB_API_PORT`, `RETOLAB_RUNNER_PORT`) antes de iniciar: por defecto Compose puede reutilizar la base `retolab`.

Opcionales:

- `RETOLAB_LOAD_SAMPLES=false` para posponer la descarga de muestras iniciales.
- `RETOLAB_SANDBOX_JDK7` para el perfil Java 7 real (perfil verificado).
- `RETOLAB_AI_URL`, `RETOLAB_AI_MODEL`, `RETOLAB_AI_KEY` para el proveedor IA opcional (servidor).

Conservar las claves fuera del paquete.

### Paso 3. Arrancar

```bash
./scripts/start-release.sh
```

Abrir **http://127.0.0.1:8741** (puerto por defecto; Spring sirve la web y `/api/v1` en el mismo puerto de loopback). Comprobar el catálogo y **Ajustes → Compiladores locales**.

Si se quiere el perfil Java 7 real, descomentar `RETOLAB_SANDBOX_JDK7` en `.env` apuntando a un JDK 7 completo: el arranque lo transmite al runner y Ajustes → Compiladores locales mostrará el perfil verificado.

`Ctrl+C` detiene el backend y el runner. `docker compose stop db` pausa PostgreSQL conservando el volumen.

### Paso 4. Antes de actualizar

Exportar la copia privada del cuaderno desde Ajustes y conservar el `.env` aparte. Extraer cada versión en un directorio nuevo. No arrancar un binario antiguo contra una base ya migrada: usar un proyecto y volumen nuevos y una copia compatible.

## Instalación desde el código fuente

Clonar la etiqueta publicada o la rama de desarrollo:

```bash
git clone --branch v1.1.0 https://github.com/ifonlob/Algora.git
cd Algora
install -m 600 .env.example .env
```

Configurar `.env` igual que para la release. Si hay otra instancia web, cambiar también `RETOLAB_WEB_PORT`.

Ejecutar el arranque de desarrollo:

```bash
./scripts/dev
```

Abrir **http://127.0.0.1:5173** (puerto por defecto de Vite, que reenvía `/api` al backend local). La primera vez se descargan las dependencias y, si están disponibles, las muestras de las fichas iniciales.

`Ctrl+C` detiene la aplicación; `docker compose stop db` pausa PostgreSQL conservando el volumen.

Diagnóstico opcional: `python3 runner/server.py --check` prueba los perfiles del ejecutor. Lee las variables exportadas de la sesión, no `.env` directamente.

Usar `develop` en lugar de la etiqueta para contribuir.

## Variables de entorno esenciales (`.env`)

| Variable | Para qué |
|---|---|
| `RETOLAB_DB_PASSWORD` | Contraseña de PostgreSQL en instalación nueva |
| `RETOLAB_DB_PORT` | Puerto de PostgreSQL si conviven varias instalaciones |
| `RETOLAB_API_PORT` | Puerto de la API/backend |
| `RETOLAB_RUNNER_PORT` | Puerto del runner de ejecución |
| `RETOLAB_WEB_PORT` | Puerto del servidor web solo en desarrollo |
| `COMPOSE_PROJECT_NAME` | Aísla instalaciones paralelas (proyecto y volumen propios) |
| `RETOLAB_SANDBOX_JDK` | Ruta al OpenJDK 17 para el perfil Java aproximado |
| `RETOLAB_SANDBOX_JDK7` | Ruta a un JDK 7 completo (perfil Java verificado) |
| `RETOLAB_LOAD_SAMPLES=false` | Pospone la descarga de muestras iniciales |
| `RETOLAB_AI_URL` / `RETOLAB_AI_MODEL` / `RETOLAB_AI_KEY` | Proveedor IA servidor (opcional; por pantalla es temporal) |

Si el ejecutor no arranca, el editor sigue funcionando. Consultar `.retolab/runner-rotativo.log` y `.retolab/backend-rotativo.log` en la release; en desarrollo los nombres incluyen el puerto antes de `-rotativo.log`.

## Primer arranque

1. Extraer el paquete y verificar checksums.
2. Crear y editar `.env` a partir de `.env.example` (cambiar `RETOLAB_DB_PASSWORD`).
3. Ejecutar `./scripts/start-release.sh` (release) o `./scripts/dev` (fuentes).
4. Abrir la URL indicada (8741 release / 5173 desarrollo).
5. Comprobar el catálogo y Ajustes → Compiladores locales.
6. Opcional: configurar `RETOLAB_SANDBOX_JDK7` para el perfil Java 7 real.

## Resolución de problemas

| Síntoma | Posible causa | Acción |
|---|---|---|
| El runner no arranca | Faltan Bubblewrap, cgroups v2, systemd de usuario o `/usr/bin/dash` | Consultar `.retolab/runner-rotativo.log`; el editor sigue funcionando |
| Puerto ya en uso | Otra instalación con el mismo `COMPOSE_PROJECT_NAME` o puertos | Cambiar `COMPOSE_PROJECT_NAME` y los puertos `RETOLAB_*_PORT` |
| Error de contraseña DB | `RETOLAB_DB_PASSWORD` no cambiado o base reutilizada | Usar proyecto y volumen nuevos |
| Catálogo vacío | Importación no ejecutada o muestra no disponible | La ficha puede descubrirse sin muestra; no es error |
| Perfil Java 7 no aparece | `RETOLAB_SANDBOX_JDK7` no apunta a un JDK 7 completo | Verificar la ruta y reiniciar el runner |
| Fallo al restaurar copia | Destino con datos o relaciones inválidas | Usar destino vacío; la restauración valida relaciones |
| Backend no responde | Puerto ocupado o fallo de inicio | Consultar `.retolab/backend-rotativo.log` |

## Verificaciones tras la instalación

- [ ] `http://127.0.0.1:8741` responde (release) o `5173` (desarrollo).
- [ ] El catálogo lista fichas y los filtros se aplican.
- [ ] Ajustes → Compiladores locales muestra los perfiles disponibles.
- [ ] Se puede crear un borrador, ejecutar una muestra y ver el resultado.
- [ ] Los registros rotativos se escriben en `.retolab/`.

## Navegación

[Anterior: 02-descripcion.md](02-descripcion.md) | [Índice: docs/README.md](README.md) | [Siguiente: 04-guia-estilos.md](04-guia-estilos.md)
