# Análisis semántico local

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
básicos. Referencia de corpus (42 casos, instancia desechable): recall
42/42, MRR 0,930, 0 sugerencias prohibidas; latencia por lenguaje en la
misma sesión: mediana Java 73 ms, C 12 ms, C++ 21 ms (el primer arranque
de la JVM de análisis tarda ~1,9 s). Cambiar de lenguaje reinicia el
worker: la primera sugerencia tras el cambio puede tardar ~0,5 s.

## Frontera y contrato

`POST /api/v1/editor/analyze` admite solo `language`, `code`, `operation` y
`offset` (UTF-16, fin de línea LF). El máximo es 64 KiB de fuente UTF-8.
Las operaciones son `completion`, `diagnostics`, `hover`, `signature`,
`definition` y `references`. La respuesta es un array acotado: propuesta
con rango y texto, diagnóstico con rango/severidad, ayuda textual o rango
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
