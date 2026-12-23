<p align="center">
  <img src="frontend/public/algora.svg" alt="Logotipo de Algora" width="112">
</p>

<h1 align="center">Algora</h1>

<p align="center">
  <strong>Un cuaderno local para practicar programación y volver sobre lo aprendido</strong><br>
  Java, C y C++ con ejecución aislada, sesiones reanudables y recomendaciones explicables.
</p>

<p align="center">
  <a href="https://github.com/ifonlob/Algora/releases/tag/v1.1.1"><img src="https://img.shields.io/github/v/release/ifonlob/Algora?style=flat-square&label=release&color=2f6fed" alt="Última release"></a>
  <a href="https://github.com/ifonlob/Algora/actions/workflows/ci.yml?query=branch%3Adevelop"><img src="https://img.shields.io/github/actions/workflow/status/ifonlob/Algora/ci.yml?branch=develop&style=flat-square&label=CI&color=2ea043" alt="CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-6b7280?style=flat-square" alt="Licencia MIT"></a>
  <img src="https://img.shields.io/badge/Java-21%20%7C%20JDK%207%20opcional-b07219?style=flat-square" alt="Java 21 y JDK 7 opcional">
  <img src="https://img.shields.io/badge/PostgreSQL-17-316192?style=flat-square" alt="PostgreSQL 17">
</p>

<p align="center">
  <a href="https://github.com/ifonlob/Algora/releases/tag/v1.1.1">Descargar v1.1.1</a> ·
  <a href="#6-arranque-local">Arranque local</a> ·
  <a href="#2-funcionalidades-principales">Funcionalidades</a> ·
  <a href="#motor-adaptativo">Motor adaptativo</a> ·
  <a href="#4-arquitectura">Arquitectura</a> ·
  <a href="docs/verificacion.md">Verificación</a> ·
  <a href="ROADMAP.md">Roadmap</a> ·
  <a href="CHANGELOG.md">Cambios</a>
</p>

---

## Índice

- [1. Resumen](#1-resumen)
- [2. Funcionalidades principales](#2-funcionalidades-principales)
- [3. Documentación académica](#3-documentación-académica)
- [4. Arquitectura](#4-arquitectura)
- [5. Requisitos previos](#5-requisitos-previos)
- [6. Arranque local](#6-arranque-local)
- [7. Calidad y pruebas](#7-calidad-y-pruebas)
- [8. CI/CD y despliegue](#8-cicd-y-despliegue)
- [9. Variables de entorno](#9-variables-de-entorno)
- [10. Verificación post-instalación](#10-verificación-post-instalación)
- [11. Enlaces útiles](#11-enlaces-útiles)
- [12. Licencia](#12-licencia)
- [13. Autor](#13-autor)

## 1. Resumen

Algora es una aplicación local y privada para practicar problemas reales de **[¡Acepta el reto!](https://aceptaelreto.com)** en Java, C y C++. Abres un reto con una muestra cuando está disponible, escribes en un borrador por lenguaje, ejecutas con perfiles locales de compatibilidad y cierras la sesión con una reflexión. Cada resultado queda ligado a la revisión exacta de código que lo produjo. El motor adaptativo combina señales de práctica y repaso para sugerir el siguiente paso.

> Capturas de v1.0.0 en una instancia desechable. Los títulos, el ejercicio, la prueba y el código son de demostración; los contadores provienen de la sesión real de Playwright. No se descargaron muestras del juez para las capturas.

<p align="center">
  <img src="docs/img/inicio.webp" alt="Inicio de Algora con el acceso a la práctica, los repasos pendientes y la actividad semanal" width="900">
</p>

## 2. Funcionalidades principales

### Práctica diaria, sin fricción

- **Catálogo ampliable** con búsqueda y filtros de concepto y dificultad. Las fichas descubiertas no necesariamente tienen una muestra disponible. Los filtros se conservan al volver del editor.
- **[Depurador local](docs/depurador.md)**. En el editor, pulsa **Depurar**, elige una prueba o escribe una entrada, marca líneas en el margen e inicia. Inspecciona la pila, expande variables y vigila expresiones como `a[i]`. Esc vuelve al editor. Esta ejecución no cuenta como intento.
- **Editor CodeMirror 6** con resaltado para Java, C y C++, plantilla automática por esquema de entrada (contador, centinela, EOF, caso único…) y plantillas manuales con previsualización. Cada lenguaje conserva **su propio borrador**.
- **Historial de revisiones**: nombra alternativas, compara, restaura como revisión nueva y descarga el código exacto.
- **Notas personales**, enunciado privado autorizado, favoritos y valoración propia sobre la estimación didáctica.

### Ejecución aislada y compatible con el juez

| Lenguaje | Perfil local | Fidelidad frente al juez |
|---|---|---|
| Java | JDK 7 real si configuras `RETOLAB_SANDBOX_JDK7` (`javac`/`java` 1.7, `-source/-target 7`); si no, OpenJDK 17 con `--release 7` | Real verificada con JDK 7 completo; aproximada (bytecode/API 7 sobre JVM moderna) sin él |
| C | GCC `-std=c17` | Aproximada: el juez no publica estándar ni versión |
| C++ | G++ `-std=c++11` | Mismo estándar publicado; entorno y compilador no necesariamente idénticos |

La compilación y la ejecución corren en un servicio separado con **Bubblewrap y cgroups v2**: sin red, con límites de CPU, memoria, procesos y salida. Cada muestra se ejecuta por separado y la comparación es exacta (normaliza CRLF a LF y conserva el resto, incluidos invisibles). El distintivo «Ejemplos superados» nunca se presenta como aceptación oficial: el **AC se declara manualmente** sobre la revisión exacta que enviaste al juez.

### Sesiones que respetan tu trabajo

- Una sola sesión activa. Si cambias de reto, eliges entre **continuar**, **cancelar** o **suspender y cambiar**.
- El cambio es **transaccional**: la pausa anterior y la apertura nueva se confirman juntas; si algo falla, no quedan sesiones huérfanas ni pierdes la anterior.
- Suspender conserva borrador y contexto **sin generar evidencia de aprendizaje**. Puedes reanudar desde Inicio, Plan, Progreso o Catálogo, incluso después de recargar.
- Los repasos ocultan tu código anterior hasta que identificas la sesión: primero recuerdas, después miras.

### Seguimiento basado en evidencias

El progreso es determinista y auditable, sin IA de por medio: ventanas de 60/30 días, observaciones recurrentes que exigen dos revisiones distintas, y niveles por habilidad que distinguen *practicado*, *autónomo* y *repasado*. Pedir pistas, tardar más o fallar un intento **no penaliza**; un fallo aislado no crea un diagnóstico permanente.

## Motor adaptativo

Cinco componentes que hoy trabajan sobre tu evidencia real. Todos son estimadores experimentales **sin calibrar empíricamente** (tarea R-607 del roadmap): Algora los muestra como hipótesis explicables, nunca como dominio certificado.

| Componente | Qué estima | Cómo lo consume Algora |
|---|---|---|
| **BKT** (Bayesian Knowledge Tracing) | Probabilidad de que domines un concepto | Señal de *necesidad*: qué conceptos conviene reforzar |
| **Elo** | Tu nivel frente a la dificultad de cada reto | Señal de *adecuación*: retos en tu zona de desarrollo |
| **FSRS-7** | Cuándo convendría repasar un reto, según valoraciones explícitas | Puede sugerir un repaso vencido sin cambiar el calendario guardado |
| **Grafo de prerrequisitos** | Qué conceptos sostienen a otros | Evidencia transferida de prerrequisitos ya trabajados |
| **Híbrido v2** (por defecto) | Ordena candidatos combinando necesidad, adecuación, urgencia, novedad, objetivo y grafo | Recomendador principal en Inicio y Plan, con el motor convencional v2 como **referencia y fallback visible** por familia |

## 3. Documentación académica

La documentación técnica completa, equivalente a una memoria de proyecto final, está en la carpeta `docs/`:

1. [01-introduccion.md](docs/01-introduccion.md) — Motivación, problemática, justificación, objetivos, público, alcance y metodología.
2. [02-descripcion.md](docs/02-descripcion.md) — Funcionalidades, requisitos, historias de usuario, reglas de negocio, casos de uso y criterios de aceptación.
3. [03-instalacion.md](docs/03-instalacion.md) — Requisitos, instalación desde release y código fuente, dependencias, configuración, primer arranque y resolución de problemas.
4. [04-guia-estilos.md](docs/04-guia-estilos.md) — Identidad, logo, colores reales, tipografía, componentes, tokens, responsive, temas y accesibilidad.
5. [05-diseno.md](docs/05-diseno.md) — Arquitectura, modelo de datos, relaciones, clases, navegación, componentes, secuencias y decisiones justificadas.
6. [06-desarrollo.md](docs/06-desarrollo.md) — Stack tecnológico, estructura, implementación frontend/backend/runner, algoritmos, integración y dificultades resueltas.
7. [07-pruebas.md](docs/07-pruebas.md) — Estrategia, matriz de trazabilidad, unitarias, integración, E2E, concurrencia, seguridad y resultados reproducibles.
8. [08-despliegue.md](docs/08-despliegue.md) — Docker, servicios, Flyway, CI/CD, distribución, releases, actualización, recuperación y verificaciones.
9. [09-manual-usuario.md](docs/09-manual-usuario.md) — Guía paso a paso de todas las funcionalidades disponibles con capturas reales.
10. [10-conclusiones.md](docs/10-conclusiones.md) — Objetivos alcanzados, resultados, limitaciones y mejoras futuras.

Anexos en [`docs/anexos/`](docs/anexos/): arquitectura, modelo entidad-relación, API REST, seguridad del sandbox, copias, CI/CD, bibliografía y el anexo exhaustivo del motor adaptativo (BKT, Elo, FSRS-7, grafo e híbrido).

## 4. Arquitectura

```mermaid
flowchart LR
  U((Usuario)) --> SPA["React · CodeMirror 6"]
  SPA -->|"/api/v1 · loopback"| API["Spring Boot 3.5 · Java 21 · JDBC y Flyway"]
  API --> PG[(PostgreSQL 17)]
  API -->|CodeRunner| RUN["Runner Python · Bubblewrap y cgroups v2"]
  RUN --> TC["JDK 7 o 17 · GCC · G++ · sin red"]
  API -->|"AIProvider · con consentimiento"| IA["Proveedor IA opcional"]
```

Stack principal:

1. Backend: Spring Boot 3.5 + Java 21 + JDBC (sin JPA) + Flyway.
2. Frontend: React 19 + TypeScript + Vite 8 + CodeMirror 6.
3. Datos: PostgreSQL 17 (Docker Compose).
4. Ejecución: Python 3, Bubblewrap, cgroups v2, systemd de usuario.

Backend modular (catálogo, práctica, tutor y aprendizaje separados por contratos pequeños), persistencia PostgreSQL con **migraciones Flyway versionadas** y copias privadas restaurables. En la release, Spring sirve también la web compilada; desde fuentes, Vite sirve la web y reenvía `/api` al backend local.

## 5. Requisitos previos

### Desarrollo local

1. JDK 21+ (para desarrollar y para el tarball nativo; el ZIP instala Java en la VM).
2. Git, `curl`, `unzip`.
3. Node.js 22.12 o posterior de la serie 22 (o 24+) y npm.
4. Python 3.10+ para el runner.
5. Docker con Compose y acceso a la imagen de PostgreSQL 17.

### Para ejecutar soluciones

Usuario sin privilegios con sesión de systemd y cgroups v2, Bubblewrap, `/usr/bin/dash` y las bibliotecas de Debian/Ubuntu x86-64. Para Java, OpenJDK 17 o un JDK 7 completo configurado; para C/C++, GCC, G++, binutils y cabeceras (`build-essential` en Debian/Ubuntu).

La depuración requiere además GDB con Python para C/C++ o el JDK 17 completo con JDI para Java, incluso si las ejecuciones normales usan JDK 7. Las sondas de cada motor se ejecutan dentro de la caja al iniciar el runner.

## 6. Arranque local

### Algora 1.1.1

La [PR #126](https://github.com/ifonlob/Algora/pull/126) corrige reintentos de
declaraciones oficiales, cierres en pausa, orígenes locales y cambios de proveedor.
La [PR #130](https://github.com/ifonlob/Algora/pull/130) hace la actualización del ZIP
recuperable sin arrancar nunca la versión anterior sobre un esquema nuevo.
Guarda una copia antes de actualizar y revisa la limitación de reexportación de V19.
Consulta la [matriz de compatibilidad y migración](docs/distribucion.md)
para instalar el ZIP en Ubuntu 24.04 LTS x64 con KVM o el tarball nativo en Ubuntu 25.10 x64. Son las únicas combinaciones soportadas.

### Tarball nativo en Ubuntu 25.10 x64

Descarga `algora-1.1.1.tar.gz` y `SHA256SUMS` de la
[release oficial](https://github.com/ifonlob/Algora/releases/tag/v1.1.1).
En el directorio de descarga, verifica y extrae el paquete. No necesitas Node
ni Maven para arrancarlo.

```bash
grep '  algora-1.1.1.tar.gz$' SHA256SUMS | sha256sum -c -
mkdir instalacion && tar -xzf algora-1.1.1.tar.gz -C instalacion
cd instalacion/algora-1.1.1
sha256sum -c SHA256SUMS
install -m 600 .env.example .env
```

Edita `.env` y cambia `RETOLAB_DB_PASSWORD` antes del primer arranque. Si ya
tienes otra instalación, elige un `COMPOSE_PROJECT_NAME` nuevo **y puertos
libres** antes de iniciar: por defecto Compose puede reutilizar la base `retolab`.

```bash
./scripts/start-release.sh
```

Abre **http://127.0.0.1:8741** (puerto por defecto).

### Desde el código fuente

```bash
git clone --branch v1.1.1 https://github.com/ifonlob/Algora.git
cd Algora
install -m 600 .env.example .env
./scripts/dev
```

Abre **http://127.0.0.1:5173** (puerto por defecto de Vite). La primera vez se
descargan las dependencias y, si están disponibles, las muestras de las fichas
iniciales. Usa `develop` en lugar de la etiqueta si quieres contribuir.

## 7. Calidad y pruebas

«Hecho» significa verificado, no escrito:

```bash
scripts/task check   # Maven verify + build web + revisión del diff
```

Algora CI ejecuta pruebas del backend, compila el frontend, comprueba los
documentos y revisa la sintaxis del runner e inventaría sus capacidades. El
recorrido de navegador usa Chromium y PostgreSQL 17 reales, pero se ejecuta sin
runner en CI. El registro de evidencias —qué se ejecutó, contra qué servicios y
con qué límites— vive en [`docs/verificacion.md`](docs/verificacion.md).

## 8. CI/CD y despliegue

- **Algora CI** (`.github/workflows/ci.yml`): cinco jobs (backend, frontend,
  documentación y seguridad, runner estático, integración PostgreSQL+Playwright)
  más un CI Gate que exige el éxito de todos.
- **Preparar distribución** (`.github/workflows/release.yml`): empaquetado con
  SemVer, checksums SHA-256, artefacto conservado siete días. No crea etiquetas
  ni publicaciones ni despliega automáticamente.
- **Capacidad del runner** (`.github/workflows/runner.yml`): manual, exige el
  sandbox efectivo.

## 9. Variables de entorno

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

## 10. Verificación post-instalación

- [ ] `http://127.0.0.1:8741` responde (release) o `5173` (desarrollo).
- [ ] El catálogo lista fichas y los filtros se aplican.
- [ ] Ajustes → Compiladores locales muestra los perfiles disponibles.
- [ ] Se puede crear un borrador, ejecutar una muestra y ver el resultado.
- [ ] Los registros rotativos se escriben en `.retolab/`.

## 11. Enlaces útiles

- [Release v1.1.1](https://github.com/ifonlob/Algora/releases/tag/v1.1.1)
- [¡Acepta el reto! (fuente de problemas)](https://aceptaelreto.com)
- [Documentación académica](docs/README.md)
- [Roadmap](ROADMAP.md)
- [Registro de cambios](CHANGELOG.md)

## 12. Licencia

MIT — véase [`LICENSE`](LICENSE). Las fuentes Manrope y JetBrains Mono se
redistribuyen bajo SIL Open Font License 1.1 (sus textos viajan en el paquete,
en `frontend/licenses/`), y los contenidos de problemas pertenecen a
[Acepta el Reto](https://aceptaelreto.com) y sus autores. Detalle en
[`docs/THIRD-PARTY-NOTICES.md`](docs/THIRD-PARTY-NOTICES.md).

## 13. Autor

Algora es un proyecto personal abierto a lectura y propuestas. El flujo de
trabajo (ramas desde `develop`, PRs con CI verde, Conventional Commits) está en
[`docs/development-workflow.md`](docs/development-workflow.md); usa
`scripts/task --help` para los comandos habituales.
