# Consolidación del editor · #104

Base `a64a9a1` (#103). Aplicación local monousuario. El objetivo es que trabajar
con varios servicios sobre un borrador no agote el único turno semántico. Se
conservan los contratos de [análisis](editor-semantico.md) y
[depuración](depurador.md), incluida la independencia respecto al juez remoto.

## Auditoría y decisiones

* **Navegador.** React monta CodeMirror. Los plugins validan el documento, el
  lenguaje, la posición y, según la operación, la versión y selección antes
  de aplicar una respuesta. Había esperas entre pares de plugins y reintentos
  independientes, sin arbitraje común. Se sustituyeron las esperas cruzadas
  por una cola única: con el reloj de Chromium detenido, un diagnóstico ya
  vencido sale al terminar la corrección activa sin otro ciclo de 130 ms.
  Hover cachea hasta 48 posiciones por
  documento. Diagnósticos agrupa ediciones; la firma y el hover tienen sus
  propios temporizadores. Se mantienen los descartes locales, incluso si se
  abortó la red. Se corrigió un controlador del juez que sobrevivía al desmontaje.
* **Transporte.** Solo las peticiones de análisis con señal pasan por la cola de
  `api.ts`. Un transporte activo, ocho turnos pendientes, ocho consumidores por
  turno. Clave exacta de cabeceras y cuerpo (incluye fuente, operación, lenguaje,
  posición y nombre). Ningún resultado queda en caché al terminar. Cancelar quita
  el listener y el consumidor; el último cancela el transporte o elimina el turno.
  El plazo de red es de 10 s por turno activo; el backend limita el suyo a 9 s.
  El temporizador se retira también tras error.
* **Equidad.** FIFO por clase. Tras tres preferencias interactivas con trabajo
  de fondo pendiente se atiende el más antiguo de diagnósticos/hover. Así una
  secuencia de entradas nuevas no puede postergar indefinidamente una solicitud
  admitida. No se interrumpe al propietario. La capacidad agotada se señala
  como `ocupado` (429 local); se propagan errores reales. La garantía se limita
  a los turnos admitidos de una pestaña, no al reparto entre clientes externos,
  temporizadores de pestañas congeladas ni sugerencias que el usuario invalida.
* **API y runner.** Spring valida antes de adquirir sin espera el permiso que
  refleja la capacidad del runner. Lo libera en `finally`, incluso ante fallo
  de transporte. En la auditoría directa, 4/12 ráfagas produjeron algún 503
  bajo contención. Tras evitar conexiones redundantes, 12/12 dieron 429 a
  los diez competidores y recuperación 10/10. No se reclasifica un fallo de
  E/S como ocupación. El semáforo del runner sigue siendo autoritativo.
  `verify_navigation.py`, `verify_navigation_audit.py`, `verify_refactoring.py`
  y `verify_judge.py` comprobaron exclusión y recuperación, incluyendo 80
  ediciones y 80 hallazgos. Forzar cambio desde C antes de medir Java en frío.
* **Procesos.** Una unidad reutilizable de análisis (512 MiB, 32 tareas, sin
  swap, una CPU; 6 s por solicitud, 10 s inactiva, rotación a 60 s, techo 70 s).
  Se descarta multiplicarla por lenguaje. El índice dinámico de clangd conserva
  símbolos tras cerrar documentos: navegación, juez y refactorización nativos
  mantienen la frontera por instantánea y se retira el candidato de renombrado.
  Java mantiene una sesión de navegación y cierra su gestor al cambiar de
  fuente u operación no compatible. C1 con un hilo JIT reduce el trabajo de
  arranque de este proceso corto. No se cambia el compilador del alumno.
* **Dependencias.** Sin cambios de dependencias ni de esquema. Node 24.21,
  Playwright/Chromium, Python 3.13.7, OpenJDK 17.0.19 en la caja, clangd 20.1.8,
  PostgreSQL 17, Linux 6.17 x86-64, Ryzen 7 5800X. `npm --prefix frontend audit`
  informó cero vulnerabilidades conocidas en esa ejecución.

## Medición

Antes de cambiar producción se fijaron carga, cadencia de escritura y oráculos
en `120d572`. Manifiesto `scripts/ci/consolidation.sha256`, SHA-256
`11c6a33b16c3cc6ea4cfa20ba4aafcab4738d94f957c99ceb6b59c6566fa6bc8`.
No modificar los corpus ni los evaluadores históricos. Usar un proyecto
Compose propio, puertos libres de prueba, token privado aleatorio por runner,
`RETOLAB_LOAD_SAMPLES=false`, JDK 17 y `RETOLAB_CLANGD_HOME` configurado.
El proxy de Vite debe apuntar al mismo backend que el de la base desechable.

```bash
sha256sum -c scripts/ci/consolidation.sha256
sha256sum -c scripts/ci/debug.sha256
node scripts/ci/profile_editor.cjs "$RETOLAB_E2E_URL" "$GENERATION" "$OUT/browser.json"
python3 scripts/ci/profile_navigation.py --port "$API" --rounds 100 --json "$OUT/worker.json"
python3 scripts/ci/check_cold_completion.py
python3 scripts/ci/soak_editor.py
python3 scripts/ci/profile_debug.py --loaded --rounds 10 --steps 40
```

El primer perfil necesita Vite **dev** y el módulo real `api.ts`. Ejecutar el
segundo sin otros workers semánticos en la cuenta: comprueba la identidad
del cgroup y los destinos exactos. Por ronda cambia Java → C → C++ y repite
la consulta de definición. Para descartar el arrastre de Java del navegador
se excluye en ambos lados la ronda 0. Percentiles por rango superior
`ceil(n·p)`, 99 observaciones por fila y versión, p99 coincide con el máximo.
CPU es el incremento mediano de uso del cgroup, RAM su mediana tras la
respuesta. Los números de C/C++ son controles, no se atribuyen al JIT.

| Worker | p50/p95/p99 ms base | p50/p95/p99 ms C1 | CPU ms base → C1 | MiB base → C1 |
|---|---:|---:|---:|---:|
| Java frío | 2398/2503/2622 | 1197/1252/1270 | 2357 → 1132 | 146 → 115 |
| Java caliente | 2,7/3,4/15,3 | 2,6/3,2/7,8 | 6 → 0,6 | 146 → 115 |
| C frío | 109/151/176 | 104/124/133 | 28,3 → 27,6 | 7,8 → 8 |
| C caliente | 2,2/3,3/5,1 | 2,2/2,8/4,3 | 5 → 5 | 8,4 → 8,5 |
| C++ frío | 109/157/175 | 108/158/177 | 29,4 → 28,7 | 8,5 → 8,5 |
| C++ caliente | 2,2/3,2/7,8 | 2,2/4,1/5 | 5,1 → 5 | 9,2 → 9,2 |

SHA-256 de los informes `base-worker.json` y `c1-worker.json`:
`25f70d855ee3b09c7c0c7a820809efb24b280771e0ab0c22eda873ec1aa69a05` y
`514bfaeec801da4ff3f5a6181dbe221bf727736d2d24be5855d3545d45d77316`.

### Ráfagas y escritura en Chromium

En cada pasada: una definición de arranque, 100 ráfagas Java de seis consultas
simultáneas (cuatro distintas), una definición de recuperación tras cada
ráfaga y 100 diagnósticos con pausas de 65–480 ms y cancelación al escribir.
La tasa útil divide las consultas lógicas de ráfaga resueltas por el tiempo
de las ráfagas **incluyendo** recuperación. Percentiles en ms solo sobre éxitos.
Es una prueba sintética de `api()`, no la frecuencia de errores en uso diario.

| Etapa | Resueltas / 600 | HTTP 429 | s | Útiles/s | Ráfaga p50/95/99 | Recuperación | Escritura |
|---|---:|---:|---:|---:|---:|---:|---:|
| Base | 100 | 500 | 4,50 | 22,2 | 18,2/84,7/105,5 | 6,3/55,2/91,4 | 12,2/53,1/59,4 |
| Cola | 600 | 0 | 8,23 | 72,9 | 21,1/100,3/119 | 9,9/63,9/94,7 | 9,7/41,8/52,3 |
| Cola + C1 | 600 | 0 | 7,11 | 84,3 | 26,3/70,4/81,9 | 12,5/49,3/54,5 | 12,5/44,7/55,7 |

En las tres pasadas, recuperación y escritura 100/100. Atender en vez de
rechazar aumenta el tiempo total y la mediana de la ráfaga. Los dos duplicados
por ronda ahorran 200 transportes (801 → 601). Tras añadir admisión en la API,
dos repeticiones con Playwright en otra instancia dieron 600/600, 0 rechazos
y 7,29 y 6,75 s. Ambas repeticiones de control se interrumpieron por 503:
el perfil congelado falla ante respuestas inesperadas y no produce JSON parcial.
No se sustituyen esos fallos por muestras exitosas.

Con otras baterías simultáneas, una pasada base completó 118/600 y otra
falló por 503. La candidata completó 600/600 en ambas; en la más cargada,
escritura 95/100 (tres canceladas y dos 429), recuperación 100/100.
Abortar `fetch` no libera instantáneamente el turno privado. Se conserva
el rechazo explícito y no se eleva la capacidad para cubrir esa ventana.

## Precisión y seguridad

`compare_editor.py --port "$API" --reference "$REF" --output "$OUT/regression"`
necesita los diez JSON de referencia de #101 y un destino nuevo. Solo omite
`ms`, `pms`, `rms`. Por defecto exige igualdad total. `--allow-rank-gains`
informa aparte mejoras estrictas entre rangos positivos del principal #89,
sin permitir cambios de estado, prohibiciones, holdout u otros campos.
No compartir ese runner con Playwright.

Resultado de las diez baterías: **2070 idénticas y 8 mejoras de posición
entre 2078 observaciones**. `malloc` 5→1, `atoi` 72→4, `sort-algo` 2→1,
`find-algo` 4→2 y sus variantes con comentario. Holdout 30/30 sin cambios;
firmas 456, hover 464, diagnósticos 504, correcciones 124+44, navegación
102, refactorización 78 y juez 64 idénticas. Los 35 archivos históricos
verificados por SHA-256 permanecen intactos. SHA-256 de `cert.log`:
`227db716500be3951a5631c939d8d60ec61c5cc1134f963ef3bbce8300bbdf31`.

El índice frío de C colocó en 2/60 ocasiones 79 macros con edición de cabecera
por delante de `printf`. Ahora el conjunto validado se ordena de forma estable:
primero propuestas sin ediciones adicionales, después las que requieren revisión.
No se añaden ni suprimen candidatos. 100/100 primeras posiciones correctas en
workers nuevos. En el principal, Hit@5 y Recall@10 pasan de 192 a 194 sobre 200,
MRR 0,885 → 0,903. Persiste la limitación del fuzzy `pf`; el holdout mantiene
27/27 y la propuesta adicional `AmountLimit` ya registrada en #101.

Se mantiene autenticación privada con comparación constante, loopback, límite
de fuente de 64 KiB, validación de operaciones, rechazo de errores de recursión
JSON y posiciones que dividen CRLF o un par UTF-16. No se confían nombres,
rutas ni expresiones a una consola. `verify_runner_isolation.py` y
`verify_runner_profiles.py` pasaron con las cajas reales. `eval_debug.py`
directo y por HTTP: 22/22 cada uno. `verify_debug.py`: 4/4 capacidades ajenas
rechazadas, 403/409/429, cancelación, expiración y 14/14 operaciones durante
la pausa. SIGKILL sin reinicio: 26/26 procesos retirados en cinco escenarios,
84–96 ms, sin unidad, cgroup ni entradas restantes. JDI: 12/12 trazas, pico
observado a la entrada 43/48, cero rechazos; cinco tareas de margen observado,
no una garantía para cualquier programa. Cuota de depuración: 384 MiB, sin
swap, una CPU. Ninguna ampliación del aislamiento.

Con compilación, ejecución y 14 operaciones simultáneas, 10 sesiones y 400
pasos por lenguaje: p50/p95/p99 por paso Java 28,2/33,1/41,8 ms, C
25,7/32,2/36,3 ms y C++ 26,2/32,8/40,4 ms. Medianas de arranque 1154,
165 y 189 ms, respectivamente. Son medidas locales bajo carga, no SLA.
En 190 s, 1942 definiciones cambiantes correctas, cuatro workers sucesivos,
retiro por inactividad en 10,05 s. El runner volvió de 3 hilos y 7 descriptores
a 1 y 5, RSS 27352 → 27472 KiB. No se infiere ausencia universal de fugas.

## Interacción y reproducción de Playwright

Revisados en claro y oscuro: sugerencias, firmas, documentación, problemas,
correcciones, navegación, renombrado, juez y depuración. Se conservan
atajos, etiquetas y orden de tabulación. Estructura permite Escape durante
la carga, anuncia el recuento y no retoma el foco al responder. Indicador de
panel expandido con borde y subrayado. Sin desbordamiento horizontal en
320/375/640/768/1280/1920 px. A 375 px la barra pasó de 176 a 129 px; a
1280, de 134 a 90. Con Problemas abierto a 320×568, CodeMirror medía 0 px;
ahora la prueba exige al menos 100 px y verifica escritura. El escáner estático
señaló separadores de metadatos y estilos fuera del editor, no fallos de
interacción. No sustituye a la comprobación con teclado.

Para cada fila arrancar una base **nueva** con el nombre indicado y el
importador desactivado; esperar a Flyway. Ejecutar `scripts/ci/editor-browser.sh`
con `COMPOSE_PROJECT_NAME=algora-editor-…`, `PGDATABASE` y `RETOLAB_E2E_URL`
(puerto 2xxxx). El script contrasta la generación con PostgreSQL antes de
insertar muestras sintéticas. No usar `tests/` como prefijo en `--grep-invert`:
Playwright compara títulos que no contienen ese directorio.

| Base | Partición | Casos |
|---|---|---:|
| `editor_browser` | Catálogo sintético, editor y resto | 127 |
| `editor_flow` | Flujo desde cuaderno nuevo | 4 |
| `editor_resume` | Sesión abandonada, sin #217 suspendido por el flujo anterior | 1 |
| `editor_switch` | Repaso de #217 hoy, cambio y práctica con muestras | 6 |

Total 138 casos distintos, incluidos los 129 anteriores. La partición separada
evita que Inicio retome una sesión anterior en vez de crear una elección.
Para Orca usar `bash scripts/ci/orca_editor.sh assistance "$OUT/assistance"`,
`orca_navigation.sh`, `orca_refactoring.sh`, `orca_judge.sh`
y este último con `ORCA_DEBUG_PANEL=1` en `scripts/ci/`, con generación
`ALGORA_EDITOR_E2E_GENERATION`, Xvfb, xdotool, D-Bus y directorio de evidencia
por recorrido. El lanzador común usa preferencias temporales (`-u`), espera
la salida del lector antes de cerrar Xvfb y comprueba frases de voz y foco.
En un recorrido adicional de Java con teclado se comprobaron «Sugerencias»
y `substring` (Ctrl+Espacio y flecha abajo), «Parámetro activo» al escribir
`send(` o la firma completa, «Documentación de sum» y Copiar (Alt+Mayús+H y Tab), «Problemas»
(Alt+Mayús+D) y «Correcciones» (Ctrl+.) con aplicación de `valu` → `value`.
Orca puede repetir el texto del parámetro o leer etiqueta y firma seguidas.
En Chromium, 230 pulsaciones reales con pausas de 65–480 ms conservaron las
20 versiones finales sin errores de página. Tras 50 montajes y desmontajes,
186 listeners en cada muestra tras GC; nodos entre 709 y 864. El heap pasó
de 7,56 a 8,54 MB entre muestras 5 y 50; no hay prueba de estabilidad indefinida.

Los informes brutos se conservan localmente en `evidencia-104`, sin publicar
cuadernos, tokens ni trazas privadas. Para volver atrás, restaurar la distribución
de `a64a9a1` completa y reiniciar los procesos de aplicación; no hay migración.
