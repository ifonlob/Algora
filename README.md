<p align="center">
  <img src="frontend/public/algora.svg" alt="Logotipo de Algora" width="112">
</p>

<h1 align="center">Algora</h1>

<p align="center">
  <strong>Tu cuaderno adaptativo para dominar Acepta el Reto</strong><br>
  Práctica deliberada en Java, C y C++ con ejecución aislada local, sesiones que recuerdan dónde ibas
  y un recomendador que aprende de tu evidencia — no de tus clics.
</p>

<p align="center">
  <a href="https://github.com/ifonlob/Algora/releases/tag/v1.0.0"><img src="https://img.shields.io/github/v/release/ifonlob/Algora?style=flat-square&label=release&color=2f6fed" alt="Última release"></a>
  <a href="https://github.com/ifonlob/Algora/actions/workflows/ci.yml?query=branch%3Adevelop"><img src="https://img.shields.io/github/actions/workflow/status/ifonlob/Algora/ci.yml?branch=develop&style=flat-square&label=CI&color=2ea043" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-6b7280?style=flat-square" alt="Licencia MIT"></a>
  <img src="https://img.shields.io/badge/Java-21%20%7C%20JDK%207%20real%20opcional-b07219?style=flat-square" alt="Java 21 y JDK 7 opcional">
  <img src="https://img.shields.io/badge/PostgreSQL-17-316192?style=flat-square" alt="PostgreSQL 17">
</p>

<p align="center">
  <a href="#instalación-desde-la-release-v100">Descargar v1.0.0</a> ·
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
con su muestra cargada, programas contra un borrador que nunca se pierde, ejecutas
en una caja aislada con perfiles fieles al juez y cierras la sesión con una
reflexión. Cada resultado queda ligado a la revisión exacta de código que lo
produjo, y un motor adaptativo convierte esa evidencia —enlaces superados,
autonomía declarada, repasos— en la próxima recomendación.

> Las capturas de este README proceden de una instancia desechable con datos
> sintéticos de demostración (base vacía, un reto «¡Hola mundo!» resuelto en
> sesión). No contienen datos personales ni soluciones privadas.

<p align="center">
  <img src="docs/img/inicio.webp" alt="Pantalla de Inicio de Algora con la recomendación del día y la actividad semanal" width="900">
</p>

## Funcionalidades

### Práctica diaria, sin fricción

- **Catálogo completo** con búsqueda por ID, título, volumen, concepto y dificultad; filtros que se conservan al volver del editor.
- **Editor CodeMirror 6** con resaltado para Java, C y C++, plantilla automática por esquema de entrada (contador, centinela, EOF, caso único…) y plantillas manuales con previsualización. Cada lenguaje conserva **su propio borrador**.
- **Historial de revisiones**: nombra alternativas, compara, restaura como revisión nueva y descarga el código exacto.
- **Notas personales**, enunciado privado autorizado, favoritos y valoración propia sobre la estimación didáctica.

### Ejecución aislada y compatible con el juez

| Lenguaje | Perfil local | Fidelidad frente al juez |
|---|---|---|
| Java | JDK 7 real si configuras `RETOLAB_SANDBOX_JDK7` (`javac`/`java` 1.7, `-source/-target 7`); si no, OpenJDK 17 con `--release 7` | Real verificada con JDK 7 completo; aproximada (bytecode/API 7 sobre JVM moderna) sin él |
| C | GCC `-std=c17` | Aproximada: el juez no publica estándar ni versión |
| C++ | G++ `-std=c++11` | Como publica el juez |

La compilación y la ejecución corren en un servicio separado con
**Bubblewrap y cgroups v2**: sin red, con límites de CPU, memoria, procesos y
salida. Cada muestra se ejecuta por separado y la comparación es exacta
(normaliza CRLF a LF y conserva el resto, incluidos invisibles). El distintivo
«Ejemplos superados» nunca se presenta como aceptación oficial: el **AC se
declara manualmente** sobre la revisión exacta que enviaste al juez.

### Sesiones que respetan tu trabajo

- Una sola sesión activa. Si cambias de reto, eliges entre **continuar**, **cancelar** o **suspender y cambiar**.
- El cambio es **transaccional**: la pausa anterior y la apertura nueva se confirman juntas; si algo falla, no quedan sesiones huérfanas ni pierdes la anterior.
- Suspender conserva borrador y contexto **sin fabricar aprendizaje**. Puedes reanudar desde Inicio, Plan, Progreso o Catálogo, tras recargar o desde otra pestaña (la perdedora recibe un error claro, nunca un 409 en bucle).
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
| **FSRS-7** | Cuándo toca repasar cada reto | Urgencia de repaso y fechas programadas |
| **Grafo de prerrequisitos** | Qué conceptos sostienen a otros | Evidencia transferida de prerrequisitos ya trabajados |
| **Híbrido v2** (por defecto) | Ordena candidatos combinando necesidad, adecuación, urgencia, novedad, objetivo y grafo | Recomendador principal en Inicio y Plan, con el motor convencional v2 como **referencia y fallback visible** por familia |

Cada foto de recomendación mostrada se **captura como una decisión inmutable**
(id derivada del contenido). Elegirla vincula la sesión real a esa decisión;
reintentar la misma elección conserva el vínculo, y una elección nueva genera
una decisión nueva sin sobrescribir el historial. Una comparativa en sombra
permite auditar al híbrido antes de creerle, y la evaluación temporal separa
grabación, factores y desenlace para medirlo sin contaminación.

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

<p align="center">
  <img src="docs/img/editor.webp" alt="Editor de Algora con el reto 116, código Java guardado y botón de ejecutar muestras" width="900">
</p>

<p align="center">
  <img src="docs/img/plan.webp" alt="Plan de práctica de Algora con la sesión abierta y las sesiones suspendidas" width="900">
</p>

<p align="center">
  <img src="docs/img/progreso.webp" alt="Progreso de Algora con habilidades basadas en evidencia y observaciones recientes" width="900">
</p>

## Arquitectura

```mermaid
flowchart LR
  U((Usuario)) --> SPA[React + Vite<br/>CodeMirror 6]
  SPA -->|"/api/v1 · loopback"| API[Spring Boot 3.5 · Java 21<br/>JDBC + Flyway]
  API --> PG[(PostgreSQL 17)]
  API -->|CodeRunner| RUN[Runner Python<br/>Bubblewrap + cgroups v2]
  RUN --> TC["javac/java 7 · gcc · g++<br/>aislados, sin red"]
  API -->|AIProvider · solo con consentimiento| IA((Proveedor IA opcional))
```

Backend modular (catálogo, práctica, tutor y aprendizaje separados por contratos
pequeños), persistencia PostgreSQL con **migraciones Flyway versionadas** y
copias privadas restaurables. Los tests de integración usan PostgreSQL 17 real:
un doble de HTTP prueba contratos, pero no sustituye a la compilación real.

## Stack tecnológico

| Capa | Tecnología |
|---|---|
| Frontend | React 19, TypeScript, Vite 8, CodeMirror 6 |
| Backend | Spring Boot 3.5, Java 21, JDBC (sin JPA), Flyway |
| Datos | PostgreSQL 17 (Docker Compose) |
| Ejecución | Python 3, Bubblewrap, cgroups v2, systemd de usuario |
| Perfiles | JDK 7 real opcional · OpenJDK 17 (`--release 7`) · GCC C17 · G++ C++11 |
| E2E | Playwright + Chromium real contra servicios reales |

## Instalación

Requisitos: Linux x86-64 con JDK 21+, Python 3.10+, Docker con Compose y, para
ejecutar soluciones, sesión systemd con cgroups v2, Bubblewrap, `/usr/bin/dash`
y OpenJDK 17. Algora escucha solo en loopback: es una herramienta personal,
no un servicio multiusuario.

### Instalación desde la release v1.0.0

El paquete compilado no necesita Node ni Maven en el arranque:

```bash
sha256sum -c SHA256SUMS
mkdir instalacion && tar -xzf algora-1.0.0.tar.gz -C instalacion
cd instalacion/algora-1.0.0
sha256sum -c SHA256SUMS
install -m 600 .env.example .env   # elige tu contraseña de PostgreSQL antes de arrancar
./scripts/start-release.sh
```

Abre **http://127.0.0.1:8741**. Si quieres el perfil Java 7 real, descomenta
`RETOLAB_SANDBOX_JDK7` en tu `.env` apuntando a un JDK 7 completo: el arranque
lo transmitirá al runner y **Ajustes → Compiladores locales** mostrará el
perfil verificado. Antes de actualizar, exporta la copia privada del cuaderno
desde Ajustes y conserva tu `.env` aparte. Detalle completo en
[`docs/distribucion.md`](docs/distribucion.md).

### Instalación desde el código fuente

```bash
git clone --branch develop https://github.com/ifonlob/Algora.git
cd Algora
test -f .env || install -m 600 .env.example .env
python3 runner/server.py --check   # compila y ejecuta una prueba real por lenguaje
./scripts/dev
```

Abre **http://127.0.0.1:5173**. La primera vez se descargan dependencias y las
22 muestras iniciales. `Ctrl+C` detiene la aplicación;
`docker compose stop db` pausa PostgreSQL conservando el volumen.

### Configuración esencial (`.env`)

| Variable | Para qué |
|---|---|
| `RETOLAB_DB_PASSWORD` | Contraseña de PostgreSQL en instalación nueva |
| `RETOLAB_DB_PORT` / `RETOLAB_API_PORT` / `RETOLAB_RUNNER_PORT` | Puertos si conviven varias instalaciones |
| `COMPOSE_PROJECT_NAME` | Aísla instalaciones paralelas (proyecto/volumen propios) |
| `RETOLAB_SANDBOX_JDK7` | Ruta a un JDK 7 real completo (perfil Java verificado) |
| `RETOLAB_LOAD_SAMPLES=false` | Pospone la descarga de muestras iniciales |
| `RETOLAB_AI_URL` / `RETOLAB_AI_MODEL` / `RETOLAB_AI_KEY` | Proveedor IA servidor (opcional; por pantalla es temporal) |

Principales incidencias: si el ejecutor no arranca, el editor sigue funcionando
y el detalle está en `.retolab/runner-<puerto>-rotativo.log`; el backend rota el
suyo en `.retolab/backend-<puerto>-rotativo.log`.

## Seguridad y privacidad

- **Aislamiento o nada**: si Bubblewrap/cgroups no están disponibles, la ejecución se rechaza con diagnóstico de infraestructura. Nunca hay ejecución directa insegura.
- **Loopback por diseño**: base, web y ejecutor ligados a `127.0.0.1`, sin socket de Docker dentro de la caja de ejecución.
- **Copias privadas**: el JSON del cuaderno excluye secretos, exige espacio vacío y destino sin datos personales para restaurar, desactiva el permiso remoto del tutor y protege frente a pestañas antiguas. Compatibilidad con copias heredadas de formato 1.
- **Consentimiento por consulta** antes de enviar código o contexto a un proveedor IA; claves solo en el servidor o en memoria temporal, jamás en copias ni en el navegador.

## Testing

«Hecho» significa verificado, no escrito:

```bash
scripts/task check   # Maven verify + build web + revisión del diff
```

La CI ejecuta backend, frontend, PostgreSQL 17 + Playwright con Chromium real,
perfiles del runner y el propio empaquetado de distribución (con caché fría de
la descarga de Maven desde el archivo oficial de Apache, SHA-256 verificado).
El registro de evidencias —qué se ejecutó, contra qué servicios y con qué
límites— vive en [`docs/verificacion.md`](docs/verificacion.md).

## Limitaciones honestas

- Pasar las muestras locales **no** es una aceptación del juez; el AC es manual y declarado.
- Sin JDK 7 real, el perfil Java es aproximado; C/C++ son aproximaciones documentadas, y el juez (32 bits) no es tu máquina (x86-64).
- BKT, Elo, FSRS y el híbrido son estimadores en sombra sin calibrar: orientan, no certifican.
- El catálogo se amplía por importación acotada desde el sitio oficial; ningún contenido se presenta como descargado si no lo está.
- Alcance local, privado y monousuario. Un despliegue remoto exigiría autenticación, autorización y aislamiento adicionales (hito M8 del roadmap).

## Documentación

- [Registro de cambios](CHANGELOG.md) · [Distribución](docs/distribucion.md) ·
  [Avisos de terceros](docs/THIRD-PARTY-NOTICES.md)
- [Arquitectura](docs/arquitectura.md) · [Motor adaptativo](docs/learning-engine.md) ·
  [Verificación y evidencias](docs/verificacion.md)
- [Especificación](SPEC.md) · [Diseño](DESIGN.md) · [Roadmap](ROADMAP.md) ·
  [Flujo de desarrollo](docs/development-workflow.md)

## Contribuir

Algora es un proyecto personal abierto a lectura y propuestas. Para desarrollar
necesitas Git, [GitHub CLI](https://cli.github.com/) autenticado y el toolchain
de «desde el código fuente». El flujo de trabajo (ramas desde `develop`, PRs con
CI verde, Conventional Commits) está en
[`docs/development-workflow.md`](docs/development-workflow.md); usa
`scripts/task --help` para los comandos habituales.

## Licencia

MIT — véase [`LICENSE`](LICENSE). Las fuentes Manrope y JetBrains Mono se
redistribuyen bajo SIL Open Font License 1.1 (sus textos viajan en el paquete,
en `frontend/licenses/`), y los contenidos de problemas pertenecen a
[Acepta el Reto](https://aceptaelreto.com) y sus autores. Detalle en
[`docs/THIRD-PARTY-NOTICES.md`](docs/THIRD-PARTY-NOTICES.md).
