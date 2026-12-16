# Algora

**Versión 1.0.0** — véase el [registro de cambios](CHANGELOG.md).

Cuaderno privado para practicar problemas reales de **¡Acepta el reto!** en Java, C y C++.
Abre un reto, programa con su muestra ya cargada y vuelve al mismo borrador
cuando quieras. El resultado de la práctica queda ligado a la revisión que
ejecutaste.

[Arranque desde fuentes](#instalación-y-arranque) ·
[Despliegue local con paquete](#despliegue-local-con-el-paquete-compilado) ·
[Funciones](#mapa-de-funciones) ·
[Configurar el tutor](#tutor-opcional) ·
[Copias y recuperación](#respaldo-y-restauración)

## Instalación y arranque

Configuración local comprobada en Linux x86-64 (Ubuntu 25.10):

- JDK 21 o 25 para Spring Boot; **OpenJDK 17** para compilar las soluciones.
- Para C y C++: GCC, G++, binutils y cabeceras de desarrollo (`build-essential` en Ubuntu/Debian).
- Node 22.12+ o 24+, npm, Python 3.10+, `curl`, Docker con Compose.
- Para ejecutar soluciones: sesión de usuario de systemd con cgroups v2, Bubblewrap
  0.11, `/usr/bin/dash` y la disposición de bibliotecas de Debian/Ubuntu
  x86-64. El proceso de ejecución arranca como usuario normal.

```bash
git clone --branch develop https://github.com/ifonlob/Algora.git
cd Algora
test -f .env || install -m 600 .env.example .env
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

Si el ejecutor no arranca, consulta `.retolab/runner-8742-rotativo.log`; podrás escribir y
guardar mientras resuelves el problema del entorno. Para incidencias del
backend, consulta `.retolab/backend-8741-rotativo.log`. Los números corresponden a los
puertos elegidos en `.env`. Los archivos rotan automáticamente. Los registros
de versiones anteriores quedan aparte y no se incorporan a la rotación. Si Algora se
reinicia durante una ejecución, la revisión se conserva y puedes volver a
ejecutarla desde la práctica. Al pulsar `Ctrl+C` se detienen los procesos de la
aplicación. `docker compose stop db` pausa PostgreSQL y conserva el volumen.
`RETOLAB_LOAD_SAMPLES=false` pospone las descargas iniciales; puedes pedirlas
desde Ajustes.

Algora se sirve en loopback para uso personal. La base, la web y el ejecutor
están ligados a `127.0.0.1`; el modo local presupone que confías en los demás
procesos del equipo. El ejecutor trabaja sin socket Docker dentro de la caja.
Para una instalación remota se necesita una entrega aparte de autenticación,
autorización y aislamiento para usuarios no confiables.

## Despliegue local con el paquete compilado

Para usar Algora sin Vite, Node ni Maven durante el arranque, prepara el
paquete desde un checkout limpio de la versión elegida:

```bash
./scripts/prepare-release.sh 1.2.0-rc.1 "$PWD/entrega-rc1"
cd entrega-rc1
sha256sum -c SHA256SUMS
tar -xzf algora-1.2.0-rc.1.tar.gz
cd algora-1.2.0-rc.1
sha256sum -c SHA256SUMS
install -m 600 .env.example .env
```

La versión es un ejemplo y el directorio de salida debe ser nuevo. Si ya tienes
un paquete preparado, empieza por verificar `SHA256SUMS`. Edita `.env` antes
del primer arranque: elige una contraseña de PostgreSQL y, si convive con otra
instalación, fija un `COMPOSE_PROJECT_NAME` distinto y puertos de base, API y
ejecutor exclusivos. Para arrancar solo necesitas Java 21+, Python, Docker
con Compose y, para ejecutar soluciones, los componentes del sandbox indicados
arriba.

```bash
./scripts/start-release.sh
```

Abre **http://127.0.0.1:8741**, o el `RETOLAB_API_PORT` que hayas elegido.
`Ctrl+C` detiene Algora; `docker compose stop db` pausa PostgreSQL conservando
su volumen. Antes de actualizar, exporta una copia privada y conserva `.env`
por separado. Consulta la [guía de distribución](docs/distribucion.md) para
verificar el paquete, aislar instalaciones y recuperar una actualización.
El despliegue actual es local y monousuario.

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

### Mapa de funciones

| Dónde | Qué puedes hacer |
|---|---|
| **Inicio** | Retomar el último reto, abrir repasos pendientes y consultar recomendaciones razonadas y actividad semanal. |
| **Catálogo** | Buscar por ID o título y combinar volumen, concepto, dificultad y estado de trabajo. Filtrar favoritos o retos para repasar. El listado de un reto y sus muestras importadas son cosas distintas. |
| **Ajustes → Importación** | Completar la selección inicial, actualizar el índice de volúmenes y conceptos, importar una ficha o un volumen, revisar incidencias y crear una ficha personal sin descargar contenido. |
| **Cuaderno** | Leer la ficha o abrir el enunciado original; elegir Java, C o C++; editar con resaltado, plantillas y guardado por lenguaje. En **Notas**, marcar favoritos, cambiar el estado, registrar observaciones, guardar un enunciado personal autorizado o revisar la clasificación didáctica. |
| **Resultados e historial** | Ejecutar muestras y pruebas personales, cancelar una ejecución activa, inspeccionar diagnósticos y diferencias, y consultar el perfil aplicado. Una prueba sin salida esperada solo muestra lo que produjo el programa. Guarda revisiones, compáralas, restaura una como revisión nueva o descarga el código. Registra el veredicto oficial manualmente con fecha y referencia. |
| **Plan de práctica** | Fijar objetivo, conceptos, tiempo e intervalos; iniciar una sesión, reflexionar al terminar, declarar autonomía y programar un repaso. Consultar rutas por tema y sesiones recientes. |
| **Progreso** | Consultar la actividad, las habilidades con evidencia y las observaciones recurrentes. Las recomendaciones y el seguimiento funcionan por reglas sin IA; la falta de evidencia no equivale a un fallo. |
| **Ajustes** | Cambiar tema, tamaño del editor y modo sin pistas; revisar compiladores, configurar el tutor y exportar, restaurar o borrar datos personales. |

El comparador de Algora normaliza CRLF a LF y conserva el resto del texto. No
simula tolerancias ni comprobadores especiales. Que la salida de una muestra
coincida no concede una aceptación oficial. Si envías al juez, registra el
veredicto, su fecha y su referencia en la revisión que enviaste.
El entorno local usa, si configuras `RETOLAB_SANDBOX_JDK7` con un JDK 7 real
(p. ej. Azul Zulu 7.0.352 con su SHA-256 verificado, montado en solo lectura
dentro de la caja), `javac`/`java` 1.7 reales con `-source/-target 7`; sin él,
OpenJDK 17 con `javac --release 7` (misma sintaxis/API/bytecode 7, pero JVM y
compilador modernos). GCC compila C como C17 y G++ como C++11
(`-std=c++11`, como publica el juez) en Linux de 64 bits.
[El juez](https://aceptaelreto.com/doc/faq.php#compiladores) documenta OpenJDK
1.7, GCC sin versión publicada y una plataforma Intel de 32 bits: las
condiciones de C y la memoria/arquitectura siguen siendo aproximadas y los
resultados pueden diferir. Ajustes muestra esa distinción por lenguaje.

## Tutor opcional

Abre **Tutor de práctica** en un reto. Puedes pedir una pista, explicar un
error, revisar el enfoque, buscar un caso límite o comparar alternativas.
Los niveles **1 (pregunta breve)** y **2 (caso pequeño)**, y la recomendación de
qué practicar después, funcionan sin IA. Los niveles **3 (concepto)**,
**4 (pseudocódigo o cambio localizado)** y **5 (solución completa)** usan el
proveedor. El nivel 5 exige una confirmación adicional. Las consultas quedan
asociadas a la revisión analizada y se pueden cancelar mientras están activas.
Revisa el diff antes de aplicar una propuesta: el editor debe conservar el
mismo código y lenguaje de la revisión.

### Añadir una clave desde Ajustes

1. Obtén tu clave en [NVIDIA API Catalog](https://build.nvidia.com/) y copia
   el identificador de un modelo de Chat Completions que admita salida JSON
   estructurada. Usa el ID exacto de su ejemplo de API, no el nombre visible.
2. En **Ajustes → Tutor y privacidad**, selecciona **NVIDIA API Catalog**.
   Introduce el ID y tu clave; pulsa **Guardar proveedor temporal**.
   Para usar una clave del proveedor de la instalación, selecciona
   **Proveedor configurado en el servidor**. La dirección se muestra antes
   de guardar y se controla mediante `RETOLAB_AI_URL`.
3. Activa **Permitir solicitudes al proveedor después de confirmarlas**.
   Abre un reto de prueba, elige nivel 3, comprueba el destino mostrado y
   confirma el envío. El guardado de la clave no comprueba el modelo ni
   envía consultas; esa comprobación ocurre al usar el tutor.

La clave introducida en pantalla se guarda en memoria del backend, no en el
navegador ni en las copias. **Quitar proveedor temporal** recupera la
configuración de arranque; reiniciar el backend tiene el mismo efecto. El
cambio de proveedor, clave o modelo invalida los consentimientos anteriores.
Si el proveedor rechaza la consulta, revisa la clave, el ID, la cuota y la
compatibilidad del modelo con `response_format: json_schema`.

### Configuración persistente en `.env`

Desde el directorio de instalación, edita el `.env` local:

```dotenv
RETOLAB_AI_URL=https://integrate.api.nvidia.com/v1
RETOLAB_AI_MODEL='identificador-exacto-del-modelo'
RETOLAB_AI_KEY='tu-clave-api'
```

Reinicia con `./scripts/dev` o `./scripts/start-release.sh`, según tu instalación.
Para otro proveedor, cambia la URL y el ID. Se admite una base HTTPS con
ruta `/v1` (por ejemplo, `https://api.openai.com/v1`) o HTTP en `localhost` o
`127.0.0.1` para un proveedor local. El servicio debe implementar
`GET /v1/models` y `POST /v1/chat/completions` con salida JSON estructurada.
Los proveedores remotos necesitan una clave; los locales pueden funcionar sin
ella. No uses `.env.example` para guardar credenciales. Para desactivar la
configuración de arranque, deja vacío `RETOLAB_AI_MODEL` y reinicia.

### Qué datos se envían

Algora pide confirmación en cada consulta avanzada y muestra el destino.
La revisión, el contexto público disponible para la versión del reto y las
preferencias escritas para esa consulta llegan al proveedor configurado.
El contexto público puede incluir un extracto de una muestra.
Si adjuntas una ejecución, también se incluyen hasta dos entradas
y extractos de sus diagnósticos. Si cambias la revisión o la ejecución
seleccionada, debes volver a confirmar. Las notas, el enunciado privado y
el objetivo del plan se conservan en el cuaderno.
La cuota, coste y retención del servicio externo dependen del proveedor y del
modelo. Algora admite una consulta avanzada activa y hasta 12 en 24 horas.

## Respaldo y restauración

**Ajustes → Copias y datos personales** descarga un JSON privado de formato 2.
Incluye catálogo, muestras almacenadas y relaciones entre código, revisiones,
ejecuciones, veredictos declarados, pruebas, consultas y sesiones. Exporta
antes de vaciar un espacio. La restauración requiere un espacio sin datos
personales, vuelve a desactivar el envío de código al tutor y avisa a las
pestañas antiguas al intentar guardar. Las copias anteriores de RetoLab
(formato 1) se pueden restaurar; sus borradores y revisiones se conservan
como Java. El límite de importación es 32 MiB.

Un plan personalizado también cuenta como dato personal aunque aún no hayas
abierto un reto. Si quieres conservarlo, exporta el cuaderno de destino antes
de vaciarlo.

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

Para contribuir necesitas Git y [GitHub CLI para Linux](https://cli.github.com/).
Autentícate con `gh auth login --hostname github.com` y comprueba
`gh repo view ifonlob/Algora`. El flujo usa Bash, jq, Git worktree, Java 21,
Maven Wrapper, Node 24, npm y Python 3; Docker/PostgreSQL 17 y Chromium para
integración. Usa `scripts/task --help`, `scripts/task check` y `scripts/task ci`.
Consulta [el ciclo y las protecciones](docs/development-workflow.md) para crear
ramas, comprobar cambios y preparar un PR.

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

- [Flujo de trabajo de ingeniería](docs/development-workflow.md) e [inventario de skills](docs/skills.md).
- [Inventario, procedencia y compatibilidad de skills](docs/skills.md).
- [Arquitectura, fuentes y decisiones](docs/arquitectura.md).
- [Pruebas reproducibles y alcance comprobado](docs/verificacion.md).
- [Estado de las entregas](PRODUCT.md).
