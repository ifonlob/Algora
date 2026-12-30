# Algora Desktop · continuidad y evaluación de #205

## Integración RES · 30-12-2026

Desde `a537378`, integración de `f1c2929` sin conflictos, 16 rutas nuevas o
modificadas por RES, ninguna compartida con Desktop. Revisión focalizada
[#215](https://github.com/ifonlob/Algora/pull/215): TDD reprodujo dos POST
en un turno y cierre prematuro del diálogo. Tras el bloqueo síncrono y la
espera de respuesta, pasaron los 21 casos de diálogos y plantillas.
`browser.sh` incorpora `confirm-dialog-a11y`. `flujo-real` requiere un
runner operativo, generación válida y las particiones PostgreSQL específicas
de `scripts/ci/editor-browser.sh`. Se mantiene separado del fixture de
`browser.sh`, donde quedaría omitido. Se reprodujeron y corrigieron las
expectativas sobre el borrador vacío y la recuperación tras una edición.
La revisión independiente de `a537378` cerró el último P1 de arranque.
Para la certificación del nuevo SHA consultar el acta de [#205](https://github.com/ifonlob/Algora/issues/205).

## Base certificada incorporada · 29-12-2026

**NO-GO para publicación de Desktop.** Durante la última ronda de CI se cerró
[#200](https://github.com/ifonlob/Algora/issues/200). El cierre acredita 102/102
mutantes, 0 equivalentes y dos dictámenes favorables para el núcleo. Se comprobó
que el [run 52601720807](https://github.com/ifonlob/Algora/actions/runs/52601720807)
finalizó correctamente en el SHA remoto `1269d198e440e97f7d12ea25a48f0d9d53c590e4`.
Se integró esa base sin conflictos en `feat/algora-desktop` en `f4bf76f`.
La PR #206 permanece en borrador. Respecto a la base, los únicos cambios
son `desktop/` y `.github/workflows/desktop.yml`.

La nueva revisión estática tras la integración no identificó riesgos altos
adicionales. El perfil portátil sigue en 18741 y los flags siguen desactivados.
El asistente de activación de la web no habilita el puente en el lanzador.
Desktop no distribuye la extensión ni configura el JDK 7 opcional. El workflow
de distribución no publica el manifiesto y firma externos: ese paso necesita
un responsable y una clave autorizada. El GO del núcleo no acredita el canal
Desktop.

Se repitieron 37 pruebas Desktop, 51 pruebas Node de la extensión y el
preflight de 102 patrones únicos. La ejecución completa de los mutantes
corresponde a #200. El diagnóstico de `scripts/dev` mantuvo los mismos
resultados. Se repitieron Orca, el recorrido de teclado y la identidad de
ventana en los tres motores. Paquetes de prueba construidos desde `f4bf76f`:

| Archivo de laboratorio | SHA-256 |
|---|---|
| `algora-1.2.0-desktop.206.tar.gz` | `81b4772848895435cd951e050cb6460d5323e8c0f6a4ce3094dbb2a7b4846ac4` |
| `algora-1.2.1.tar.gz` | `1575f98e9e5ffc89ee307ec0ad26accd27d3c1bed644f7c76bb233a4131e5794` |

El seguimiento de la CI del último commit y las repeticiones se registra
en #205. Las referencias a #200 pendiente en las secciones históricas
corresponden al estado previo a esta integración.

## Continuación de #206 desde 89166e8 · 29-12-2026

**NO-GO estable.** La [CI inicial](https://github.com/ifonlob/Algora/actions/runs/52595022257)
pasó sus siete comprobaciones. Se incorpora `.github/workflows/desktop.yml`
con CI propia de recuperación, integridad y empaquetado. La rama sigue sobre
`b178695`; `origin/develop` avanzó a `1269d198` con #208 y #200 seguía abierta.
No se integró esa base. Los apartados históricos siguientes describen el
primer candidato y no sustituyen esta reevaluación.

### Pruebas y fallos inducidos

Reproducción en [README.md](README.md). La batería local de 37 pruebas
incluye procesos concurrentes contra el bloqueo, permisos, enlaces,
integridad, propietario de procesos, cancelación, selector y reparación.
Las 50 pruebas Node de MV3 pasaron sin modificar la extensión.

- `test_recovery.py`: salida abrupta del proceso hijo en siete puntos de
  instalación y registro; reintento de instalación. Doce cortes por dirección
  en actualización y rollback: apertura de base, servidor original, JSON,
  volcado, creación, restauración, comparación, migración, salud, cierre,
  publicación del selector y réplica. Servicios sustituidos, archivos y
  procesos reales. Antes de la confirmación se conserva la selección previa;
  después se reconstruye la réplica desde el registro confirmado. Se simula
  también el corte tras apartar una extracción dañada.
- `integration.py`: PostgreSQL 17 y procesos reales, V19→V23. SIGKILL del
  supervisor desechable tras ejecutar Flyway sobre la copia y antes de
  confirmar el cambio. Se recuperaron los servicios por pidfd; V19 y la
  solución original continuaban intactas. La migración posterior pasó.
  Una transacción breve de arranque provocó un rechazo conservador en un
  ensayo anterior; ahora se espera a la inactividad con reintentos acotados.
- `signed.py`: dos JAR V23 diferentes, prueba local `1.2.1` construida desde
  `89166e8`, SHA-256 `5fc6ee22894fd4819644ac65c0fddee7e4cb6962df3d646681b8c5ccd68f5bbb`.
  Claves Ed25519 efímeras reales y GitHub simulado. Rechazos: firmante
  desconocido, firma inválida, tarball alterado, CI fallida, SHA de CI
  distinto, protocolo, plataforma o versión incompatibles y falta de
  certificación. Actualización correcta y vuelta al primer JAR conservando
  una revisión creada después de actualizar. No se creó tag ni release.
- `smoke.py` y `wayland.py`: arranque real con tres perfiles y los mismos
  identificadores del ensayo inicial. `dock.py`: dos aperturas del favorito
  tras reiniciar solo un panel dentro de cosmic-comp anidado en Xvfb.
  Se sembró la lista de favoritos privada y se comprobó el icono y `Exec`
  mediante un testigo. Algunos applets auxiliares registraron errores de
  entorno en la sesión mínima. No se probó anclaje por menú ni reinicio
  personal. [Evaluación de mantenimiento y Orca](WCAG.md).

### Red y diagnóstico de #125

Con `strace -f -qq -e trace=connect -o "$TMPDIR/connect.log"` delante de
`python3 desktop/smoke.py ...`, Chrome abrió conexiones externas inicialmente
incluso con `--disable-background-networking`. Se limitó la resolución de
nombres en el perfil y se eliminó el chequeo automático sin consentimiento.
En la repetición no hubo conexiones externas establecidas en los procesos
trazados. Chrome intentó comprobar ruta IPv6 hacia `2001:4860:4860::8888`,
con resultado `ENETUNREACH`. No se afirma ausencia de intentos ni se cubren
con ese trazado daemon Docker, otros motores, systemd o un host con IPv6
operativo. La imagen ya estaba disponible. Cero trabajos de importación
en base nueva, sin consultas WS, cuentas ni envíos al juez.

`dev_probe.py` usó `scripts/dev` real y observó las cabeceras salientes de Vite
con `diagnostics_channel`, sin sustituir el proxy ni alterar el filtro. Ficha
595: API directa 200; proxy con `same-origin` y Origin web o ausente 200.
Host saliente `127.0.0.1:29872`, Origin `http://127.0.0.1:29871` si se envía.
`same-site` directo y por proxy, Host incorrecto y Origin con puerto ajeno
devolvieron 403 `solo_local`. [Coordinación en #125](https://github.com/ifonlob/Algora/issues/125#issuecomment-8197596159).
Para atribuir la causa original falta capturar ese trío de cabeceras y los
puertos efectivos durante el fallo, sin secretos.

### Nueva auditoría independiente

Tres lecturas del agente revisor, sin ejecutar servicios. Primera: fallos
de drenaje, publicación tardía de identidad, recuperación dependiente del
paquete y aceptación de réplica obsoleta. Correcciones: conservación de
identidad ante incertidumbre, intención previa para Compose, compuerta de
ejecución que espera el registro de cada hijo, instantánea independiente
de Compose, marcador de formato y registro confirmado. También se restringieron
las redirecciones y se añadieron puntos de cancelación.

En la segunda lectura se detectaron pérdida simultánea de selectores y
reparación con PostgreSQL preexistente y JAR dañado. Se rechazó el alta
automática con marcadores previos y se extendió la instantánea a PostgreSQL
preexistente sin asumir su parada. La tercera lectura confirmó el cierre
estático de ambos casos. Las pruebas específicas pasaron; la segunda usa
un hijo real y Compose/SQL simulados. No constituye certificación forense.

### Requisitos de la ronda previa a la integración

1. **Humano o anfitrión desechable:** reinicio completo y pérdida de energía,
   anclaje real desde el menú y asociación con ventana tras volver a entrar,
   revisión sensorial de accesibilidad y comprobación de red con IPv6 y los
   tres navegadores. No se autorizó reiniciar la sesión del propietario.
2. **Autorización específica:** identidad y emparejamiento MV3 de extremo a
   extremo, sin ampliar G1 ni permisos. Recoger evidencia original del 403.
3. **Tras #200 y certificación transversal:** verificar la referencia definitiva,
   integrarla en `feat/algora-desktop`, resolver conflictos, revisar versiones de
   esquema, puerto y contratos y repetir la matriz y CI sobre ese SHA. Verificar
   la clave por canal independiente y dos entregas reales de CI firmadas.
   No marcar lista ni fusionar #206 antes de la aprobación.

## Historial del primer candidato 89166e8

**29 de diciembre de 2026 · NO-GO estable.** Base remota verificada:
`b17869576cc244959106ff09bee41a7c1423ca59`. Worktree `Algora-desktop`,
rama `feat/algora-desktop`. Sin `AGENTS.md` versionado en la base. El alcance
del cambio es `desktop/`. La inspección inicial localizó la PR #204 y las
tareas #198, #199 y #200 en curso. Registrada la observación del 403 en
[#125](https://github.com/ifonlob/Algora/issues/125#issuecomment-8196427159).

## Evidencia reproducible

Comandos de reproducción y prerrequisitos en [README.md](README.md).
Anfitrión: Pop!_OS 26.04, COSMIC/Wayland, Docker Compose 2.40.3,
Java 21.0.13.1, OpenJDK 17.0.21.1 extraído en un directorio temporal,
PostgreSQL 17.12. La máquina no tenía OpenJDK 17 instalado globalmente.
No se instalaron paquetes del sistema, no se reinició la sesión personal
ni se utilizaron sus soluciones. Las pruebas Docker eliminan únicamente
el proyecto con secreto recién generado en su HOME temporal.

| Comprobación | Evidencia y límites |
|---|---|
| TDD | Primera ejecución de `test_desktop.py`: módulo ausente. Segunda: faltaba `latest`. Resultado posterior: 15 pruebas superadas. |
| Construcción local | `algora-1.2.0-desktop.205.tar.gz`, SHA-256 `8ce1c68b822f85de3bdf19a56bf7a195b75f6afca1fd0cf68873931b7f925393`. No es una release. |
| Instalación | Kit extraído fuera del checkout, alta y baja GTK, reinstalación, protección de entradas ajenas y `desktop-file-validate`. SVG original y ocho tamaños PNG. |
| Sesión | `smoke.py`: Chrome en modo aplicación con URL real, perfil temporal, exclusión mutua, API y los tres perfiles del runner. El test termina su propio navegador. |
| Wayland | `wayland.py` con Chrome, Brave y Chromium de Playwright 1260. `xdg_toplevel.set_app_id`: `chrome-127.0.0.1__-Algora`, `brave-127.0.0.1__-Algora`, `algora`. La prueba anterior con `about:blank` daba un falso positivo y se sustituyó por HTTP. |
| Restauración | `integration.py`: tarball oficial 1.1.1 validado con SHA-256 publicado, revisión MANUAL sintética, JSON y volcado, restauración y comparación de tablas, V19→V23, persistencia tras reiniciar servicios. |
| Interrupción | Excepción inducida antes de migrar: selector intacto. Se rechazó el retorno incompatible a V19. Se ejercitó una reversión V23 con copia de la base actual y el mismo paquete; falta otro binario V23 certificado. |
| Seguridad local | Ficha cargada por mismo origen; `same-site` devolvió 403 `solo_local`. La causa de la incidencia inicial a través del entorno de desarrollo sigue abierta. |
| Actualizador | Firma Ed25519 real con par efímero; CI, metadatos de release y descarga simulados. Fallos de firma, CI, digest, conectividad y apertura de puerto cubiertos. Sin publicación ni sustitución de claves. |
| Puente | 50 pruebas Node superadas. No se modificaron manifiestos, scripts de emparejamiento, permisos ni backend. Sin cuenta, envíos ni consultas WS. |
| Accesibilidad | Nueve botones GTK con etiqueta y foco comprobados en mantenimiento. Falta evaluación WCAG 2.2 AA completa, lector de pantalla y ampliación. |

Durante el primer ensayo prolongado se cambió la plantilla del acceso de
escritorio y el desinstalador se negó a retirarla. Se añadió inventario
de hashes propios y se repitió la prueba. El ensayo inicial de Brave
retenía una tubería de diagnóstico; ahora el test usa un archivo temporal.

Al probar una actualización antes de abrir por primera vez, el guardia de
operaciones pendientes abortó la actualización: el importador nativo había
iniciado `STARTER` automáticamente. Los ensayos iniciales heredaban ese valor
por defecto y hubo descargas de fichas públicas (el registro de 1.1.1 confirmó
22 fichas). Se fijó `RETOLAB_LOAD_SAMPLES=false`, como en `scripts/ci/upgrade.py`,
y se añadió la aserción de cero trabajos de importación. Se conserva el catálogo
incluido en el JAR y la importación explícita de la aplicación.

## Informe de revisión independiente

Dos pasadas de revisión estática por un segundo agente en modo lectura.
No ejecutó la batería ni certificó el candidato. Los resultados de ejecución
anteriores corresponden al agente implementador. Resumen de los dictámenes:

1. **Primera pasada.** Riesgos altos: Bash podía dejar hijos, se reutilizaban
   extracciones sin nueva validación y faltaba el procedimiento de firma.
   Riesgos medios: espera indefinida, gestión doble de Compose, acumulación de
   copias y promoción bloqueada de una candidata a su misma versión estable.
2. **Segunda pasada.** Confirmó la gestión directa de procesos, la separación
   de Compose, la comprobación de archivos y la promoción. Mantuvo el
   **NO-GO** por señales y esperas, recuperación de instalaciones dañadas,
   inicialización previa a Flyway, retención y acreditación externa pendiente.
3. **Cambios posteriores del implementador, sin tercera auditoría:** propagar
   la interrupción durante la búsqueda, drenar antes de solicitar el cierre
   del navegador, acotar la espera de los hijos propios, permitir registros y
   desinstalación con selector corrupto, comprobar la existencia de tablas
   antes de consultar trabajos. Se añadieron pruebas de interrupción,
   terminación resistente y desinstalación dañada.

### Riesgos y reanudación

- Si el estado crítico no se resuelve, la espera puede continuar tras el
  aviso. Tampoco se fuerza la salida de un navegador que aún no ha cerrado.
  Probar señales reales con operaciones en curso, pérdida de energía y
  reinicio del equipo en un anfitrión desechable. El bloqueo residual del
  perfil requiere revisión manual. No se garantiza recuperación automática
  tras SIGKILL.
- Una instalación dañada se bloquea por integridad. Se pueden abrir los
  registros y retirar el lanzador; reparar los binarios requiere intervención.
  No se purgan copias ni bases históricas o fallidas automáticamente.
- Falta comprobar anclaje persistente en el dock tras reiniciar y validar
  identidad y emparejamiento MV3 de extremo a extremo en el perfil definitivo
  bajo el protocolo autorizado. No reutilizar IDs o autorizaciones por inferencia.
- Esperar a #200 y a la certificación transversal. Volver a verificar
  `origin/develop`, integrar la base certificada únicamente en la rama
  Desktop, revisar contratos, resolver conflictos y repetir todas las pruebas.
  Acreditar dos entregas compatibles firmadas y la procedencia de la clave.
  No promover el borrador ni publicar hasta obtener el visto bueno.

## Preparación de estable · revisión del 30 de diciembre de 2026

Alcance de las dos primeras lecturas independientes: cambios posteriores a
`0833335`, incluida la revisión de `07b3879`. Evidencia y límites de cada
artefacto en [LAUNCH.md](LAUNCH.md). Sin autorización de producción.

1. La primera lectura detectó la posible apertura de un volumen vacío,
   falta de materiales de recuperación y de comprobación posterior a Flyway,
   incompatibilidad RC en KVM y falta de vinculación del acta. La segunda
   confirmó las correcciones y la eliminación del reenvío del puerto.
2. La segunda señaló un bloqueo si muere Spring, la falta de acreditación
   del clúster al recuperar, la omisión de `tutoring` al drenar y la falta
   de comparación de secuencias después de Flyway. Se han añadido comprobaciones
   y roles de hijos. Con solo el runner acreditado, puerto API libre y cero
   clientes ajenos, se permite reiniciar para que Spring resuelva el trabajo
   interrumpido. Un clúster distinto impide completar la recuperación.
3. Ensayo local en proyecto Compose sintético: fallo de `ALTER TABLE` en V20,
   transacción revertida; SIGKILL del supervisor tras Flyway, V19 intacta;
   SIGKILL de Spring y fila sintética `RUNNING`, retirada del runner y
   `FAILED` al reiniciar. Datos, preferencias y modelos reconciliados tras
   retorno compatible. Se probó la lógica del invitado en el host aislando
   HOME, proyecto y puertos; la acreditación KVM se registra por separado.
4. Recuperación del selector probada sobre ficheros temporales: hash externo
   del inventario, tres archivos privados, rechazo de destino existente,
   inventario diferente y volcado modificado. La herramienta solo prepara
   una copia para inspección. No restaura datos en una instalación activa.
5. La tercera lectura confirmó las cuatro correcciones y señaló la posible
   adopción de un motor ya activo tras un primer arranque interrumpido.
   Se bloquea la apertura completa, conservando la intención de Compose;
   dos intentos consecutivos deben fallar sin adoptar ni detener el clúster.

Pendientes: revisión del SHA RES definitivo y del conjunto final de entrega,
aceptación de los bytes del tag, autorización independiente de las claves,
firma, distribución y comprobación humana en COSMIC del candidato definitivo.
