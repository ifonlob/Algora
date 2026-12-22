# Depuración interactiva local · #102

M3/M7, F-004/F-008/F-010, NF-002/004/005, E2E-02/04/10, INV-01–05,
09, 12 y 13. Nivel 4. Base `1d1af5d`. El cuaderno es local y monousuario.
La sesión es efímera: inspecciona una copia de lenguaje, fuente y entrada,
sin guardar intentos, decidir corrección, alimentar al tutor ni alterar el progreso.

## Fronteras y amenazas (antes de implementar)

Se confía en el kernel y herramientas del equipo actualizado, el servicio de
usuario de systemd y Algora. No se confía en el navegador, fuente, símbolos,
datos, compilado, salidas ni mensajes procedentes de la caja. Un administrador
o proceso hostil con acceso a la memoria de la misma cuenta del SO queda
fuera del modelo. No habilita servicio remoto o cuentas compartidas.

| Riesgo | Control y prueba exigidos |
|---|---|
| Lectura o control cruzado, CSRF, reproducción | Loopback, cabecera de la aplicación, credencial privada backend→runner; capacidad aleatoria por sesión en memoria, nunca en URL ni logs; comprobar propietario, secuencia y estado bajo bloqueo. Segunda pestaña sin capacidad no lee ni controla. |
| Acceso al equipo, otras soluciones, secretos o red | Compilador, adaptador y programa en **una unidad nueva por sesión**, con el mismo Sandbox, sin capacidades, namespaces privados incluidos PID y red, entorno vacío reconstruido, raíz de solo lectura y tmpfs acotados. Solo herramientas de confianza y entrada propia. Nunca montar proyecto, socket Docker ni usar attach al host. Fallar cerrado. |
| Inyección por nombres, datos, expresiones, auto-load o salida | Sin consola, rutas, flags, PID ni comandos de depurador del cliente. Auto-load e inicialización local desactivados. Inspección estructural sin getters, llamadas, escrituras, `toString` del alumno ni pretty printers externos. Evaluar solo una gramática pura y acotada sobre datos copiados. Separar stdout/stderr del protocolo. Limitar tamaño, profundidad y cardinalidad; renderizar texto. |
| Bucle, salida masiva, agotamiento, inanición | Cupo de depuración separado de ejecución y semántica; rechazo 429 sin cola. Mantener cuotas cgroup (1 CPU, 384 MiB, sin swap, 48 tareas), límites de fichero y 64 KiB de E/S. Plazos separados de arranque, ejecución, inactividad y vida de la unidad. |
| Pérdida de conexión, caída o cancelación en carrera | Renovación por consulta, expiración sin cliente, cancelación fuera del hilo de comandos, cierre de grupo y temporales; RuntimeMaxSec independiente del supervisor y recuperación por prefijo del puerto en reinicio. Comprobar descendientes y cupos tras cancelar, expirar y matar el servicio desechable. |
| Pasos obsoletos o engañosos | Una transición por versión. Descartar respuesta de otra sesión, documento o versión. Líneas desde 1 del fichero original, sin instrumentación. No presentar marcos externos como líneas del alumno. Diferenciar fin, excepción, error de compilación, indisponibilidad y límites. |

## Elección

[GDB/MI](https://sourceware.org/gdb/current/onlinedocs/gdb.html/GDB_002fMI.html)
ofrece eventos asíncronos y objetos variables, pero requiere interpretar un
segundo lenguaje de registros y algunos comandos aceptan expresiones. Se prefiere
la [API Python de GDB](https://sourceware.org/gdb/current/onlinedocs/gdb.html/Python-API.html)
con adaptador fijo y DWARF `-g -O0` para C17/C++11. No necesita privilegios
para trazar a su propio hijo en hosts compatibles. Para Java,
[JDI](https://docs.oracle.com/en/java/javase/17/docs/api/jdk.jdi/module-summary.html)
proporciona espejos, eventos y pasos sobre JDWP sin implementar el protocolo
binario. El transporte solo existe en el namespace privado, nunca en el host.
JDK 17 y `javac -g --release 7` son un perfil de depuración específico.
Las JVM de compilador, adaptador y solución usan un hilo JIT C1 cada una
(`TieredStopAtLevel=1`, `CICompilerCount=1`).
[DAP](https://microsoft.github.io/debug-adapter-protocol/overview.html) inspira
capabilities, eventos de parada y vida de las variables hasta reanudar; no se
expone DAP completo (attach, evaluate, setVariable, runInTerminal).

## Uso y alcance

1. Abre **Depurar** en el editor. Elige la prueba del ejercicio o escribe una
   entrada. La salida queda vinculada a la copia indicada en «Entrada utilizada».
2. Pulsa en el margen o introduce una línea desde el teclado. Por ejemplo, en
   la suma de un vector añade `i == 3` antes de acumular y vigila `a[i]` y
   `total`. Antes de avanzar, predice el siguiente valor. Los puntos solicitan
   una línea exacta: un comentario o una línea sin código de máquina puede no
   detener el programa. No se desplaza el punto intencionadamente a otra línea.
3. **Iniciar** se detiene a la entrada de `main`. **Continuar** activa los
   puntos y condiciones. Los pasos explícitos tienen prioridad sobre los puntos:
   entrar intenta seguir una llamada del alumno, pasar por encima la ejecuta
   completa y salir vuelve al llamador. El motor puede volver a la misma línea.
   La marca sólida indica la próxima instrucción fuente, **no** el resultado
   después de ejecutarla. La pila muestra primero la llamada actual; elige una
   anterior para comparar argumentos de una recursión. La marca discontinua
   distingue el marco seleccionado. Expande filas y celdas con Intro o espacio.
4. **Pausar** pide suspensión al motor; **Detener** retira la caja. **Reiniciar**
   crea otra tras confirmar la retirada. Editar el código cancela y borra los
   puntos. Cambiar de pestaña móvil conserva la depuración. Esc dentro del
   panel cierra y devuelve el foco al editor. Al abandonar la página se intenta
   retirar la sesión; si se pierde la conexión actúa la caducidad.

| Perfil probado | Inspección y particularidades |
|---|---|
| C17, GCC y GDB 16.3 con Python | Argumentos, bloques léxicos visibles y globales del archivo, arrays, matrices, estructuras, uniones y un nivel `[0]` por puntero legible. Señales con marco del alumno. |
| C++11, G++ y GDB | También referencias y `std::vector` de libstdc++ con representación compatible; no hay visualizador universal de STL ni captura JDI de excepciones. |
| Java, OpenJDK 17 y JDI | Locales visibles, `this`, estáticas de la clase, objetos, cadenas, arrays, `ArrayList` y cajas primitivas; parada en excepción no capturada con marco propio. Clase `solution` sin paquete. |

El perfil normal puede usar otra JVM u optimización. No se garantiza equivalencia
con el juez. El objetivo son programas de algoritmos de un solo hilo. No hay
selector de hilos, edición de memoria ni paso inverso. La información de depuración
puede omitir macros, bibliotecas y variables; una línea con varias sentencias no
equivale a varios pasos. GDB no acredita inicialización: una local nativa sin
inicializar puede mostrar memoria indeterminada. Se descartan locales nativas
declaradas en la línea actual o posteriores. Los cambios comparan observaciones
por nombre, tipo y posición desde la base de la pila, no identidad de objetos
o activaciones. La E/S se recoge en las paradas y al final; puede haber búferes.

## Contrato y protección

`POST /api/v1/debug` → `DebugApi` → `SandboxRunner` → `POST /debug` privado.
`start` acepta solo lenguaje (`JAVA`, `C`, `CPP`), `code`, `stdin` y
`breakpoints` (mapa de hasta 32 líneas desde 1 a condición o cadena vacía).
Devuelve `token`, `capabilities` (`engine`, `pointers`, `collections`,
`exceptions`) y una vista. Las demás acciones requieren `token`:

| Acción | Precondición y respuesta |
|---|---|
| `poll` | Renueva actividad. Vista con `seq`, `state`, `reason`, `frames`, `stdout`, `stderr`. |
| `continue`, `into`, `over`, `out` | `PAUSED` y `seq` actual. Opcionalmente reemplazan los puntos. Invalidan los marcos y pasan a `RUNNING`. |
| `pause` | `RUNNING` y `seq` actual → `PAUSING`; puede llegar el fin o una parada natural antes de la suspensión. |
| `watch` | `PAUSED`, `seq`, `frame` desde 0 y hasta 12 `expressions`. Devuelve `seq` y valores textuales o `null` por expresión no evaluable. |
| `stop` | Admite cancelación incluso durante el arranque. Solo confirma `STOPPED` tras la retirada. |

`STARTING` → `PAUSED` (`entry`, `step`, `breakpoint`, `pause`, `signal`,
`exception` o `condition`) o terminal. Terminales: `DONE`, `COMPILE_ERROR`,
`RUNTIME_ERROR`, `OUTPUT_LIMIT`, `TIME_LIMIT`, `STOPPED`, `EXPIRED`,
`UNAVAILABLE`. HTTP 400 indica formato inválido; 404 capacidad desconocida
o caducada; 409 transición o versión obsoleta; 429 cupo ocupado o sondeando;
503 motor no acreditado o fallo de infraestructura. Se descartan respuestas
por identidad de sesión, revisión, número de solicitud y secuencia; las
vigilancias además por marco y lista. El cliente no conserva la capacidad tras
el fin. Las trazas de red de esta batería Playwright están desactivadas.

El runner correlaciona los eventos internos con un turno de ejecución y
reconstruye la vista con tipos, líneas y tamaños comprobados. Solo envía verbos
fijos y números al motor. Evalúa un AST permitido de hasta 40 nodos y 120
caracteres sobre la instantánea: nombres, campos, índices, enteros, `-`, `+`,
`*`, `%` con signo del dividendo y una comparación. Sin llamadas, asignación,
coerción de objetos ni semántica de desbordamiento del lenguaje. Un resultado
de condición distinto de booleano o no disponible detiene con explicación.
Hasta 24 marcos de usuario entre los 64 primeros, 32 locales y 32 globales por
marco, 16 hijos por estructura, 5 niveles y 300 nodos en el adaptador. Cadenas
y nombres se recortan. Los límites son de inspección, no de tamaño del array real.

El usuario es la cuenta local del sistema con una instalación privada. Cada
runner exige su secreto y cada cliente otra capacidad de 256 bits no persistida.
No hay autenticación multiusuario: quien obtenga esa capacidad dentro del
mismo entorno de confianza podría manejar la sesión. No publicar el servicio
ni compartir la cuenta. El depurador y la solución comparten caja; la caja
completa se considera no fiable. Las herramientas, bibliotecas, configuración
del JDK y fuentes de la sesión son montajes de solo lectura. `/proc` es del
namespace de PID. `/work` y `/tmp` son tmpfs de 16 MiB cada uno. GDB inicia
su hijo sin privilegios adicionales, sin auto-load, debuginfod ni llamadas
al inferior. JDI escucha temporalmente en loopback privado, acepta al hijo
y cierra la escucha. El runner no ofrece un puerto JDWP al anfitrión.

Cada perfil se acredita con compilación, entrada, pausa y salida reales.
Antes de compilar **cada sesión** el lanzador espera la comprobación de
`memory.max=402653184`, `memory.swap.max=0`, `pids.max=48` y
`cpu.max` de como máximo una CPU. Fuente y entrada: 65 536 bytes cada
una; salida combinada: 65 536 bytes; ficheros: 4 MiB. Arranque del motor
10 s, ejecución acumulada 8 s, ausencia de consultas 15 s, vida 300 s y
`RuntimeMaxSec=305s`. El supervisor comprueba la parada de la unidad y el
borrado del temporal antes de liberar el cupo. Si falla retiene el registro
para recuperación y rechaza sesiones. Una consulta que llega durante la
retirada por inactividad recibe 404 y no vuelve a activar la pausa.

### Caída del runner sin reinicio

Systemd crea `RuntimeDirectory=retolab-runner/job-<puerto>-<uuid>-debug`
con modo 0700 y `RuntimeDirectoryPreserve=no`. El runner solo escribe fuente
y entrada tras comprobar el directorio y las cuotas. Así no hay una ventana
en la que la copia privada exista sin unidad responsable de retirarla.
`debug_guard.py` es el proceso principal de esa unidad. Comparte las cuotas
y ejecuta exclusivamente Bubblewrap con los argumentos del runner. Permanece
fuera de la caja y no procesa órdenes ni datos del alumno. Observa mediante
`poll` la salida de Bubblewrap por `pidfd` y el cierre del canal cuyo único
escritor es el runner. Si este muere, el guardia sale incluso con el compilador
ocupado o el adaptador suspendido. Systemd detiene el grupo completo
(`KillMode=control-group`, `TimeoutStopSec=1s`), retira el directorio y
descarga la unidad transitoria (`--collect`).

Se requiere el gestor de usuario de systemd operativo, cgroups v2 y soporte
de `pidfd`. El plazo absoluto de la unidad actúa como respaldo independiente.
El reinicio conserva la recuperación defensiva por prefijo del puerto bajo
bloqueo. Si el lanzador no libera el bloqueo en 17 s, falla cerrado. No hay
migración. Para revertir, detener la instancia y restaurar la distribución
anterior completa.

## Verificación reproducible

En Linux x86-64 compatible, desde la raíz, con clangd 20.1.8 configurado en
`RETOLAB_CLANGD_HOME` para la carga nativa. Los scripts sin puerto crean sus
propias cajas. Usar exclusivamente cuadernos desechables con los demás:

```bash
sha256sum -c scripts/ci/debug.sha256
python3 scripts/ci/eval_debug.py
python3 scripts/ci/eval_debug.py --port "$RETOLAB_API_PORT"
python3 scripts/ci/verify_debug.py
python3 scripts/verify-sandbox.py
python3 scripts/ci/profile_debug.py --rounds 20
python3 scripts/ci/profile_debug.py --loaded --rounds 5 --steps 40
# Exportar RETOLAB_E2E_URL y ALGORA_EDITOR_E2E_GENERATION de la instancia de prueba.
npm --prefix frontend run test:e2e -- tests/editor-debug.spec.ts
ORCA_DEBUG_PANEL=1 bash scripts/ci/orca_judge.sh "$DIRECTORIO_DE_EVIDENCIAS"
```

Oráculos congelados en `1087063` antes de los motores (`e28b4e0`).
[Manifiesto SHA-256](../scripts/ci/debug.sha256), hash del propio manifiesto
`a601ce9796b59c0e287d2c21978e8856906772b528a4cf5d55da610ab61d4b6d`.
Principal 6/6, regresión 5/5, reserva 4/4 y adversarial 7/7: 22/22 tanto
directos como por HTTP. Verificación separada de pausa C y Java, paso sobre
llamada con condición falsa en los tres lenguajes, rechazo de cuatro acciones
con capacidad ajena, 403/409/429, cancelación, caducidad y SIGTERM.
Comprobados unidad, cgroup, temporales, recuperación del cupo y salida del
padre e hijo por `pidfd`.
La verificación del sandbox ordinario también pasó. Ningún escape, cruce,
huérfano o transición incorrecta observado en estas pruebas finales. La
cobertura no es una demostración general de aislamiento del kernel.

La primera prueba de `SIGKILL` sin reinicio falló en pausa: salieron 4/4
procesos y desapareció el grupo, pero seguía existiendo el directorio.
`verify_debug.py` exige ahora que **antes de reiniciar**, sin enviar `stop`,
en un máximo de 8 s hayan salido todos los procesos observados por `pidfd`,
desaparecido el cgroup y los directorios del puerto, y que systemd responda
`LoadState=not-found`. Comprueba que existen la fuente y `stdin` privados
antes de cada caída. Incluye compilación con `javac` presente, pausa,
ejecución Java (al menos 200 ms de CPU de usuario de la JVM objetivo tras
continuar), padre e hijo nativos y GDB suspendido por `SIGSTOP`. El reinicio
posterior comprueba que se puede volver a depurar.

| Fase al matar el runner | Procesos observados que salieron | Retirada confirmada |
|---|---:|---:|
| C en pausa | 5/5 | 84 ms |
| Java en ejecución (210 ms de CPU observados) | 5/5 | 85 ms |
| Compilación Java | 5/5 | 85 ms |
| C con descendiente | 6/6 | 96 ms |
| GDB suspendido | 5/5 | 86 ms |

Son tiempos hasta la comprobación, con sondeo cada 75 ms y una muestra por
fase. Los cinco casos dieron `not-found`, sin cgroup ni entradas restantes.

Al añadir el guardia, una ejecución HTTP dio 21/22: el kernel rechazó una
tarea de la unidad durante el arranque de `exception`. Se redujo el número
de hilos JIT sin aumentar `pids.max`. Se repite la traza de excepción Java
12 veces y se exige `pids.events:max=0` en cada entrada a `main`. Resultado:
12/12, pico de 43 tareas hasta la entrada. En una prueba adicional de 24
arranques de esa fuente en tandas de tres cajas independientes, 24/24 llegaron
a la entrada, con pico observado de 44 y sin rechazos observados. El corpus
HTTP volvió a 22/22 sin alterar las expectativas.

Regresiones #89–#101: hashes y observaciones sin tiempos idénticos a la base
de #101 para completado 212+30, firmas 456, hover 464, diagnósticos 504,
correcciones 124+44, navegación 102, refactorización 78 y restricciones del
juez 64 (195 verdaderos positivos, 0 falsos positivos y 0 falsos negativos).
En la primera ejecución falló `field-template` tras `template-type` (77/78).
clangd retenía el índice dinámico del candidato aun con `didClose`. Se retira
ese worker después de `rename`: la secuencia pasó de 0/12 a 12/12 y el corpus
completo volvió a 78/78 sin cambiar oráculos.

Playwright en Chromium: 129 casos distintos aprobados al combinar ejecuciones
por fixture, 62 del editor, incluidos 8 del depurador. La ejecución inicial
conjunta dio 117 aprobados, 6 omitidos por generación y 4 fallos por falta de
las dos fichas sintéticas y las muestras. Se verificaron aparte catálogo con
`catalog-fixture.sql` (4/4), práctica con muestras y cambio de recomendación
con repaso de 217 (6/6), flujo real con base nueva (5/5) y la batería ampliada
de depuración (8/8). Se retuvo deliberadamente la respuesta de inicio antes
de cancelar o editar y se simuló una pausa inválida; la ejecución subyacente
fue real. Orca sobre Xvfb con Chromium y xdotool anunció «Iniciar», «Línea 2»,
«Paso por encima» y «Línea 3»; Esc devolvió el foco a Código C. El guion deja
terminar el anuncio de estado antes de interrumpirlo con otra tecla.

Las revisiones independientes de controles y cliente motivaron, entre otros
cambios, la verificación de cuotas y retirada, el descarte de eventos parciales,
la espera del token al cancelar, la copia de entrada y la conservación del
panel móvil. Se contrastaron con pruebas de fallo y revisiones de cierre.
Huellas SHA-256 de los registros locales sintéticos de esta evaluación (los
tiempos y los identificadores de nuevas ejecuciones variarán):

```text
720411ef21addc654517b2b9c8dc627f69bf1dcfa0ffe6368fd350c612f011c0  guard-direct-c1.log
72ab7bc13d63b7ebd9bec1db8f05ff80e97a5063e888bbf01beaff9d62201ccf  guard-http-c1.log
aab5413932a9ea18c21aa1711337a069f7761963736e64ce14611d8b63c76080  crash-no-restart-red.log
65730079c5975474576a92049e181bd40003f0a913a406dcbc4404e8e12d5f63  guard-verified.log
0877f59ac98f3cb7b66a0126b337c76eff625ac0b4d03a54990cce64b9317e35  guard-baseline.log
8f99e9a79f43203e1d0818bbe0dfef8f44d78f3618a43a5c30371bdf8b377279  guard-pressure-c1.log
d9de3e28376ce3a8b9b31ca08b4cc2bc8d421da4fa077b325487baf7d7b1e56c  guard-profile-c1.log
12e9a51b24883c9e3ec9feee27ace68cd7ef8b139eeef3243bb4c39d64284efc  guard-profile-loaded-c1.log
11e13b97c1cfef28d439b292a48c86e20b0b70f086d931a08d4487fa532dfa0a  guard-playwright.log
c634974914ee4c105d64cf240b33d07077f9f77d45e9373836d1afc33ad9b8f0  guard-orca/orca-debug.log
```

## Medición local · 20 de diciembre de 2026

Ryzen 7 5800X, 8 CPU visibles. Percentiles empíricos p50/p95/p99 por rango
superior, con el runner ya sondeado. Por lenguaje: 20 cajas nuevas, 24
pasos por caja (480), HTTP privado hasta primera pausa y hasta nueva pausa
con consulta cada 25 y 5 ms, respectivamente. CPU de todo el cgroup en ms y
pico de memoria en MiB, muestreados antes de detener. No incluyen el tiempo
de pintado ni el sondeo de 90 ms del cliente. Incluyen el guardia y el
ajuste de JIT. La primera serie no añade carga al runner medido, pero
coincidió con otras verificaciones en instancias separadas del mismo equipo;
no es una comparación de velocidad en un host ocioso.

| Motor | Inicio ms | Paso ms | CPU ms/sesión | Pico MiB |
|---|---|---|---|---|
| Java | 1144,8/1200,0/1228,1 | 28,6/30,7/39,9 | 1187,6/1212,8/1254,4 | 91,9/97,1/97,4 |
| C | 157,4/183,6/185,5 | 24,4/29,7/31,7 | 134,3/138,2/141,6 | 19,6/19,8/20,1 |
| C++ | 156,7/187,5/211,0 | 24,2/29,1/30,0 | 137,2/142,9/143,4 | 19,6/19,9/20,1 |

En carga se lanzan al comenzar los pasos una secuencia de las 14 operaciones
semánticas del mismo lenguaje y una compilación y ejecución Java. Cinco
sesiones por lenguaje, 200 pasos por lenguaje, 210 respuestas semánticas
HTTP 200 y 15 ejecuciones con salida comprobada. Las duraciones de las ramas
son distintas; no se presupone que cada paso coincida con ambas.

| Perfil | Paso ms | Lote semántico ms | Compilar y ejecutar ms |
|---|---|---|---|
| Java | 28,2/29,4/39,2 | 324,1/2745,3/2745,3 | 606,3/607,1/607,1 |
| C | 27,8/28,5/28,8 | 293,3/346,5/346,5 | 606,0/606,8/606,8 |
| C++ | 27,8/28,8/29,2 | 703,7/738,8/738,8 | 681,5/682,2/682,2 |

Con cinco lotes, p95 y p99 son el máximo, no una estimación de colas
extremas. Cada clase de trabajo tiene un cupo propio y un límite de CPU;
una pausa humana no ocupa el analizador ni la ejecución ordinaria. Una cola
global permitiría que esa pausa bloqueara ambos. Se rechaza el segundo
depurador sin cola y con aviso; no hay garantía FIFO entre pestañas. No se
observó inanición entre clases en la carga medida.
