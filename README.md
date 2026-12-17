<p align="center">
  <img src="frontend/public/algora.svg" alt="Logotipo de Algora" width="112">
</p>

<h1 align="center">Algora</h1>

<p align="center">
  <strong>Un cuaderno local para practicar programación y volver sobre lo aprendido</strong><br>
  Java, C y C++ con ejecución aislada, sesiones reanudables y recomendaciones explicables.
</p>

<p align="center">
  <a href="https://github.com/ifonlob/Algora/releases/tag/v1.0.0"><img src="https://img.shields.io/github/v/release/ifonlob/Algora?style=flat-square&label=release&color=2f6fed" alt="Última release"></a>
  <a href="https://github.com/ifonlob/Algora/actions/workflows/ci.yml?query=branch%3Adevelop"><img src="https://img.shields.io/github/actions/workflow/status/ifonlob/Algora/ci.yml?branch=develop&style=flat-square&label=CI&color=2ea043" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-6b7280?style=flat-square" alt="Licencia MIT"></a>
  <img src="https://img.shields.io/badge/Java-21%20%7C%20JDK%207%20real%20opcional-b07219?style=flat-square" alt="Java 21 y JDK 7 opcional">
  <img src="https://img.shields.io/badge/PostgreSQL-17-316192?style=flat-square" alt="PostgreSQL 17">
</p>

<p align="center">
  <a href="https://github.com/ifonlob/Algora/releases/tag/v1.0.0">Descargar v1.0.0</a> ·
  <a href="#instalación">Instalación</a> ·
  <a href="#funcionalidades">Funcionalidades</a> ·
  <a href="#motor-adaptativo">Motor adaptativo</a> ·
  <a href="#arquitectura">Arquitectura</a> ·
  <a href="docs/verificacion.md">Verificación</a> ·
  <a href="ROADMAP.md">Roadmap</a> ·
  <a href="CHANGELOG.md">Cambios</a>
</p>

---

Algora es una aplicación local y privada para practicar problemas reales de
**[¡Acepta el reto!](https://aceptaelreto.com)** en Java, C y C++. Abres un reto
con una muestra cuando esté disponible, escribes en un borrador por lenguaje,
ejecutas con perfiles locales de compatibilidad y cierras la sesión con una
reflexión. Cada resultado queda ligado a la revisión exacta de código que lo
produjo. El motor adaptativo combina señales de práctica y repaso para sugerir
el siguiente paso.

> Capturas de v1.0.0 en una instancia desechable. Los títulos, el ejercicio, la
> prueba y el código son de demostración; los contadores provienen de la sesión
> real de Playwright. No se descargaron muestras del juez para las capturas.

<p align="center">
  <img src="docs/img/inicio.webp" alt="Inicio de Algora con el acceso a la práctica, los repasos pendientes y la actividad semanal" width="900">
</p>

## Funcionalidades

### Práctica diaria, sin fricción

- **Catálogo ampliable** con búsqueda y filtros de concepto y dificultad. Las fichas descubiertas no necesariamente tienen una muestra disponible. Los filtros se conservan al volver del editor.
- **Editor CodeMirror 6** con resaltado para Java, C y C++, plantilla automática por esquema de entrada (contador, centinela, EOF, caso único…) y plantillas manuales con previsualización. Cada lenguaje conserva **su propio borrador**.
- **Historial de revisiones**: nombra alternativas, compara, restaura como revisión nueva y descarga el código exacto.
- **Notas personales**, enunciado privado autorizado, favoritos y valoración propia sobre la estimación didáctica.

### Ejecución aislada y compatible con el juez

| Lenguaje | Perfil local | Fidelidad frente al juez |
|---|---|---|
| Java | JDK 7 real si configuras `RETOLAB_SANDBOX_JDK7` (`javac`/`java` 1.7, `-source/-target 7`); si no, OpenJDK 17 con `--release 7` | Real verificada con JDK 7 completo; aproximada (bytecode/API 7 sobre JVM moderna) sin él |
| C | GCC `-std=c17` | Aproximada: el juez no publica estándar ni versión |
| C++ | G++ `-std=c++11` | Mismo estándar publicado; entorno y compilador no necesariamente idénticos |

La compilación y la ejecución corren en un servicio separado con
**Bubblewrap y cgroups v2**: sin red, con límites de CPU, memoria, procesos y
salida. Cada muestra se ejecuta por separado y la comparación es exacta
(normaliza CRLF a LF y conserva el resto, incluidos invisibles). El distintivo
«Ejemplos superados» nunca se presenta como aceptación oficial: el **AC se
declara manualmente** sobre la revisión exacta que enviaste al juez.

### Sesiones que respetan tu trabajo

- Una sola sesión activa. Si cambias de reto, eliges entre **continuar**, **cancelar** o **suspender y cambiar**.
- El cambio es **transaccional**: la pausa anterior y la apertura nueva se confirman juntas; si algo falla, no quedan sesiones huérfanas ni pierdes la anterior.
- Suspender conserva borrador y contexto **sin generar evidencia de aprendizaje**. Puedes reanudar desde Inicio, Plan, Progreso o Catálogo, incluso después de recargar.
- Los repasos ocultan tu código anterior hasta que identificas la sesión: primero recuerdas, después miras.

### Seguimiento basado en evidencias

El progreso es determinista y auditable, sin IA de por medio: ventanas de 60/30
días, observaciones recurrentes que exigen dos revisiones distintas, y niveles
por habilidad que distinguen *practicado*, *autónomo* y *repasado*. Pedir
pistas, tardar más o fallar un intento **no penaliza**; un fallo aislado no crea
un diagnóstico permanente.

## Motor adaptativo

Cinco componentes que hoy trabajan sobre tu evidencia real. Todos son
estimadores experimentales **sin calibrar empíricamente** (tarea R-607 del
roadmap): Algora los muestra como hipótesis explicables, nunca como dominio
certificado.

| Componente | Qué estima | Cómo lo consume Algora |
|---|---|---|
| **BKT** (Bayesian Knowledge Tracing) | Probabilidad de que domines un concepto | Señal de *necesidad*: qué conceptos conviene reforzar |
| **Elo** | Tu nivel frente a la dificultad de cada reto | Señal de *adecuación*: retos en tu zona de desarrollo |
| **FSRS-7** | Cuándo convendría repasar un reto, según valoraciones explícitas | Puede sugerir un repaso vencido sin cambiar el calendario guardado |
| **Grafo de prerrequisitos** | Qué conceptos sostienen a otros | Evidencia transferida de prerrequisitos ya trabajados |
| **Híbrido v2** (por defecto) | Ordena candidatos combinando necesidad, adecuación, urgencia, novedad, objetivo y grafo | Recomendador principal en Inicio y Plan, con el motor convencional v2 como **referencia y fallback visible** por familia |

Cuando queda registrada una recomendación híbrida, la elección puede vincular
la sesión a una decisión inmutable. La comparación en sombra y la evaluación
temporal permiten auditar las señales y los resultados sin confundir los datos
disponibles al recomendar con los obtenidos después.

Las pausas se descuentan al deduplicar evidencias: un repaso hecho *dentro* de
la pausa de una práctica no oculta una práctica independiente posterior.

### Tutor opcional, con consentimiento

El tutor gradúa la ayuda (pregunta → caso pequeño → concepto → pseudocódigo →
solución, esta última con confirmación extra) y propone cambios **revisables**:
nunca sustituye tu código en silencio. Los niveles básicos y las
recomendaciones funcionan sin IA. Toda consulta remota muestra destino y exige
confirmación por consulta; tus notas y tu enunciado privado nunca salen del
cuaderno, y la clave —si la introduces en pantalla— vive solo en la memoria del
backend. Puedes desactivar el proveedor cuando quieras.

## Recorrido de práctica

1. **Elige** un reto en Inicio o en el catálogo, con o sin recomendación.
2. **Programa y comprueba** una revisión en el editor. La prueba local compara la salida con la esperada.

   ![Editor Java con una prueba personal para sumar dos enteros](docs/img/editor.webp)

3. **Organiza** el objetivo, el tiempo y los repasos en Plan. Una sesión abierta se puede retomar desde allí.

   ![Plan de práctica con el selector de recomendador y una sesión abierta](docs/img/plan.webp)

4. **Cierra y reflexiona**. En Progreso puedes distinguir lo que has hecho de lo que ya tiene evidencia de aprendizaje.

   ![Progreso con el resumen semanal y las habilidades sin evidencia suficiente](docs/img/progreso.webp)

## Arquitectura

```mermaid
flowchart LR
  U((Usuario)) --> SPA["React · CodeMirror 6"]
  SPA -->|"/api/v1 · loopback"| API["Spring Boot 3.5 · Java 21 · JDBC y Flyway"]
  API --> PG[(PostgreSQL 17)]
  API -->|CodeRunner| RUN["Runner Python · Bubblewrap y cgroups v2"]
  RUN --> TC["JDK 7 o 17 · GCC · G++ · sin red"]
  API -->|"AIProvider · con consentimiento"| IA["Proveedor IA opcional"]
```

Backend modular (catálogo, práctica, tutor y aprendizaje separados por contratos
pequeños), persistencia PostgreSQL con **migraciones Flyway versionadas** y
copias privadas restaurables. En la release, Spring sirve también la web
compilada; desde fuentes, Vite sirve la web y reenvía `/api` al backend local.

## Stack tecnológico

| Capa | Tecnología |
|---|---|
| Frontend | React 19, TypeScript, Vite 8, CodeMirror 6 |
| Backend | Spring Boot 3.5, Java 21, JDBC (sin JPA), Flyway |
| Datos | PostgreSQL 17 (Docker Compose) |
| Ejecución | Python 3, Bubblewrap, cgroups v2, systemd de usuario |
| Perfiles | JDK 7 real opcional · OpenJDK 17 (`--release 7`) · GCC C17 · G++ C++11 |
| E2E | Playwright y Chromium con backend y PostgreSQL reales; CI sin runner |

## Instalación

- **Comunes:** Linux x86-64, Java 21+, Python 3.10+, Bash y Docker con Compose (acceso a la imagen de PostgreSQL 17). Los ejemplos de instalación usan GNU tar y coreutils.
- **Desde fuentes:** JDK 21+ (no solo el runtime), Git, `curl`, `unzip`, Node.js 22.12 o posterior de la serie 22 (o 24+) y npm. No necesitas instalar Maven: el wrapper descarga y verifica el ZIP fijado.
- **Para ejecutar soluciones:** usuario sin privilegios con sesión de systemd y cgroups v2, Bubblewrap, `/usr/bin/dash` y la disposición de bibliotecas de Debian/Ubuntu x86-64. Para Java, OpenJDK 17 o un JDK 7 completo configurado; para C/C++, GCC, G++, binutils y cabeceras (`build-essential` en Debian/Ubuntu).

### Instalación desde la release v1.0.0

Descarga `algora-1.0.0.tar.gz` y `SHA256SUMS` de la
[release oficial](https://github.com/ifonlob/Algora/releases/tag/v1.0.0).
En el directorio de descarga, verifica y extrae el paquete. No necesitas Node
ni Maven para arrancarlo.

```bash
sha256sum -c SHA256SUMS
mkdir instalacion && tar -xzf algora-1.0.0.tar.gz -C instalacion
cd instalacion/algora-1.0.0
sha256sum -c SHA256SUMS
install -m 600 .env.example .env
```

Edita `.env` y cambia `RETOLAB_DB_PASSWORD` antes del primer arranque. Si ya
tienes otra instalación, elige un `COMPOSE_PROJECT_NAME` nuevo **y puertos
libres** antes de iniciar: por defecto Compose puede reutilizar la base `retolab`.

```bash
./scripts/start-release.sh
```

Abre **http://127.0.0.1:8741** (puerto por defecto). Si quieres el perfil Java 7 real, descomenta
`RETOLAB_SANDBOX_JDK7` en tu `.env` apuntando a un JDK 7 completo: el arranque
lo transmitirá al runner y **Ajustes → Compiladores locales** mostrará el
perfil verificado. Antes de actualizar, exporta la copia privada del cuaderno
desde Ajustes y conserva tu `.env` aparte. Detalle completo en
[`docs/distribucion.md`](docs/distribucion.md).

### Instalación desde el código fuente

```bash
git clone --branch v1.0.0 https://github.com/ifonlob/Algora.git
cd Algora
install -m 600 .env.example .env
```

Configura `.env` igual que para la release. Si hay otra instancia web, cambia
también `RETOLAB_WEB_PORT`. Luego ejecuta:

```bash
./scripts/dev
```

Abre **http://127.0.0.1:5173** (puerto por defecto). La primera vez se descargan las dependencias y,
si están disponibles, las muestras de las fichas iniciales. `Ctrl+C` detiene la aplicación;
`docker compose stop db` pausa PostgreSQL conservando el volumen.

Diagnóstico opcional: `python3 runner/server.py --check` prueba los perfiles
del ejecutor. Lee las variables exportadas de la sesión, no `.env` directamente.
Usa `develop` en lugar de la etiqueta si quieres contribuir.

### Configuración esencial (`.env`)

| Variable | Para qué |
|---|---|
| `RETOLAB_DB_PASSWORD` | Contraseña de PostgreSQL en instalación nueva |
| `RETOLAB_DB_PORT` / `RETOLAB_API_PORT` / `RETOLAB_RUNNER_PORT` | Puertos si conviven varias instalaciones; `RETOLAB_WEB_PORT` solo en desarrollo |
| `RETOLAB_CLANGD_HOME` | Directorio opcional de clangd para el [análisis del editor](docs/editor-semantico.md) de C y C++ |
| `COMPOSE_PROJECT_NAME` | Aísla instalaciones paralelas (proyecto/volumen propios) |
| `RETOLAB_SANDBOX_JDK` | Ruta al OpenJDK 17 para el perfil Java aproximado |
| `RETOLAB_SANDBOX_JDK7` | Ruta a un JDK 7 real completo (perfil Java verificado) |
| `RETOLAB_LOAD_SAMPLES=false` | Pospone la descarga de muestras iniciales |
| `RETOLAB_AI_URL` / `RETOLAB_AI_MODEL` / `RETOLAB_AI_KEY` | Proveedor IA servidor (opcional; por pantalla es temporal) |

Si el ejecutor no arranca, el editor sigue funcionando. Consulta
`.retolab/runner-rotativo.log` y `.retolab/backend-rotativo.log` en la release;
en desarrollo los nombres incluyen el puerto antes de `-rotativo.log`.

## Seguridad y privacidad

- **Aislamiento o nada**: si Bubblewrap/cgroups no están disponibles, la ejecución se rechaza con diagnóstico de infraestructura. Nunca hay ejecución directa insegura.
- **Loopback por diseño**: base, web y ejecutor ligados a `127.0.0.1`, sin socket de Docker dentro de la caja de ejecución.
- **Copias privadas**: exporta el JSON desde Ajustes y guárdalo fuera del volumen. Excluye secretos, pero contiene tu trabajo. La restauración requiere un destino sin datos personales, valida las relaciones, desactiva el permiso remoto del tutor y protege frente a pestañas antiguas. Prueba la restauración en una instalación desechable antes de actualizar.
- **Consentimiento por consulta** antes de enviar código o contexto a un proveedor IA; claves solo en el servidor o en memoria temporal, jamás en copias ni en el navegador.

## Testing

«Hecho» significa verificado, no escrito:

```bash
scripts/task check   # Maven verify + build web + revisión del diff
```

Algora CI ejecuta pruebas del backend, compila el frontend, comprueba los
documentos y revisa la sintaxis del runner e inventaría sus capacidades. El
recorrido de navegador usa Chromium y PostgreSQL 17 reales, pero se ejecuta sin
runner en CI. El flujo independiente **Preparar distribución** comprueba el
empaquetado en cambios pertinentes; no publica releases automáticamente.
El registro de evidencias —qué se ejecutó, contra qué servicios y con qué
límites— vive en [`docs/verificacion.md`](docs/verificacion.md).

## Limitaciones honestas

- Pasar las muestras locales **no** es una aceptación del juez; el AC es manual y declarado.
- Sin JDK 7 real, el perfil Java es aproximado; C/C++ son aproximaciones documentadas, y el juez (32 bits) no es tu máquina (x86-64).
- El híbrido está activo por defecto como experimento reversible. Sus señales no están calibradas empíricamente: orientan, no certifican.
- El catálogo se amplía por importación acotada desde el sitio oficial; ningún contenido se presenta como descargado si no lo está.
- Alcance local, privado y monousuario. Un despliegue remoto exigiría autenticación, autorización y aislamiento adicionales (hito M8 del roadmap).

## Documentación

- [Registro de cambios](CHANGELOG.md) · [Distribución](docs/distribucion.md) ·
  [Avisos de terceros](docs/THIRD-PARTY-NOTICES.md)
- [Arquitectura general](ARCHITECTURE.md) · [Contratos técnicos](docs/arquitectura.md) · [Motor adaptativo](docs/learning-engine.md) ·
  [Verificación y evidencias](docs/verificacion.md)
- [Especificación](SPEC.md) · [Diseño](DESIGN.md) · [Roadmap](ROADMAP.md) ·
  [Flujo de desarrollo](docs/development-workflow.md)

## Contribuir

Algora es un proyecto personal abierto a lectura y propuestas. Para desarrollar
necesitas Git y las [herramientas para compilar desde fuentes](#instalación-desde-el-código-fuente). El flujo de trabajo (ramas desde `develop`, PRs con
CI verde, Conventional Commits) está en
[`docs/development-workflow.md`](docs/development-workflow.md); usa
`scripts/task --help` para los comandos habituales.

## Licencia

MIT — véase [`LICENSE`](LICENSE). Las fuentes Manrope y JetBrains Mono se
redistribuyen bajo SIL Open Font License 1.1 (sus textos viajan en el paquete,
en `frontend/licenses/`), y los contenidos de problemas pertenecen a
[Acepta el Reto](https://aceptaelreto.com) y sus autores. Detalle en
[`docs/THIRD-PARTY-NOTICES.md`](docs/THIRD-PARTY-NOTICES.md).
