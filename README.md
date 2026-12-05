# Algora

**Desarrollo y entregas:** instala Git y [GitHub CLI para Linux](https://cli.github.com/), ejecuta `gh auth login --hostname github.com` y comprueba `gh repo view ifonlob/Algora`. El flujo usa Bash, jq, Git worktree, Java 21, Maven Wrapper, Node 24, npm y Python 3; Docker/PostgreSQL 17 y Chromium para integración. Con OpenCode: `/implement R-107`, `/next-task`, `/review-pr` o `/fix-ci`. Desde terminal: `scripts/task start fix/r-107-proteger-plan-personal`, `scripts/task check`, `scripts/task pr --help` (ayuda general: `scripts/task --help`) y `scripts/task ci`. Consulta [el ciclo y las protecciones](docs/development-workflow.md) y [cómo preparar una distribución](docs/distribucion.md).

Cuaderno privado para practicar problemas reales de **¡Acepta el reto!** en Java, C y C++.
Abre un reto, programa con su muestra ya cargada y vuelve al mismo borrador
cuando quieras. El resultado de la práctica queda ligado a la revisión que
ejecutaste.

## Instalación y arranque

Configuración local comprobada en Linux x86-64 (Ubuntu 25.10):

- JDK 21 o 25 para Spring Boot; **OpenJDK 17** para compilar las soluciones.
- Para C y C++: GCC, G++, binutils y cabeceras de desarrollo (`build-essential` en Ubuntu/Debian).
- Node 22.12+ o 24+, npm, Python 3.10+, `curl`, Docker con Compose.
- Para ejecutar soluciones: sesión de usuario de systemd con cgroups v2, Bubblewrap
  0.11, `/usr/bin/dash` y la disposición de bibliotecas de Debian/Ubuntu
  x86-64. El proceso de ejecución arranca como usuario normal.

```bash
cp .env.example .env
python3 runner/server.py --check
./scripts/dev
```

`--check` compila y ejecuta una prueba real de cada lenguaje. **Ajustes → Compiladores locales**
muestra los perfiles que superaron esa comprobación en el arranque. Si el
JDK 17 está en otro directorio, exporta `RETOLAB_SANDBOX_JDK` para esa comprobación
y cambia el valor en `.env`. El arranque abre **http://127.0.0.1:5173**. Compose
inicia PostgreSQL y el script inicia el backend, el ejecutable local y Vite.
La primera vez se descargan las dependencias y las 22 muestras iniciales. El
reto **#595** se importa primero. El catálogo indica qué fichas están listas.

Si el ejecutor no arranca, consulta `.retolab/runner-8742.log`; podrás escribir y
guardar mientras resuelves el problema del entorno. Para incidencias del
backend, consulta `.retolab/backend-8741.log`. Los números corresponden a los
puertos elegidos en `.env`. Al pulsar `Ctrl+C` se detienen los procesos de la
aplicación. `docker compose stop db` pausa PostgreSQL y conserva el volumen.
`RETOLAB_LOAD_SAMPLES=false` pospone las descargas iniciales; puedes pedirlas
desde Ajustes.

Algora se sirve en loopback para uso personal. La base, la web y el ejecutor
están ligados a `127.0.0.1`; el modo local presupone que confías en los demás
procesos del equipo. El ejecutor trabaja sin socket Docker dentro de la caja.
Para una instalación remota se necesita una entrega aparte de autenticación,
autorización y aislamiento para usuarios no confiables.

## Flujo diario

1. En **Catálogo**, busca `595`, `#595` o por título. Los filtros se combinan y
   se conservan al volver del editor. **Para repasar** incluye los retos
   programados, aunque aún no estén vencidos. En **Ajustes** puedes
   actualizar todos los volúmenes y sus conceptos de una vez o completar un
   volumen con sus muestras. Puedes filtrar las fichas por concepto y dificultad
   aunque todavía no hayas descargado sus muestras. Las estimaciones de Algora
   se muestran como **Provisional**; una ficha nueva sin evidencia suficiente
   queda en **Sin clasificar**.
2. Lee la ficha y su muestra. Abre el enunciado original para consultar el texto
   íntegro. En **Notas** puedes conservar un enunciado personal autorizado,
   corregir el esquema o añadir una valoración propia.
3. En **Lenguaje**, Java viene seleccionado en los retos nuevos. También puedes
   elegir **C** o **C++**: cada lenguaje tiene su propio borrador y carga una
   plantilla de entrada al abrirlo por primera vez. En **Plantillas** puedes
   previsualizar y aplicar un esquema (contador, centinela, fin de archivo o
   caso único, entre otros). Ajusta el centinela al enunciado.
   Java usa `solution.java`, clase `solution` sin paquete; C y C++ usan
   `solution.c` y `solution.cpp` con `main`. El editor resalta la sintaxis de
   los tres. `Ctrl+F` busca y `Ctrl+Z` deshace dentro del editor.
4. Pulsa **Ejecutar muestras** (`Ctrl+Enter` o `⌘+Enter`). Cada archivo de entrada
   se ejecuta por separado. El diff marca la primera discrepancia, y
   **Mostrar invisibles** ayuda a distinguir espacios y finales de línea.
5. Comprueba el estado **Guardado**. En **Historial** puedes nombrar una
   alternativa, comparar con el borrador de su lenguaje y restaurar como
   revisión nueva. **Descargar** conserva exactamente el código del editor
   con su extensión; el enlace al juez abre el formulario oficial para
   enviar por tu cuenta.
6. Despliega **Tutor de práctica** y elige cuánto quieres saber.
   **Plan de práctica** permite iniciar una sesión y programar un repaso.
   Los repasos ocultan inicialmente el borrador anterior.

El comparador de Algora normaliza CRLF a LF y conserva el resto del texto. No
simula tolerancias ni comprobadores especiales. Que la salida de una muestra
coincida no concede una aceptación oficial. Si envías al juez, registra el
veredicto, su fecha y su referencia en la revisión que enviaste.
El entorno local usa `javac --release 7`, GCC en modo C17 y G++ en modo C++11
en Linux de 64 bits. [El juez](https://aceptaelreto.com/doc/faq.php#compiladores)
documenta C++11 y una plataforma de 32 bits; los entornos pueden dar resultados
distintos.

## Tutor opcional

Las pistas iniciales y la orientación basada en el plan funcionan sin IA.
Para el nivel de concepto, pseudocódigo y solución explícita, configura un
proveedor compatible con `GET /v1/models` y `POST /v1/chat/completions`, con
soporte de salida JSON estructurada. `RETOLAB_AI_URL` puede ser una URL HTTPS
terminada en `/v1` o un servicio HTTP en loopback. `RETOLAB_AI_MODEL` debe ser
el ID exacto devuelto por la instancia. Usa `RETOLAB_AI_KEY` para la clave del
servidor si se requiere, y reinicia Algora.

En **Ajustes → Tutor y privacidad**, habilita la opción y confirma cada envío.
La revisión, el extracto de ficha o del enunciado personal guardado para el
reto, las preferencias de la consulta y el objetivo del plan llegan al proveedor
configurado. Si adjuntas una ejecución, también se incluyen hasta dos entradas
y extractos de sus diagnósticos. No se envían automáticamente las notas del
cuaderno.
Para OpenAI se solicita `store=false`; la
[política del proveedor](https://developers.openai.com/api/docs/guides/your-data)
describe la retención de registros de prevención de abuso. Otros servidores
tienen sus propias reglas de retención. Algora aplica una consulta activa, un
máximo de 12 avanzadas por 24 h y límites por respuesta; el coste externo
depende del modelo y plan elegidos. El modelo de la prueba de integración fue
local, sin consumo de una API de pago.

## Respaldo y restauración

**Ajustes → Copias y datos personales** descarga un JSON privado de formato 2.
Incluye catálogo, muestras almacenadas y relaciones entre código, revisiones,
ejecuciones, veredictos declarados, pruebas, consultas y sesiones. Exporta
antes de vaciar un espacio. La restauración requiere un espacio sin datos
personales, vuelve a desactivar el envío de código al tutor y avisa a las
pestañas antiguas al intentar guardar. Las copias anteriores de RetoLab
(formato 1) se pueden restaurar; sus borradores y revisiones se conservan
como Java. El límite de importación es 32 MiB.

**Limitación comprobada:** si solo has guardado un plan en Ajustes o Plan de
práctica, la restauración puede considerar vacío el cuaderno y sustituir ese
plan. Exporta el cuaderno de destino antes de restaurar si quieres conservarlo.

Para una copia completa de PostgreSQL, también puedes usar:

```bash
umask 077
docker compose exec -T db pg_dump -U retolab -d retolab -Fc > retolab.dump
docker compose exec -T db createdb -U retolab retolab_recuperada
docker compose exec -T db pg_restore -U retolab -d retolab_recuperada --exit-on-error < retolab.dump
```

La restauración se hace en una base **nueva**. Tras comprobar el contenido,
detén la aplicación e inicia con
`RETOLAB_JDBC_URL=jdbc:postgresql://127.0.0.1:55432/retolab_recuperada` en `.env`
(ajusta el puerto si lo cambiaste). Conserva la configuración y las copias fuera
del directorio servido.

## OpenCode y skills de desarrollo

OpenCode, sus skills, sus instaladores y las herramientas auxiliares de
revisión son opcionales para desarrollar con agentes. Algora no los necesita
para arrancar, guardar o ejecutar soluciones; sus dependencias de ejecución
están en [Instalación y arranque](#instalación-y-arranque).

Desde la raíz, `opencode --version` y, si existen ambos directorios,
`find .opencode/skills .agents/skills -name SKILL.md` comprueban versión y
copias en disco. OpenCode V2 reconoce ambos árboles; para conocer el ID y
la ruta **efectivos** usa el listado por ubicación y prueba a cargar la
skill por ID. Los archivos ignorados o sin seguimiento no se copian al
clonar o crear un worktree a partir del commit.

Para reinstalar las 14 skills adicionales, conserva `skills-lock.json`
y usa el instalador fijado con `--frozen-lockfile`, previa revisión en
una ubicación de preparación autorizada. Las nueve originales se
recuperan desde su copia local revisada y `.opencode/retolab-skills.lock.json`.
Consulta [los pasos exactos y sus límites](docs/skills.md#instalación-recuperación-y-comprobación)
antes de instalar o actualizar. La instalación de skills no instala compiladores,
navegadores ni servicios de IA.

## Más información

- [Protocolo de ingeniería y selección de skills](AGENTS.md).
- [Inventario, procedencia y compatibilidad de skills](docs/skills.md).
- [Arquitectura, fuentes y decisiones](docs/arquitectura.md).
- [Pruebas reproducibles y alcance comprobado](docs/verificacion.md).
- [Estado de las entregas](PRODUCT.md).
