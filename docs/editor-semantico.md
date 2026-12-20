# Análisis semántico local

La [consolidación #104](consolidacion-editor.md) recoge la planificación por
pestaña, los límites vigentes y la comparación reproducible posterior a #103.

## Decisión y alcance

Incremento M3 · F-004, NF-004, NF-005; E2E-02 y E2E-10. El análisis opera
sobre instantáneas de un solo borrador y no consulta ni escribe en el
cuaderno. La aceptación de una propuesta es una edición voluntaria normal
(INV-01/02/09/11); las anotaciones del editor no son ejecuciones ni evidencia
de aprendizaje (INV-03/04/12/13).

Se contrastaron las interfaces de
[autocompletado](https://codemirror.net/docs/ref/#autocomplete) y del
[cliente LSP de CodeMirror](https://codemirror.net/docs/ref/#lsp-client).
El cliente LSP completo requeriría mantener un transporte y limitar además
sus métodos, URIs y cambios de espacio de trabajo. Se usa CodeMirror con una
API de operaciones acotadas; el protocolo LSP queda del lado del proceso local.

[Eclipse JDT LS](https://github.com/eclipse-jdtls/eclipse.jdt.ls) anuncia
compilación desde Java 8 en su rama vigente e integra importación de proyectos
y procesadores. JDT Core sin sus importadores reduce esa superficie, pero
requiere integrar el modelo de proyecto y acreditar por separado el perfil 7
de la revisión elegida. La sonda con OpenJDK 17 sí resolvió miembros con
`JavacTask --release 7 -proc:none`: `List<String>.get` y `get(0).substring`;
no ofreció `List.stream` ni `String.repeat`. El modelo de API pública proviene
de `ct.sym`; no equivale a usar una JVM 7 ni cambia el JDK del runner.

Para C y C++, la sonda de [clangd](https://clangd.llvm.org/config) con el
toolchain local resolvió `fprintf`, un campo con `->` y `vector<int>::push_back`;
`make_unique`, `gcd`, `optional` y `ranges` no aparecieron con C++11. Clang
analiza en C17 (el estándar oficial de C no está publicado) y C++11 con las
cabeceras del host. GCC/G++ conserva la autoridad final; pueden diferir las
extensiones y los diagnósticos. No se admiten proyectos ni navegación fuera
del documento.

## Instalación y recuperación

Se usa el OpenJDK 17 indicado por `RETOLAB_SANDBOX_JDK`. Para habilitar C/C++,
obtén el [ZIP Linux de clangd 20.1.8](https://github.com/clangd/clangd/releases/tag/20.1.8)
de la distribución oficial y comprueba su integridad antes de extraerlo en
un directorio de confianza ajeno al repositorio. La prueba en Linux x86-64
usó `clangd-linux-20.1.8.zip` con SHA-256
`98493005e2c7532e69827987d909c46295e2ee997a48228606e7777547994490`.
Configura `RETOLAB_CLANGD_HOME` con el directorio extraído que contiene
`bin/clangd` y `lib/clang/<versión>/include`, y reinicia. No se descarga
ni distribuye el ejecutable con Algora. Si falta el perfil, se conserva la
edición normal y la ayuda básica. Para revertir, desactiva la ayuda en
Ajustes o retira la configuración y reinicia; no hay migración de datos.

## Calidad de las sugerencias

El corpus reproducible de `scripts/ci/verify_editor.py` cubre los tres
lenguajes con casos positivos y negativos (APIs posteriores al perfil).
En Java, los candidatos se ordenan por relevancia (coincidencia de prefijo y
nombre más corto; las sobrecargas conservan su orden y su firma en el
detalle). El índice de la biblioteca estándar de clangd se calienta al
arrancar el worker: sin ese paso, las primeras consultas en frío perdían
símbolos (`std::` vacío, `printf` sin include). Las respuestas vacías se
reintentan una vez dentro del mismo plazo. En el editor no se ofrecen
sugerencias dentro de comentarios ni de cadenas, ni siquiera los fragmentos
básicos.

## Ranking contextual e inserción

- **Java**: tres niveles de coincidencia — prefijo exacto, prefijo sin
  distinción de caso y fuzzy por subsecuencia (p. ej. `nI` encuentra
  `nextInt`, `sI` encuentra `substring`) — y, dentro de cada nivel, el
  impulso por tipo esperado: se infiere el tipo requerido (retorno,
  inicializador, asignación o parámetro) y se adelantan los candidatos cuyo
  tipo producido es asignable. Las referencias a método (`this::go`) y los
  receptores condicionales se recuperan de árboles con errores.
- **Imports Java**: índice nombre→cualificado construido una sola vez desde
  el classpath de plataforma del file manager; `--release 7` sigue acotando
  qué tipos existen, y se descartan ambiguos o ya importados.
- **C/C++**: se conserva el orden de clangd, reordenado por nivel de
  prefijo y tipo de símbolo (funciones antes que constantes: sin esto, las
  macros `PRI*` tapaban a `printf`). Si ninguna propuesta casa por prefijo
  con lo tecleado, se repite la petición en la primera letra de la palabra,
  se filtra por subsecuencia y se ensancha el rango a la palabra completa.
- **Workers por lenguaje**: se mantiene un worker preparado por lenguaje
  (con expiración por inactividad); las consultas siguen serializadas por
  un único cupo. Volver a un lenguaje cuesta ~25 ms frente a ~0,6–1,9 s de
  reinicio.
- **Inserción**: aceptar un método o función añade `()` con el cursor
  dentro, salvo que ya siga un `(`; los cambios múltiples se revisan antes.

Evaluación con `scripts/ci/eval_editor.py` (212 casos deterministas;
el subconjunto *holdout* usa identificadores propios y no se emplea para
ajustar): antes/después sobre el mismo corpus congelado — Hit@5
185→192 de 200, Recall@10 187→192, MRR 0,867→0,885, 0 prohibidas, latencia
p50 33→22 ms (p95 280→204 ms). El holdout independiente no regresa
(27/27, MRR 0,963). Limitaciones verificadas: el fuzzy de dos letras
`pf→printf` en C no lo resuelve clangd (solo devuelve macros) y queda
fuera; `println` sigue tras las ocho sobrecargas cortas de `print*`;
con prefijo vacío, `std::` devuelve las 80 propuestas de mayor relevancia.

En modo Completo, con la preferencia de argumentos editables, aceptar un
método Java inserta sus parámetros como placeholders navegables con Tab y
Mayús+Tab (sin duplicar una llamada ya abierta). Se evaluó mantener un
worker por lenguaje, pero la revisión de seguridad lo desaconsejó: tres
workers vivos triplican el presupuesto agregado y complican el cierre;
se conserva un único worker reutilizable por lenguaje.

## Frontera y contrato

`POST /api/v1/editor/analyze` admite solo `language`, `code`, `operation` y
`offset` (UTF-16, fin de línea LF). El máximo es 64 KiB de fuente UTF-8.
Las operaciones son `completion`, `diagnostics`, `hover`, `signature`,
`definition` y `references`. Salvo `signature`, la respuesta es un array acotado: propuesta
con rango y texto, diagnóstico tipado, símbolo de hover o rango
del documento actual. El navegador no envía URIs, flags, rutas ni comandos.
Un resultado no disponible devuelve un error local; no se guarda el texto
de la petición ni se envía al tutor o a ningún servicio remoto.

Spring reenvía al servicio privado de loopback con su credencial de servidor.
El trabajo de análisis tiene un cupo separado, no se acepta trabajo ilimitado
en cola y el worker se reutiliza solo en el mismo lenguaje. Usa Bubblewrap y
systemd con red y namespaces restringidos, límites de memoria, CPU, procesos,
temporales, tiempo y salida. Se montan el analizador, bibliotecas y cabeceras
de confianza en lectura; el proyecto, la base y el directorio personal no
están montados. clangd no admite configuración del usuario, indexación en
segundo plano ni ejecución de drivers externos. Java solo analiza: no carga
procesadores ni genera clases del estudiante. Un fallo reinicia el worker;
el tiempo máximo de la unidad también cubre una muerte del supervisor.

## Diagnósticos en tiempo real

En modos **Estándar** y **Completo**, la opción automática actualiza los
diagnósticos al detener la escritura. **Problemas**, **Diagnósticos →
Consultar** y **Alt+Mayús+D** abren el panel; **F8** recorre los problemas desde el editor.
Se puede filtrar por severidad y saltar tanto al rango principal como a
las notas del documento cuando tienen rango. Escape cierra el panel y
devuelve el foco al editor. Los subrayados usan patrones distintos y el
gutter indica la severidad de los problemas de cada línea; al señalar un
marcador o subrayado se muestra el mensaje y el motor. Los mensajes y las
notas se presentan como texto, nunca como HTML. Al recorrer el panel con
Tab, el botón de un diagnóstico expone su severidad, mensaje y motor al
lector de pantalla; los botones de notas exponen su texto. El estado del
panel anuncia cambios de contadores y cuándo se corrigen todos los problemas.

`diagnostics` devuelve un array de hasta 80 entradas:

```ts
type EditorDiagnostic = {
  code: string | null;
  severity: 'error' | 'warning' | 'info' | 'hint';
  source: 'javac' | 'clangd';
  message: string;
  from: number; to: number;
  context?: 'incomplete';
  related?: { message: string; from?: number; to?: number }[];
};
```

Los rangos `[from, to)` se miden en UTF‑16 sobre la instantánea enviada.
Un intervalo vacío significa que el motor señaló una posición, por ejemplo
el fin del archivo. `code` es el identificador original, o `null` si el
motor no lo aporta. Las notas relacionadas solo enlazan al documento si
se dispone de un rango verificable. `incomplete` identifica recuperaciones
reconocibles por fin de entrada, sin rebajar la severidad del motor. El
panel distingue un documento sin diagnósticos de uno pendiente o sin
analizador disponible.

- **JavacTask:** `parse()` y `analyze()` bajo OpenJDK 17 con `--release 7`
  y `-proc:none`, sin generar clases ni ejecutar el programa. Solo al
  diagnosticar se habilitan advertencias de operaciones sin comprobar y
  APIs obsoletas. Los motivos secundarios de javac se conservan dentro del
  mensaje que expone la API pública.
- **clangd:** C17 y C++11 locales, sin cambiar la negociación LSP ni
  habilitar clang-tidy. Conserva las severidades LSP y agrupa las notas
  que clangd repite en texto y como entradas independientes si su
  localización y texto coinciden. Elimina duplicados exactos y los
  sufijos que anuncian arreglos que Algora no ofrece. En C++, omite el
  error de conversión `expected_lparen_after_type` solo en el `>` de una
  llamada explícita `<tipo fundamental>(` en la misma línea cuando clangd
  ya ha diagnosticado que el nombre de la llamada no existe en el
  namespace (por ejemplo, `std::make_unique<int>(1)` en C++11).
  Se mantienen el error original, las advertencias y los errores en otras
  posiciones. Otras recuperaciones sintácticas pueden seguir produciendo
  varios diagnósticos; no se suprimen sin una relación demostrada.
- **Diferencias con el juez:** los diagnósticos son orientativos. clangd
  puede emitir avisos que no emite GCC/G++, por ejemplo, una asignación
  en una condición o una cabecera sin usar. Véase el contraste de perfiles
  más abajo. El análisis del editor no enlaza ni ejecuta el programa.
- **Ciclo de vida:** una edición elimina las marcas y oculta los detalles
  obsoletos. La espera es de 500 ms tras una edición aislada y 850 ms
  durante ráfagas. Solo se conserva la solicitud más reciente pendiente
  y se descarta la respuesta de otra versión o configuración. No se
  vuelve a enviar mientras corre una consulta propia; las funciones
  interactivas comparten el mismo cupo y tienen prioridad para iniciarse.
  Cambiar de editor o cancelar interrumpe la espera del cliente, sin
  suponer que el servidor detenga un análisis ya en curso.

En una instancia desechable y sin otros editores consultando:

```sh
python3 scripts/ci/eval_diagnostics.py --port 25392 --compilers --json diagnosticos.json
python3 scripts/ci/verify_editor.py --port 25392
# Tras caducar el worker anterior:
python3 scripts/ci/eval_diagnostics.py --port 25392 --resources
```

`scripts/ci/editor_diagnostics.json` y `editor_diagnostics_holdout.json`
incluyen código válido, errores, advertencias, borradores incompletos
y entradas adversariales. Se mide precisión y recall por código,
severidad, rango exacto, notas enlazadas, falsos positivos y latencia.
`--compilers` contrasta las fuentes de ambos conjuntos con javac y con
GCC/G++ en los perfiles locales, sin ejecutar los resultados. El objetivo
es ≥95 % de precisión, recall, severidad y rangos por lenguaje y cero
falsos positivos en el código etiquetado como válido. Presupuestos p95
del endpoint frío/caliente (ms): Java 3.000/200, C 500/100, C++
1.200/350. No incluyen el debounce ni el renderizado. Java en frío
vuelve a iniciar la JVM y JavacTask. La suite
`editor-diagnostics-real.spec.ts` usa `RETOLAB_E2E_URL` y
`ALGORA_EDITOR_E2E_GENERATION` de la instancia desechable.

### Qué publica ¡Acepta el reto! y qué reproduce Algora

Documentación oficial consultada el 19 de diciembre de 2026:
[plataforma](https://aceptaelreto.com/doc/faq.php#plataforma),
[compiladores](https://aceptaelreto.com/doc/faq.php#compiladores)
y [bibliotecas](https://aceptaelreto.com/doc/faq.php#bibliotecas).
La FAQ indica GNU/Linux Intel 80x86 de 32 bits. Para C/C++ permite la
biblioteca matemática y las bibliotecas estándar que no requieran enlaces
adicionales; cita `stdio.h`, `stdlib.h`, `string.h`, `math.h`, `iostream`
y `vector` como ejemplos. No se hallaron las revisiones de los
compiladores y bibliotecas ni el comando de compilación completo del servidor.

| Lenguaje | Perfil publicado | Diagnósticos de Algora y contraste adicional |
|---|---|---|
| Java | OpenJDK 1.7; paquetes estándar salvo los gráficos y `java.lang.Thread`. No se especifica el *update* del JDK. | JavacTask con `--release 7` usa las firmas públicas de Java 7 (`ct.sym`) en OpenJDK 17. El contraste con Zulu OpenJDK 1.7.0_285 x86-64 y su `rt.jar` coincidió al aceptar o rechazar **20/20** casos. |
| C | GCC; la FAQ no indica la versión ni el estándar de C. | clangd usa C17 con las cabeceras locales del sandbox. GCC 15.2.0 a 32 bits con cabeceras glibc 2.42 coincidió en **20/20** casos; C99 y C17 dieron el mismo resultado de aceptación en esos casos. Eso no identifica el dialecto del juez. |
| C++ | GCC con `-std=c++11`. La FAQ no indica la versión de GCC ni la de su biblioteca estándar. | clangd usa C++11 con las cabeceras locales. G++ 15.2.0 con `-std=c++11 -m32` y cabeceras libstdc++ 15.2.0/glibc 2.42 coincidió en **23/23** casos. |

El contraste adicional usó los mismos 63 ejemplos sintéticos, sin modificar
los corpus. Java se compiló con el `javac` de Zulu 7, `-encoding UTF-8`,
`-proc:none` y un classpath vacío de dependencias externas. En C/C++ se
usaron `-m32 -O2 -fsyntax-only` y las cabeceras de desarrollo de 32 bits
de `libc6-dev-i386` y `lib32stdc++-15-dev` junto a las cabeceras del host.
Sondas aparte confirmaron el tamaño de puntero de 4 bytes, las cabeceras
citadas arriba y `java.util.Scanner`. `-m32` solo se aplicó al contraste:
no cambia el análisis de clangd ni su negociación LSP.

En una sonda Java, `AWT`, `Swing` y `Thread` resolvieron al compilar: la
FAQ advierte que una API puede compilar y estar prohibida en ejecución.
El editor no infiere un veredicto ni convierte esa política en errores
de compilación inventados. Tampoco se verificaron el enlazado, el ABI del
servidor, otros flags ni el conjunto exacto de APIs y extensiones
disponibles allí. Los **63/63** miden coincidencia local de aceptación
sintáctica y semántica; no son veredictos oficiales. El [flujo de envío
oficial](https://aceptaelreto.com/doc/firstproblem.php) requiere una cuenta
validada y compila y ejecuta soluciones de un problema. No se enviaron
los fragmentos del corpus al juez.

El criterio aceptado para esta entrega es la **compatibilidad local con el
perfil publicado**: que los 63 casos se acepten o rechacen igual con
compiladores locales ajustados a lo que la FAQ anuncia. La equivalencia
exacta con el servidor no se ha verificado y no bloquea esta entrega.

#### Restricciones del juez: catálogo `aceptaelreto-public-v1`

La FAQ distingue dos clases de rechazo que no deben confundirse:

1. **Error de compilación**: el código no compila con el perfil publicado.
   Lo siguen midiendo los diagnósticos (`javac`/`clangd`), sin cambios.
2. **Restricción del juez**: el código puede compilar, pero el juez lo
   detiene o rechaza al ejecutarlo (veredicto RF, CE de entrada, etc.).

La nueva operación `judge` y el panel **Juez** del modo semántico aplican
el catálogo versionado `aceptaelreto-public-v1`, construido solo con reglas
con evidencia oficial. Cada hallazgo lleva `rule`, categoría
(`incompatible` o `recommendation`), explicación y enlace oficial. No hay
Quick Fixes del juez: ninguno de estos cambios es seguro sin decisión del
usuario, y el panel no modifica el código. Si el documento tiene errores
del compilador, la comprobación del juez devuelve vacío (primero se
corrige la compilación); con más de 80 hallazgos también se descarta el
conjunto completo.

| Regla | Lenguajes | Categoría | Evidencia oficial (consulta el 20-12-2026) | Certeza |
|---|---|---|---|---|
| `JUDGE-JAVA-GUI` | Java | incompatible | FAQ «bibliotecas»: paquetes estándar salvo GUI (`awt`, `swing`) | Alta: paquetes nombrados |
| `JUDGE-JAVA-THREAD` | Java | incompatible | FAQ «bibliotecas» y «restricciones»: no `java.lang.Thread`, ni `Thread.sleep` | Alta |
| `JUDGE-JAVA-FILE` | Java | incompatible | FAQ «restricciones»: denegado el acceso a ficheros; constructor/métodos de `File`, streams de fichero y `java.nio.file` | Alta en la operación; el tipo a secas no se marca |
| `JUDGE-JAVA-NETWORK` | Java | incompatible | FAQ «restricciones»: denegado el acceso a la red; `Socket` y familia, `URL.openConnection/openStream`, DNS | Alta en la operación |
| `JUDGE-JAVA-PROCESS` | Java | incompatible | FAQ «restricciones»: prohibido ejecutar otro proceso; `ProcessBuilder`, `Runtime.exec`, `Process` | Alta |
| `JUDGE-JAVA-STREAM-FD` | Java | incompatible | FAQ «restricciones»: usar los identificadores de los ficheros de `System.in/out`; `getFD()` en streams de fichero | Alta |
| `JUDGE-JAVA-ENTRY` | Java | incompatible | Veredictos (CE): clase pública sin tildes y `main` público, estático y `String[]`; plantillas: clase `solution` | Alta |
| `JUDGE-C-PROCESS` | C, C++ | incompatible | FAQ «restricciones»: prohibido ejecutar otro proceso (`system` y familia `exec*`/`fork`/`popen`) | Alta |
| `JUDGE-C-FILE` | C, C++ | incompatible | FAQ «restricciones»: denegado el acceso a ficheros; `fopen`/`freopen`/`remove`/`rename`/`open`, `ofstream`/`ifstream`/`fstream` (semántico, no textual) | Alta en la operación |
| `JUDGE-C-NETWORK` | C, C++ | incompatible | FAQ «restricciones»: denegado el acceso a la red; familia `socket` | Alta en la operación |
| `JUDGE-C-FFLUSH-STDIN` | C, C++ | incompatible | FAQ «restricciones»: `fflush(stdin)` produce RF | Alta (explícito) |
| `JUDGE-CPP-CIN-SYNC` | C++ | incompatible | FAQ «restricciones»: `cin.sync()` produce RF | Alta (explícito) |
| `JUDGE-C-ENTRY` | C, C++ | incompatible | Plantillas `int main()`; veredictos: sin `main` válido no hay ejecutable. `void main` ya lo marca el compilador y no se duplica | Alta |
| `JUDGE-CPP-ENDL` | C++ | recommendation | Primer problema: `endl` puede provocar TLE en problemas introductorios | Media: rendimiento, no prohibición |

No verificables estáticamente (documentadas, **sin diagnóstico**): límites
de tiempo/memoria por problema, modelo de datos de 32 bits, `locale` de
los decimales en Java (la FAQ indica que el juez ya usa el punto), una
llamada prohibida dentro de una definición de macro que clangd no resuelve
por tokens, y cualquier API no nombrada por la documentación oficial.
Tampoco se inventan versiones de GCC/glibc: la FAQ no las publica.

Reproducción:

```sh
python3 scripts/ci/eval_judge.py --port 25392 --json juez.json
(cd frontend && npm run test:e2e -- tests/editor-judge.spec.ts)
```

Los corpus `editor_judge*.json` se congelaron antes de implementar y sus
hashes se conservan en la evidencia. Compatibilidad local con el perfil
público; no equivalencia exacta con el servidor remoto.

## Correcciones (Quick Fixes)

**Ctrl+.**, el botón **Correcciones** o el botón homónimo de cada problema
del panel abren la lista de correcciones para el documento actual. No se
buscan automáticamente: se piden al pulsar y comparten el cupo único con
el resto de operaciones. Cada acción muestra su diagnóstico, una vista
previa del texto que se elimina y el que se inserta, y se marca como
*Recomendada* la primera de cada diagnóstico. Aplicarla es una única
transacción deshacible (`Ctrl+Z` la revierte); si el documento cambió
desde la propuesta o un rango ya no contiene el texto esperado, se
rechaza sin tocar el editor. Escape cierra el panel y devuelve el foco.

La operación `codeaction` comparte `POST /api/v1/editor/analyze` y
devuelve, como máximo, 80 acciones:

```ts
type CodeAction = {
  title: string;
  preferred: boolean;
  diagnostic: EditorDiagnostic; // el mismo contrato de diagnósticos
  edits: { from: number; to: number; insert: string }[]; // UTF-16, máx. 8
};
```

| Capacidad | Java (JavacTask) | C (clangd, C17) | C++ (clangd, C++11) |
|---|---|---|---|
| Insertar delimitador esperado (`;`, `)`, `]`, `}`) | Sí, desde `compiler.err.expected` | Sí (`insert ';'` del motor o derivado) | Sí |
| Añadir importación/cabecera faltante | Sí, si el tipo público es único entre los candidatos del índice Java 7 (sin `java.awt`/`javax.swing`) | Sí, del motor (p. ej. `<stdio.h>`) | Sí, del motor (p. ej. `<vector>`) |
| Renombrar identificador/método no resuelto | Sí, por similitud de nombre acreditada en el ámbito o el receptor | No | No (salvo la sugerencia del motor) |
| Calificar con namespace sugerido | N/A | N/A | Sí, `cout → std::cout` del motor |
| Eliminar cabecera sin usar | N/A | No observado | Sí, del motor |
| Declarar variable no resuelta | Sí, para una asignación independiente dentro de un bloque, con tipo inferido y sin un nombre parecido visible | No | No |
| Renombrar la clase pública al nombre del fichero | Sí (`Wrong → solution` en `solution.java`), incluyendo constructores y referencias resueltas del documento. No se ofrece si el destino ya aparece o el cambio no cabe en una acción atómica | N/A | N/A |
| Eliminar argumentos sobrantes | Solo se eliminan literales de una llamada local no cualificada, con una única declaración no variádica, sin métodos homónimos heredados y con los argumentos restantes asignables | Sin acción (clangd no la ofrece; añadir un valor sería inventarlo) | Sin acción (ídem) |
| Cambiar el tipo de retorno | De `void` al tipo inferido si hay un único `return` con valor y el nombre del método no aparece en los supertipos, aunque falte `@Override` | No | No |
| Conversiones de tipos, acceso privado, contexto estático, APIs posteriores al perfil | Sin corrección segura acreditada: el motor no ofrece acción y la alternativa cambiaría la semántica en silencio (p. ej. ensanchar un acceso o inventar un argumento) | Sin acción del motor | Sin acción del motor |

Seguridad: las acciones de clangd llegan como comandos
`clangd.applyFix` cuyo primer argumento es el `WorkspaceEdit`. Solo se
aceptan ediciones sobre el propio documento, sin solapes, con textos de
hasta 512 caracteres y rangos que no parten un carácter astral. Los
`#include` ofrecidos deben estar en el conjunto del perfil (C17/C++11).
Cuando clangd no ofrece nada para un diagnóstico, se derivan únicamente
tres correcciones conservadoras del propio diagnóstico: insertar `;`,
insertar la llave de cierre al final de un bloque sin cerrar y eliminar
una cabecera sin usar; nunca se insertan `;` al final de un bloque sin
cerrar. En Java, `premature.eof` (código incompleto) no recibe acción.
Las propuestas semánticas de Java se vuelven a analizar con JavacTask
antes de ofrecerse (hasta ocho verificaciones por consulta). Si persiste
el error original o aparece otro, no se muestran. No se ejecuta código.

Para solicitudes HTTP con CRLF, los rangos UTF-16 cuentan ambas unidades
y las inserciones conservan CRLF cuando el documento usa esa convención.
CodeMirror analiza con sus saltos internos LF; al guardar o descargar,
un borrador CRLF uniforme se serializa de nuevo con CRLF. Los documentos
con saltos mezclados se normalizan a LF al editar. Una corrección ocupa
una entrada aislada de undo/redo. Una edición invalida inmediatamente
la vista previa y cancela su consulta; mientras hay una solicitud de
correcciones activa, las demás operaciones del editor esperan su turno.
La compilación de soluciones sigue en el circuito independiente del runner.

Evaluación con `scripts/ci/eval_quickfix.py` sobre
`editor_quickfix.json` (40 casos) y su holdout independiente
`editor_quickfix_holdout.json` (22 casos): se exige que cada acción
esperada exista, que las prohibidas no aparezcan y que, al aplicar la
primera acción de cada caso marcado, desaparezca su diagnóstico sin
introducir errores nuevos. Resultado: cobertura 35/35, 62/62 casos
exactos y **0 acciones inseguras** en las dos rondas. Latencia p95 de la
operación (frío/caliente): Java 2152/110 ms, C 178/42 ms, C++ 786/298 ms.
Las regresiones de #89, #90, #91 y #92 se reejecutan sobre el mismo HEAD
y coinciden con sus líneas base.

```sh
python3 scripts/ci/eval_quickfix.py --port 25392 --json correcciones.json
python3 scripts/ci/eval_quickfix.py --port 25392 --audit-only --json auditoria.json
```

`editor_quickfix_audit.json` es un corpus posterior a #94, separado de los
62 casos congelados. Comprueba los rechazos adversariales y vuelve a
compilar localmente las correcciones positivas sin ejecutar los resultados.

## Documentación al señalar un símbolo

En modo **Completo**, con la asistencia automática activada, mantener el
puntero sobre un símbolo abre su documentación. **Alt+Mayús+H** o
**Documentación → Consultar** la abre para el cursor del editor, incluso
con la opción automática apagada. La tarjeta tiene una declaración con
resaltado sintáctico, texto seleccionable, scroll interno y un botón
**Copiar**. La apertura por teclado enfoca la tarjeta; Escape devuelve el
foco al código. Al señalar otro símbolo, abandonar el área o editar la
fuente se invalida la consulta anterior. Pueden coexistir la documentación
de un símbolo y la ayuda de firma de una llamada.

`hover` devuelve `[]` o un array con un único `HoverSymbol`:

```ts
type HoverSymbol = {
  name: string;
  kind: string;
  declaration: string;
  engine: 'javac' | 'clangd';
  from: number; to: number;
  type?: string;
  returnType?: string;
  value?: string;
  scope?: string;
  origin?: string;
  documentation?: string;
};
```

`[from, to)` es el rango UTF‑16 del símbolo en la instantánea del documento
enviada. `scope` y `origin` identifican, cuando se conocen, el ámbito y
la procedencia (documento actual, API de Java 7 o cabecera que indica
clangd). Los campos no verificables se omiten. El contenido del motor,
incluidas las etiquetas HTML de comentarios externos, se inserta en el
DOM como texto. El resaltado solo añade clases del lenguaje mediante el
parser de CodeMirror a la declaración.

- **Java:** JavacTask usa el árbol atribuido en el perfil `--release 7`.
  Expone declaraciones, tipos genéricos, sobrecargas resueltas y
  constantes del compilador, y lee el Javadoc de la fuente si existe.
  `ct.sym` no contiene Javadoc ni garantiza nombres de parámetros de
  biblioteca; el hover omite esos nombres. No se ofrece una sobrecarga
  arbitraria cuando javac diagnostica una referencia ambigua.
- **C y C++:** se consume el formato de texto de clangd 20.1.8 sin cambiar
  la negociación LSP de la PR #90. Incluye símbolos de bibliotecas,
  macros, alias, punteros y tipos deducidos que clangd exponga. La
  declaración puede ser un resumen (p. ej. un `struct` sin miembros);
  la documentación de cabeceras depende de la instalación. Se excluyen
  literales, declaraciones implícitas sin resolver y sobrecargas
  diagnosticadas como ambiguas. La ayuda automática apunta a
  identificadores, no a expresiones completas ni a operadores de
  puntuación, y no repara código que el motor no pueda atribuir.
- **Concurrencia:** el editor espera 350 ms de permanencia sobre el
  símbolo y conserva hasta 48 resultados, incluidos los vacíos,
  asociados al documento y a la configuración del editor. Un cambio
  de fuente, lenguaje o configuración invalida la caché. Los snapshots
  antiguos no se presentan. El hover cede el turno a las consultas
  pendientes; no cambia el cupo, el aislamiento ni los límites del runner.

Con los motores reales en una instancia desechable y sin otros editores
consultando:

```sh
python3 scripts/ci/eval_hover.py --port 25382 --json hover.json
python3 scripts/ci/verify_editor.py --port 25382
# Tras caducar el worker anterior:
python3 scripts/ci/check_hover_worker.py --port 25382
```

`scripts/ci/editor_hover.json` y `scripts/ci/editor_hover_holdout.json`
etiquetan símbolos, rangos, declaraciones y los tipos y documentos
disponibles. Incluyen negativos, sobrecargas ambiguas, comentarios,
Unicode y código incompleto. El evaluador alterna perfiles para medir
un primer resultado en frío con el mismo worker aislado de siempre; las
tres repeticiones siguientes son calientes. El tiempo es del endpoint,
sin los 350 ms de espera del puntero. Los límites de referencia p95 son
3.000/500/1.200 ms en frío y 200/100/350 ms en caliente (Java/C/C++);
Java en frío vuelve a iniciar la JVM y JavacTask. Objetivos del corpus:
≥95 % de identidades, rangos, declaraciones y tipos etiquetados por
lenguaje, todos los fragmentos de documentación etiquetados y cero
falsos positivos en negativos. La suite `editor-hover-real.spec.ts`
comprueba ambos temas con `RETOLAB_E2E_URL` y
`ALGORA_EDITOR_E2E_GENERATION` apuntando a la instancia desechable.

## Ayuda de firma

En modo **Completo**, la opción de asistencia automática abre la ayuda
sobre una llamada resoluble. El cursor permanece en el editor. Se puede
invocar con **Ctrl+Mayús+Espacio** o **Firma → Consultar**; **Alt+RePág**
y **Alt+AvPág** (o los dos botones de la tarjeta) recorren las sobrecargas.
El argumento activo se subraya y se identifica para los lectores de pantalla.
**Escape** cierra la ayuda de firma y cualquier lista de completado abierta.
La ayuda no vuelve a abrirse en esa llamada hasta volver a entrar o
invocarla manualmente. Tab y Mayús+Tab conservan la navegación de
argumentos editables. La tarjeta usa el posicionamiento adaptable de
CodeMirror y puede mostrarse debajo del cursor si no hay espacio arriba.

La respuesta de `signature` es un `SignatureHelp`:

```ts
type SignatureHelp = {
  signatures: {
    label: string;
    name?: string;
    detail?: string;
    returnType?: string;
    documentation?: string;
    parameters: {
      from: number; to: number;
      name?: string; type?: string;
      documentation?: string; variadic?: boolean;
    }[];
    activeParameter?: number;
  }[];
  activeSignature?: number;
  activeParameter?: number | null;
};
```

Los índices empiezan en cero. Cada intervalo `[from, to)` mide unidades
UTF‑16 en **la etiqueta de su propia firma**, no en el documento. El
`activeParameter` superior corresponde a `activeSignature`; el de cada
firma permite navegar sin volver a consultar. En una firma sin argumento
activo se omite el índice o se devuelve `null`. Sin resultado:
`{"signatures":[]}`. Se devuelven hasta 12 firmas, con etiquetas de hasta
900 unidades UTF‑16. Los campos opcionales se omiten cuando el motor no
puede suministrarlos. La documentación se muestra como texto.

**Resolución y límites:**

- **Java:** JavacTask usa las declaraciones, el alcance y los tipos del
  perfil Java 7. Lee Javadoc presente en la fuente; `ct.sym` no incluye
  Javadoc y javac puede exponer nombres posicionales (`arg0`, etc.) para
  parámetros de biblioteca. Incluye métodos estáticos, de instancia,
  heredados, constructores, métodos genéricos y variádicas. Usa el árbol
  atribuido para contar argumentos y, en llamadas completas resolubles,
  para especializar los métodos genéricos. En código incompleto puede
  mostrar la declaración genérica; la recuperación local de javac no
  siempre conserva la llamada ante errores sintácticos múltiples.
- **C y C++:** clangd 20.1.8 aporta la firma, la selección, las etiquetas
  de los parámetros y los comentarios que puede extraer. Se conserva la
  negociación LSP del autocompletado; solo se calculan rangos cuando las
  etiquetas encajan exactamente en la lista de parámetros. Expone declaradores completos en la
  etiqueta, sin separar nombre y tipo de cada parámetro. La ayuda cubre
  prototipos, punteros y variádicas en C, y métodos, constructores,
  namespaces, templates y STL en C++. Un tipo dependiente puede aparecer
  tal como se declara (`T`, `value_type`). Los punteros C pueden tener
  etiquetas sin nombre; los constructores no tienen tipo de retorno.
  Cuando clangd señala una declaración implícita de C, se descarta la
  firma de recuperación del mismo nombre y sin parámetros. Las macros,
  la inicialización de C++ con llaves y las APIs que el perfil no puede
  resolver quedan fuera de la garantía. La disponibilidad de documentación
  de biblioteca depende de las cabeceras instaladas. C17 y la biblioteca
  C++11 local siguen siendo aproximaciones del juez.
- **Instantáneas:** el árbol incremental de CodeMirror identifica el
  paréntesis y delimita llamadas anidadas, literales y comentarios; el
  motor resuelve la firma y el argumento. Las solicitudes automáticas
  tienen una espera de 180 ms. No se pinta una respuesta de otra posición,
  edición, lenguaje o sesión. En una sesión se espera que termine la
  consulta de firma anterior antes de enviar otra, para no competir por
  el cupo con una consulta que el servidor ya está ejecutando. El
  autocompletado pendiente tiene prioridad sobre una firma automática
  nueva y los diagnósticos automáticos ceden el turno. El worker sigue
  siendo único y conserva los límites de la sección anterior.

### Evaluación reproducible

Con una instancia desechable y clangd configurado, ejecutar en serie (sin
otros editores consultando la instancia):

```sh
python3 scripts/ci/verify_editor.py --port 25362
python3 scripts/ci/eval_signatures.py --port 25362 --rounds 2 --json firmas.json
python3 scripts/ci/eval_editor.py --port 25362 --json completado.json
python3 scripts/ci/eval_editor.py --port 25362 --holdout-only --json completado-holdout.json
```

Cuando caduque el último worker, ejecutar
`python3 scripts/ci/check_signature_worker.py --port 25362`. Comprueba los
límites efectivos del cgroup, la reutilización en 60 consultas por
lenguaje, 18 arrancadas alternando perfiles y el cierre por inactividad.

`scripts/ci/editor_signatures.json` versiona 36 casos de desarrollo;
`scripts/ci/editor_signatures_holdout.json` contiene 21 casos distintos.
Se miden la firma seleccionada, el parámetro activo condicionado a la
firma correcta, las sobrecargas etiquetadas, negativos, código incompleto
y firmas inesperadas. Las etiquetas ambiguas admiten más de una selección
semánticamente válida. Cada caso alterna de lenguaje para arrancar un
worker frío y se repite tres veces en el mismo worker para medir el
camino caliente. Las latencias son del endpoint local; no incluyen la
espera de 180 ms del editor. La prueba Playwright `editor-real.spec.ts`
verifica ambos temas con `RETOLAB_E2E_URL` y
`ALGORA_EDITOR_E2E_GENERATION` apuntando al cuaderno desechable.

Objetivos para este corpus: ≥95 % de firmas y argumentos correctos por
lenguaje en ambos conjuntos, todas las sobrecargas requeridas, ≥90 % de
incompletas y cero firmas incorrectas. Presupuesto p95 local caliente:
200 ms Java, 100 ms C, 350 ms C++; frío: 3.000, 500 y 1.200 ms,
respectivamente, en la máquina de referencia (sin carga concurrente).
Los corpus congelados de autocompletado de la PR #89 se reejecutan sin
cambiar casos ni etiquetas.
## Navegación semántica

En modo **Completo**, `F12` o `Ctrl+clic` (también `⌘+clic`) va a la definición
si hay un destino único. `Mayús+F12` abre las referencias y las marca en el
editor. El menú **Navegación** (`Mayús+F10` o clic secundario) también permite
ir a la declaración o a la definición del tipo, y resaltar referencias.
`Escape` cierra el menú o los resultados desde su panel. Los destinos
devuelven el foco al editor.

**Estructura** consulta los símbolos del documento y muestra su jerarquía.
Una vez consultados, la ruta semántica ofrece accesos a los símbolos que
contienen el cursor. Una edición invalida estructura, resultados, resaltados
e historial. En ese caso, **Buscar símbolos** actualiza la estructura.
**Atrás** y **Adelante** (`Alt+←` / `Alt+→` en el editor) recorren los saltos
de la instantánea actual, con hasta 50 entradas anteriores.
Para salir del editor con `Tab` o `Mayús+Tab`, `Ctrl+M` (en macOS,
`Alt+Mayús+M`) alterna el modo de foco de CodeMirror.

| Operación | Java (JavacTask, perfil Java 7) | C (clangd, C17) y C++ (clangd, C++11) |
|---|---|---|
| Definición y declaración | Declaración del elemento atribuido en el documento; ambas coinciden. En llamadas virtuales muestra la declaración resuelta por el compilador. | `definition` y `declaration` de clangd; distinguen prototipo y cuerpo cuando están disponibles. clangd puede devolver la declaración si falta un cuerpo. |
| Definición del tipo | Tipo atribuido, tipo del resultado de un método, tipo de componente de array o declaración de un parámetro de tipo, cuando tienen destino local. | `typeDefinition`; se consulta también el destino del alias para seguirlo hasta un tipo local cuando clangd lo confirma. |
| Referencias y resaltado | Identidad del `Element` atribuido, incluida su declaración; las marcas no distinguen lectura de escritura. | `references` con declaración y `documentHighlight`; respeta la categoría de lectura, escritura o texto si el motor la entrega. |
| Estructura y ruta | Clases, interfaces, enumeraciones, constructores, métodos y miembros con posición real; jerarquía por `TreePath`. | `documentSymbol` jerárquico de clangd y sus rangos de selección; depende de la cobertura de ese motor. |

El contrato usa `POST /api/v1/editor/analyze` con `definition`, `declaration`,
`typeDefinition`, `references`, `documentHighlight` o `documentSymbol`. Los
destinos son `{from, to}` UTF‑16 del documento consultado; los resaltados
añaden `kind: 'text' | 'read' | 'write'` y los símbolos añaden `name`,
`kind` (código LSP), `start`, `end` y, si tiene padre, `parent` (posición
`from` del padre). El protocolo HTTP cuenta las dos unidades de CRLF;
CodeMirror envía el texto interno LF y conserva el CRLF uniforme al
serializar el borrador, como en Correcciones.

El editor solo ofrece ubicaciones dentro del archivo actual. No abre
cabeceras, fuentes del JDK ni otros archivos; Hover mantiene la información
de biblioteca que ya ofrecía. No se resuelven destinos dependientes,
implícitos, ambiguos o sin posición comprobable; con código incompleto solo
se ofrecen los símbolos atribuidos. Se omiten conjuntos de referencias
superiores a 80 resultados en lugar de presentarlos incompletos; la
estructura muestra hasta 80 símbolos. Los análisis no ejecutan el código.

La navegación reutiliza el analizador privado y su turno. JavacTask conserva
una única instantánea atribuida; al cambiar el código o pedir otro análisis
se libera. Clangd mantiene una única URI abierta por instantánea de
navegación y cambia de trabajador al cambiar el texto o pasar a otros
servicios: cerrar un documento no basta para vaciar su índice dinámico.
Las respuestas de una consulta cancelada, de otro documento o de un cursor
obsoleto no se aplican. El trabajo de compilación sigue su circuito
independiente. El perfil del juez es una aproximación local a su
especificación pública.

En Java, si JavacTask identifica un constructor predeterminado implícito
sin posición, el salto lleva al nombre de su clase. En C++, para una
construcción funcional en la que clangd señala el tipo, se comprueba qué
constructor incluye la llamada entre sus referencias. Se usa únicamente
una sobrecarga confirmada, entre un máximo de doce candidatos de la
estructura local. Sin confirmación se conserva el destino de clangd.
Estructura avisa al alcanzar 80 símbolos. Las consultas de referencias
sin resultados explican también el límite de 80.

Auditoría independiente del corpus congelado:

```sh
python3 scripts/ci/navigation_audit.py --port 25392 --json auditoria.json
python3 scripts/ci/verify_navigation_audit.py --port 25392
(cd frontend && npm run test:e2e -- tests/editor-navigation-audit.spec.ts)
```

Reproducción desde esta rama, en una instancia desechable:

```sh
export RETOLAB_E2E_URL=http://127.0.0.1:25391
export ALGORA_EDITOR_E2E_GENERATION=$(curl -fsS http://127.0.0.1:25392/api/v1/workspace | jq -r .generation)
python3 scripts/ci/eval_navigation.py --port 25392 --json navegacion.json
python3 scripts/ci/verify_navigation.py --port 25392 --generation "$ALGORA_EDITOR_E2E_GENERATION"
python3 scripts/ci/profile_navigation.py --port 25392 --json recursos.json
(cd frontend && npm run test:e2e -- tests/editor-navigation.spec.ts)
bash scripts/ci/orca_navigation.sh /tmp/opencode/algora-orca-navegacion
```

Los tres `scripts/ci/editor_navigation*.json` contienen los casos
congelados principal, de regresión y holdout. El perfilador mide peticiones
frías con rotación verificada de cgroup, cálidas en el mismo trabajador,
CPU acumulada por consulta y memoria del cgroup. Ejecútalo sin otros
análisis en el mismo usuario; el corpus mide además la repetición inmediata
de cada consulta, que no equivale por sí sola a arrancar en frío. Orca
requiere Chromium de Playwright, `xdotool`, Xvfb (`ORCA_XVFB` si no está en `PATH`) y
una sesión D-Bus de prueba.

## Renombrado semántico (Rename Symbol)

El modo Completo ofrece **Renombrar símbolo** con `F2`, el menú contextual
(`Mayús+F10`) y el selector de asistencia. Primero se ejecuta
`prepareRename`: el panel muestra el nombre actual y valida el nuevo nombre
en el cliente y otra vez en el servidor. La confirmación pide `rename` y
solo entonces muestra cada ubicación (línea, columna y texto anterior y
nuevo). Cancelar descarta la petición pendiente; aplicar usa una única
transacción de CodeMirror contra la instantánea exacta consultada, por lo
que puede deshacerse y rehacerse con el historial del editor. Si el texto
cambia antes de aplicar, la vista previa se descarta.

| Categoría | Java | C / C++ | Condiciones |
|---|---|---|---|
| Variable local y parámetro | Sí | Sí | La declaración y todas las referencias deben estar acreditadas en el documento. |
| Campo y constante de enumeración | Sí | Campo sí; enumerador sí | Miembros homónimos en otros tipos no se incluyen. |
| Método / función | Sí | Sí | En Java se renombra la familia completa de sobreescrituras locales; si una raíz está fuera del documento se rechaza. En C++ se incluye la jerarquía que devuelve clangd. |
| Clase, estructura, unión, enumeración, alias y `typedef` | Sí | Sí | Incluye constructores Java/C++ asociados al tipo. Renombrar directamente un constructor se rechaza y remite a renombrar el tipo. |
| Parámetro de tipo / plantilla | Sí | Sí | Solo el parámetro acreditado por el motor. |
| Macro, espacio de nombres, símbolo externo o símbolo ambiguo | No | No | `prepareRename` lo explica y `rename` no devuelve ediciones. |
| Componentes de `record` Java | No | — | Accesores y componentes tienen semántica generada por el compilador. |

Java utiliza el `Element` de JavacTask y el conjunto de `references` sin
coincidencias textuales. C y C++ utilizan `prepareRename`, `hover`,
`definition`/`declaration` y `rename` de clangd sobre una única URI por
instantánea; cualquier `WorkspaceEdit` con otro documento se rechaza entero.
El límite de navegación sigue siendo 80: con más referencias acreditadas se
puede preparar el símbolo, pero la aplicación se rechaza sin editar nada.

Antes de devolver ediciones, el servidor construye el candidato y lo vuelve
a analizar. Java exige cero errores nuevos y que el conjunto renombrado en
el candidato coincida exactamente con las ediciones previstas. En C/C++ se
abre el candidato como segundo documento aislado, se exigen cero errores y
se comprueba con un renombrado centinela que el conjunto semántico es un
punto fijo exacto. Esto detecta capturas por sombreado y colisiones que
compilan pero cambian la resolución. El código con errores, referencias
ambiguas o destinos no acreditados no se renombra. La compatibilidad es
local al perfil público de ¡Acepta el reto!; no es equivalencia exacta con
el servidor del juez.

### Extract Variable, Extract Method, Inline Variable e imports: investigados, no acreditados

No se ofrecen en la interfaz. Extraer una variable o un método puede alterar
orden de evaluación, efectos secundarios, capturas, `return`, excepciones y
macros; inlinear puede duplicar una expresión con efectos o cambiar cuándo
se evalúa; organizar imports en este editor de un solo archivo no tiene una
operación semántica acreditada en JavacTask y podría eliminar imports usados
solo en posiciones no visibles para una comprobación textual. Clangd expone
acciones `refactor.*`/`source.organizeImports` en otros contextos, pero
nuestro contrato actual solo acepta Quick Fixes y ningún candidato superó el
criterio de equivalencia observable exigible aquí sin un análisis de flujo
adicional. Se rechazan por diseño, no por paridad entre lenguajes.

Reproducción:

```sh
python3 scripts/ci/eval_refactoring.py --port 25392 --json refactor.json
python3 scripts/ci/profile_refactoring.py --port 25392 --json refactor-recursos.json
python3 scripts/ci/verify_refactoring.py --port 25392
(cd frontend && npm run test:e2e -- tests/editor-refactoring.spec.ts)
```

Los corpus `editor_refactoring*.json` se congelaron antes de implementar el
renombrado. Sus hashes se conservan en la evidencia de la certificación.
