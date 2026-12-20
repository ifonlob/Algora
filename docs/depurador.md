# Depuración local · decisión propuesta para #102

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
[DAP](https://microsoft.github.io/debug-adapter-protocol/overview.html) inspira
capabilities, eventos de parada y vida de las variables hasta reanudar; no se
expone DAP completo (attach, evaluate, setVariable, runInTerminal).

Plan: congelar oráculos separados, probar el contrato en rojo, implementar y
medir motores bajo el runner, enlazar API y editor, verificar integración,
aislamiento, accesibilidad y regresiones. Sin migración; revertir el incremento
en bloque recupera la interfaz anterior. La práctica ordinaria no depende de GDB.
