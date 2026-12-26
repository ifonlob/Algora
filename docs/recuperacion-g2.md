# Algora 1.2.0 · recuperación del 26-12-2026

**NO-GO.** Candidato de producto `e7e4f99cd31082b1f13332a56c1dfd55ee55df81`.
La rama `recovery/g2-portable` añade herramientas, diagnóstico y pruebas sobre #147. No cambia
el comportamiento del producto. G0 ratificada por el propietario el 26-12-2026 en #148.
Ninguna petición al juez forma parte del ensayo.

## Inventario verificable antes de crear el borrador

`origin` = https://github.com/ifonlob/Algora. `origin/main` = `61b445c` (v1.1.1);
`origin/develop` = `d4a5028`. Entre esos árboles solo cambian CHANGELOG, README y distribución.
El main local estaba en `2ee08eb`; se mantuvo intacto. Se consultaron 13 ramas, los HEAD de
PR, issues, comentarios, revisiones y ejecuciones. `git branch -r --merged e7e4f99` incluye
develop y las siete ramas de la tabla. Son 37 commits sobre develop. No aplicar cherry-picks
ni integrar por separado las ramas apiladas.

Todas abiertas hacia develop, sin draft ni reviews registradas. CI = éxito/omitido en el HEAD;
la omisión es «Invitado real». Los enlaces llevan al CI Gate.

| PR | rama (J = feature/judge-bridge-j) | HEAD | CI | alcance publicado |
|---|---|---|---|---|
| #139 | J07-extension-mv3 | 74c0c97 | [7/0](https://github.com/ifonlob/Algora/actions/runs/51563155469) | MV3, protocolo, simulador |
| #140 | J03-domain | 37cc475 | [10/1](https://github.com/ifonlob/Algora/actions/runs/51563345655) | dominio, V20–22, copia v6, confirmación |
| #141 | J04-ws-adapter | 232c85d | [10/1](https://github.com/ifonlob/Algora/actions/runs/51563717578) | WS, conciliación y parada persistente |
| #142 | J06-local-boundary | 4c26a3f | [10/1](https://github.com/ifonlob/Algora/actions/runs/51563637415) | frontera local, tokens y emparejamiento |
| #143 | J05-ui-d-plus | 4aebaee | [10/1](https://github.com/ifonlob/Algora/actions/runs/51563564494) | D+, procedencia y repaso |
| #146 | J08-completion | 858f900 | [11/1](https://github.com/ifonlob/Algora/actions/runs/51605465975) | integra #139–143, contrato, ajustes, empaquetado y protocolo |
| #147 | feat/judge-bridge-ux-polish | e7e4f99 | [11/1](https://github.com/ifonlob/Algora/actions/runs/51639707987) | sobre #146, popup y UX; intactos SW, submit, permisos y backend |

Otras ramas: `cert/native-x64` d1cf1e6, `cert/x64-107` c0cc5ce, `cert/x64-handoff`
b1d465b y Dependabot Spring Boot 4.2.0 9a63df0 (#50 abierta, 3 checks fallidos).
De 110 PR: 97 integradas, 8 abiertas y 5 cerradas sin integrar (#49, #51, #111–113;
3 drafts cerrados). También constaban fallos en #33, #51 y #112; sin checks #1 y #113.
Repetir con `git ls-remote --heads origin` y
`gh pr list --state all --limit 500 --json number,state,isDraft,baseRefName,headRefOid,statusCheckRollup`.

No apareció trabajo posterior atribuible a Astra High sobre S8 o emparejamiento. No es
posible inferir el contenido de sesiones, auditorías, capturas, scripts ni permisos privados
del otro equipo. Lo recuperable de las herramientas locales procede del padre de la retirada
`89c102b`: `0691dc0ccdd2506fcf786ec7b6712185e1a243fc`. Se extraen AGENTS.md, 23 SKILL.md,
agentes, comandos, inventario y lock bajo `.retolab/g2/historico/`, sin activar configuración
antigua ni reincorporarla al índice. Prima la documentación del candidato para Judge Bridge.

## Arranque desde un clon completo

Linux Debian/Ubuntu, usuario normal con systemd de usuario, cgroups v2, Bubblewrap,
Docker local, Python 3.10+, Java 21, Node 22.12/24, npm, GCC/G++, cabeceras, Git, tar,
sha256sum. Para probar extensiones: sesión gráfica y Brave; Chromium Playwright no certifica
Google Chrome. El wrapper Maven, npm, Playwright, Docker y APT pueden requerir red de distribución.

```bash
git fetch origin
git worktree add --detach ../Algora-G2 origin/fix/history-and-session-regressions
cd ../Algora-G2
python3 scripts/g2.py prepare
python3 scripts/g2.py start
python3 scripts/g2.py status
python3 scripts/g2.py package
```

Usar worktree nuevo sin `.env`. `prepare` recompila y reinstala dependencias locales; si falta
OpenJDK 17 descarga y extrae los dos paquetes headless con APT sin sudo. `start` usa systemd
de usuario y PG17 Docker en tmpfs con secreto aleatorio y puerto loopback asignado por Docker.
No se ejecuta Compose. Se detectó 55432 ocupado y se dejó intacto. API 8741 o 18741 según
disponibilidad; si ambos están ocupados se aborta. Web 5173 o puerto libre; runner aleatorio.
URLs de este ensayo: http://127.0.0.1:5173/#/ajustes y http://127.0.0.1:8741/api/v1/services.
Comprobar siempre `status`. `python3 scripts/g2.py stop` destruye solo la base desechable y
detiene sus unidades. Ejecutarlo antes de quitar el worktree. El laboratorio mantiene
`assist=false`, `lookup=false`, `manual=true`, sin importación de muestras ni IA externa.
No usarlo para datos reales ni borrar una base con una parada pendiente.

ZIP verificados tras sincronizar la documentación de G0 en `667a40a` (MV3 0.1.0,
`.retolab/g2/extension/`, runtime versionado, sin tests):

```text
392e144ee328137ba82e47f429375abfbeb1a61e9454dcf3e06ab68f3d1e7663  algora-judge-bridge-native-0.1.0.zip
f0b355f193b125893714a18d1a60290d4b1369c172cf29ae85d8bd2d6442e2aa  algora-judge-bridge-portable-0.1.0.zip
```

## Verificación local y dossier para Astra

Con Docker local y sin variables CI heredadas, desde la raíz del worktree:

```bash
backend/mvnw -f backend/pom.xml '-Dtest=*Judge*,*Backup*' test
python3 -m unittest discover -s runner
node --test extension/tests/*.test.mjs
node extension/tests/popup-ui.spec.mjs
node extension/tests/bridge-mv3.spec.mjs
env -u ALGORA_CI_JDBC_URL -u ALGORA_CI_JAR node extension/tests/real-bridge-contract.spec.mjs
cd frontend
export RETOLAB_E2E_URL=http://127.0.0.1:5173
./node_modules/.bin/playwright test tests/judge-*.spec.ts --retries=0
```

Sustituir la URL por la de `status`. Compilaciones OK; 66/66 backend (incluye seguridad,
403/429 y backup), 38/38 runner, 19/19 Node, 16/16 Playwright Judge. Sondas Bubblewrap
JAVA (JDK 17 --release 7, aproximación), C y CPP. PG 17.12 limpio hasta V22;
en otra base temporal, arranque sucesivo del backend de v1.1.1 y el candidato con el helper
`scripts/ci/upgrade.py:backend`: `19|t` → `22|t` en `max(version::int),bool_and(success)`
de Flyway, misma generación. Sin migraciones antiguas modificadas.

En la recuperación inicial falló `tests/astra-regressions.spec.ts:285` (#144).
Para reproducir ambas regresiones con el candidato acumulado sobre `1568b6c` (#152),
tras `prepare` ejecutar `python3 scripts/g2-regressions.py` desde la raíz.
El script construye una vista temporal y comprueba la generación de cada base desechable.
Usa `editor-samples.sql` con el importador remoto desactivado. Ver [verificación](verificacion.md).

- #144: `POST /official?includeClose=true` devuelve el cierre calculado en la misma transacción.
  Historial exige `CLOSED`, coincidencia de sesión y revisión declarada. Comparar directamente
  con el ID de la revisión final de `/sessions` daría falsos negativos: el cierre crea otra
  revisión con el código enviado. `REPLAY` acredita el registro, sin afirmar un nuevo cierre.
  Se conserva la cautela sobre aprendizaje.
- #145: en `editor_resume`, Inicio ofreció #116 y creó la sesión por `/choice`. Después de
  las cuatro pruebas en `editor_flow`, ofreció #217 ya suspendido y usó `/resume`. Había
  una decisión en ambos casos. Esperar siempre `/choice` causaba el timeout. La regresión
  verifica la ruta exacta según la oferta y las sesiones suspendidas, con la lógica de cambio
  de sesión original.

Brave y Chromium: popup y MV3 normales OK; contrato Spring Boot + PG17 + copia de laboratorio
MV3 con orígenes locales OK, incluido envío simulado en tres lenguajes, CHANGED, sin CE privado,
BORRAR, backup v6, unlink 204→401 y 403 tras reinicio JVM. La prueba reforzada pulsa Vincular,
comprueba borrado del código, badge, STATUS y GET de Algora. Esto no acredita una sesión oficial.

**S8: regresión ordinaria en `origin/fix/judge-s8-immediate`, sobre `6839a48` (#150).**
Usar esta rama al crear el worktree para incluir también la cuota V23 y el retorno a Ajustes.
Desde la raíz, con las dependencias de navegador instaladas:

```bash
node --test extension/tests/*.test.mjs
ALGORA_REQUIRE_BRAVE=1 node extension/tests/bridge-mv3.spec.mjs
```

En el caso 508, CDP detiene el trabajador tras `DELIVER_INTENT`. Con 303 inmediato se
reprodujo el fallo en Chromium: 56 ms desde `submit` hasta el arranque, solo llegó
`SUBMISSION_CANDIDATE` y expiró la espera de `/observed`. La sonda de la copia temporal
anota tiempos, clases de mensajes, presencia de referencia y estados, sin sus valores privados.
Con la corrección, Brave y Chromium recuperaron el diagnóstico incluso sin `SEND_CHANGE_REPORT`.
Con 250 ms se observó también la vía directa. Se prueban `UNCHANGED` y `CHANGED` en ambos
casos: un POST de formulario, un reclamo y un `/observed` con ID, versión e intento esperados,
misma pestaña y época, sin duplicado al recargar. Un evento sintético, un envío cancelado
y una referencia inventada seguidos de navegación directa dejan el candidato sin vínculo.

La [referencia de un solo uso](contraste-tecnico-juez-bridge-sync.md) es visible para el origen.
Si el almacenamiento está bloqueado y se pierde el mensaje, el popup indica conciliación manual.
El envío sigue en manos del usuario. Estos ensayos en loopback no acreditan propiedad del ID ni G1/G2.

**QA de emparejamiento: corregido localmente en `fix/judge-pairing-refresh`, sobre `052a92c` (#149).**
Para recuperar el candidato con esta corrección usar `origin/fix/judge-pairing-refresh` en
el comando de creación del worktree. #146 también usa P2-2 para otros casos. La identidad
histórica del ticket sigue sin confirmar. Desde `frontend` con la URL de `status`:

```bash
./node_modules/.bin/playwright test tests/judge-bridge-settings.spec.ts -g 'QA retorno' --retries=0
```

Antes fallaba a los cinco segundos: al volver a Ajustes seguían «No emparejada» y el código
consumido. Ahora la prueba forma parte de la suite ordinaria. Al recuperar el foco o volver
a estar visible, Ajustes pide el estado al backend local. Se retiran el código, la copia y el
temporizador si la emisión ya no está pendiente. La sesión anterior puede seguir activa mientras
se genera un código nuevo. Se prueban también la sustitución en otra pestaña, la caducidad,
la reemisión y el primer vínculo con un servidor anterior. El contrato de laboratorio comprueba
la referencia de emisión antes y después del canje en el popup MV3 de Brave y Chromium.

## Continuación local: cuota WS V23

La rama `fix/judge-ws-budget-g2` parte de `1a32263` (#148). Para reproducir la corrección,
usar `origin/fix/judge-ws-budget-g2` en el comando de creación del worktree. El laboratorio
anterior en V22 no se actualiza al cambiar de rama. Usar un worktree y una base desechables
nuevos, sin reutilizar procesos o datos personales. No se requiere G1 para los siguientes
tests de loopback y PostgreSQL 17 Testcontainers:

```bash
cd backend
./mvnw -B -ntp '-Dtest=JudgePollerTest,JudgeWsClientTest,Importer*Test' test
```

En V22 se reprodujeron la novena consulta para el mismo ID, una petición prematura de otro
trabajador y dos solicitudes simultáneas. La [norma operativa](juez-oficial-autorizacion-y-operacion.md)
describe la persistencia, límites y consecuencias de un cierre incierto en V23.

| Prueba | Criterio observable en el simulador |
|---|---|
| `repeatedRemoteIdSharesEightReadsAcrossWorkersAndNewIntents` | Diez intentos distintos para el mismo envío producen ocho GET. Los dos últimos quedan en `RECONCILE`, contador local cero. |
| `concurrentWorkersCannotBothSpendTheLastRead` | Tras siete GET, dos trabajadores compiten por el octavo. Solo uno obtiene el turno y no se produce un noveno GET. |
| `newWorkerCannotSpendAnotherSlotBeforeTenSeconds` | Primera petición en JVM hija y respuesta 503. Ya terminada esa JVM, un trabajador nuevo con la misma base no puede consultar a +9999 ms y sí a +10000 ms de reloj controlado. |
| `repeatedRemoteIdCannotReopenFiveMinuteWindowAfterDeletion` | `BORRAR` y restauración mantienen la ventana: al alcanzar cinco minutos el mismo ID no genera otro GET. |
| `abandonedDispatchCannotBeReusedAfterLeaseRecovery` | El vencimiento del lease del intento no recupera una reserva de red de resultado incierto. |
| `catalogAndWsShareAnExclusiveSlotAndSpacingInBothDirections` | Catálogo y WS se excluyen y respetan el intervalo entre ambos. `ImporterPersistenceTest` comprueba la reserva en el transporte simulado del catálogo. |
| `migrationCombinesOlderAttemptsAndPreservesScopeStop` | Migración con IDs duplicados, 4 + 5 lecturas, ventana agotada y 403 previo: contador limitado a ocho, ventana cerrada y parada conservada. |

El ensayo de cuota no certifica el juez real, la pertenencia de un envío ni la coordinación
entre bases diferentes. Las pruebas de #144/#145 se describen arriba.

## Titularidad previa al primer GET

`origin/fix/judge-ws-ownership` parte de `8fc2188` (#151) e incluye las correcciones anteriores.
Antes del cambio, `declaredAccountAndManualIdNeverAuthorizeFirstGet` obtuvo `expected: 0`,
`but was: 1`: se consultaba el ID manual y solo entonces se descubría la discrepancia de cuenta.
La segunda entrada era una observación del puente: el estado del perfil y la URL bastaban
para activar el sondeo. La [norma operativa](juez-oficial-autorizacion-y-operacion.md)
detalla la comprobación previa y la ausencia de una fuente de producción.

Desde `backend`, con Docker y sin configurar bases personales:

```bash
./mvnw -B -ntp '-Dtest=JudgePollerTest,JudgeBridgeApiTest,JudgeSubmissionsTest' test
```

`SimulatedJudgeServer` escucha en `127.0.0.1` y cuenta la petición antes de construir la respuesta.
La fuente simulada es una colección en memoria de las pruebas, sin ruta HTTP para introducir pruebas
de titularidad. Criterios de regresión:

| Caso | Resultado exigido |
|---|---|
| Cuenta declarada y conciliación manual sin fuente; cola de una versión anterior | Cero GET incluso con preferencia previa activa; sin capacidad WS; la cola vuelve a `RECONCILE`. |
| Cuenta ajena, prueba ausente, ID, intento, generación, época, reto o lenguaje distintos | Cero GET y cero consumo de presupuesto. |
| `UNKNOWN`, `CHANGED` o fase inesperada del puente | Sin sondeo automático, incluso con prueba simulada coincidente. |
| Cambio de ID en cola, desactivación, cambio de época o retirada de la prueba antes de reservar | Cero GET, contador local cero y turno disponible. |
| Retirada entre reserva y transporte | Cero GET, turno liberado y débito conservador. |
| Prueba simulada exacta, respuesta `503` y retirada antes del reintento | Un solo GET al simulador; tras la retirada, `RECONCILE`. |

## Paso a G2

Ejecutar `python3 scripts/g2-guide.py` para el recorrido interactivo sin red. Seguir el
[dossier G0/G1 y protocolo](juez-oficial-autorizacion-y-operacion.md), la
[guía de instalación](guia-extension-juez-bridge.md) y el
[contraste técnico](contraste-tecnico-juez-bridge-sync.md). G0 ratificada. G1: texto aportado
por el propietario, pendiente de acreditar procedencia, vigencia y cuotas. Revisar autorización
del operador, límites y vigencia antes de configurar una instancia de ensayo específica;
catálogo no habilita envíos ni WS. Solo después, sesión aportada por el propietario,
Chrome y Brave con Shields, tres lenguajes, D+ y confirmación pedagógica. WS sin cookies:
una petición en vuelo, ≥10 s, ≤8 lecturas/5 min o límites más estrictos. Ante 403/429 parar,
preservar alcance y seguir procedimiento; nunca eludirlo con un laboratorio nuevo.
Registrar solo resultados anónimos; sin sesiones, códigos, IDs, fuentes, volcados ni trazas crudas.
No integrar ni distribuir hasta revisar las correcciones, CI y certificación.
