# 7. Pruebas

## Estrategia de pruebas

«Hecho» significa verificado, no escrito. El comando de referencia es:

```bash
scripts/task check   # Maven verify + build web + revisión del diff
```

Se elige la prueba más pequeña que observe el requisito. Ante un defecto reproducible, se comprueba primero que falla por la causa esperada y luego que el mismo caso pasa.

Se utilizan dobles para ordenar respuestas y simular desconexiones; PostgreSQL 17 real para restricciones, carreras y rollback; Chromium para coordinación entre pestañas; y el sandbox para límites y limpieza efectivos. Para fechas y estados asíncronos, se fija el reloj o las filas y se esperan eventos, no pausas arbitrarias.

Los cambios visuales se completan con ambos temas, teclado, foco y anchuras representativas según los criterios de diseño (`DESIGN.md` §26).

## Alcance de los jobs de CI (Algora CI)

El pipeline `.github/workflows/ci.yml` ejecuta cinco jobs y el **CI Gate** exige el éxito de los cinco; una omisión o cancelación no es un aprobado.

| Job | Qué comprueba |
|---|---|
| Backend CI | Compilación y suites Maven, incluidas pruebas con PostgreSQL de Testcontainers |
| Frontend CI | TypeScript, build Vite y auditoría npm de producción (umbral alto/crítico) |
| Documentación y seguridad | Enlaces relativos, detección de material privado versionado (`scripts/ci/publication.py`), ShellCheck, comprobación de scripts con Git desechable y `gh` simulado |
| Runner Static CI | Sintaxis del runner (`py_compile`, `dash -n`) e inventario de capacidades de la VM (no certifica aislamiento) |
| PostgreSQL 17 y Playwright | Aplicación y navegador reales con datos sintéticos, red de solo loopback y dobles controlados donde corresponde |

## Pruebas unitarias (backend, Maven/JUnit)

Ejecutadas con `./mvnw --batch-mode --no-transfer-progress -DfailIfNoTests=true verify` en `backend/`. Incluyen:

- Comparación: CRLF se normaliza a LF según `lf-exacto-v1`; espacios, Unicode y salto final son significativos.
- Persistencia y copias: restauración no modifica revisiones históricas ni borra otros lenguajes; relaciones inválidas, escrituras con generación antigua, fallo sin escrituras parciales. `RestorationTest` cubre formatos antiguos, anclas Elo portables en v5 y rechazo de copias sobre límites de filas y bytes.
- Catálogo: `Importer*Test`, `CatalogCoverageInventoryTest` y `ClassificationReviewTest` sin depender de un recuento en vivo.
- Aprendizaje: bordes de 60/30 días, revisiones distintas, evidencia deduplicada, autonomía y repaso posterior. Los fallos de infraestructura y la evidencia no elegible no se convierten en negativos.
- BKT, Elo, FSRS e híbrido: verifican reglas y reconstrucción mecánica, **no** calibración, paridad con bibliotecas de referencia ni eficacia pedagógica.

### Núcleos algorítmicos probados de forma aislada

- `Bkt`: predicción y actualización con acierto/fallo; rechazo de probabilidad cero; tolerancia ≤1e-6 en el vector sintético de referencia.
- `Elo`: actualización `R'=R+K(S−E)`, anclas por nivel, primera oportunidad por problema.
- `Fsrs7`: replay desde valoraciones explícitas, guarda anti-NaN, inicialización `initState`.
- `Hybrid`: score renormalizado `Σ(w·f)/Σ(w)`, factor ausente vs cero observado, desempate estable.
- `PrerequisiteGraph`: Kahn topológico, detección de ciclos, readiness por prerrequisito.

## Pruebas de integración (PostgreSQL 17 real)

Ejecutadas contra PostgreSQL 17 con Testcontainers en el job Backend CI, y reproducibles localmente con una base desechable.

| Fixture / prueba | Qué verifica |
|---|---|
| `persistence.py` | Protección de un plan como único dato personal, carrera entre guardar y restaurar, cambio de generación e historial |
| `catalog-fixture.sql` + Playwright | Filtrado y paginación, editor y recuperación, tutor, práctica, decisiones adaptativas y plantillas por esquema |
| `learning-chronology.sql` + `learning-chronology.sh` | Fechas y evidencias controladas frente al dashboard real: un repaso anterior no consolida; el posterior solo cuenta si cumple los demás requisitos |
| `run_snapshot.py` | Runner HTTP controlado: orden de respuestas, atribución tardía a código/pruebas/perfil originales, comparación, truncamientos, errores, separación del veredicto oficial (no ejecuta compiladores) |
| `JobRecoveryTest` | Recuperación de trabajos persistidos en el backend tras interrupción |

## Pruebas E2E (Playwright + Chromium)

El job **PostgreSQL 17 y Playwright** levanta Spring y la web compilada; Flyway aplica el esquema. Chromium usa un worker y CI no reintenta. Algunos casos interceptan HTTP para controlar fallos o respuestas; el catálogo sembrado no prueba descargas de la fuente oficial.

Ejemplo de prueba dirigida (ficha inicial #149, sin proveedor activo):

```bash
RETOLAB_E2E_URL=http://127.0.0.1:5174 npm --prefix frontend run test:e2e -- \
  tests/ci-tutor.spec.ts --grep 'la pista local' --retries=0
```

Las capturas de prueba sintética fallida se conservan como artefacto (`e2e-sintetico-*`, retención 2 días).

### Reproducción local del job de integración

En una VM Linux desechable con Docker, `ip`, `jq`, `curl`, `nsenter`, `setpriv`, `psql` y `pg_isready`:

```bash
(cd backend && bash mvnw -B -DskipTests package)
(cd frontend && npm ci && npm run build && ./node_modules/.bin/playwright install --with-deps chromium)

db=$(docker run -d --network none --tmpfs /var/lib/postgresql/data \
  -e POSTGRES_DB=algora_ci -e POSTGRES_USER=algora_ci -e POSTGRES_PASSWORD=ci-only \
  postgres:17-bookworm@sha256:1eff563f6c868b9b433566e9f3cf6e5c79fbd3b95bf70ec7277d376cdbfc50d7)
trap 'docker rm -fv "$db" >/dev/null' EXIT
pid=$(docker inspect --format '{{.State.Pid}}' "$db")
sudo nsenter --net="/proc/$pid/ns/net" -- \
  setpriv --reuid="$(id -u)" --regid="$(id -g)" --clear-groups --no-new-privs \
  env -i HOME="$HOME" PATH="$PATH" CI=true bash scripts/ci/browser.sh
```

El script `scripts/ci/browser.sh` rechaza redes distintas de loopback y bases que no estén vacías o no sean PostgreSQL 17.

## Pruebas de concurrencia

- Carrera entre guardar y restaurar (`persistence.py`): cambio de generación e historial.
- Doble cierre secuencial o concurrente de sesión: `learning_observation` con unicidad por `session_id` y `ON CONFLICT DO NOTHING` garantizan una sola fila.
- Proyección híbrida en transacción `REPEATABLE READ`: si una proyección concurrente invalida la transacción (`SQLSTATE 40001`), se repite con una foto nueva, hasta tres intentos.
- Índices parciales que garantizan una sesión activa global y una sin terminar por `(problem_id, review)`.
- Bloqueo exclusivo de workspace que comprueba la activa esperada y agrupa pausa, apertura o reanudación y eventual vínculo en una transacción; un fallo revierte la pausa.

## Pruebas de seguridad

- Consentimiento por consulta del tutor: cambiar código, lenguaje, adjunto o preferencias exige confirmar de nuevo; revocación, respuesta estructurada inválida y rechazo de propuesta obsoleta.
- Claves de IA: solo en memoria del backend o servidor, nunca en copias ni en el navegador; destino mostrado antes de guardar.
- Aislamiento del sandbox: sonda `scripts/verify-sandbox.py` comprueba `memory.max` y `pids.max`, cancelación HTTP, apagado ordenado (`SIGTERM`), recuperación tras `SIGKILL` del runner, retirada de descendientes, unidad, cgroup y temporales, namespace de red separado, montajes de solo lectura y entorno sin herencia de secretos.
- El job Runner Static CI no ejecuta soluciones ni certifica aislamiento; la sonda real requiere una VM compatible (namespaces, systemd de usuario, cgroups delegados).
- Detector de publicación (`scripts/ci/publication.py`): detecta patrones de material privado versionado en los commits salientes.
- No se devuelven stack traces ni detalles internos al cliente en producción.

## Pruebas de propiedades y regresión

Se conservan casos de regresión pequeños, semillas reproducibles y un oráculo independiente:

- **BktSynthetic** (semilla fija `60320261211`): 4 perfiles con salto brusco 0.20–0.30 → 0.80–0.90 y 1 plano 0.35. Solo para pruebas; no se cablea a ningún endpoint.
- ReviewSimulation: perfiles sintéticos con semilla fija, comparación de intervalos fijos frente a FSRS-7 puro.
- Evaluación comparada BKT (R-603): Brier y log loss de predicciones emitidas antes de observar el resultado; línea base con suavizado Laplace (1,1); soporte mínimo `MIN_SUPPORT=30` y ambas clases; sin soporte, métricas `null` y veredicto `INSUFFICIENT_SUPPORT`.

## Resultados reproducibles

### Primera ejecución pública de CI

Pasó sus seis jobs en la revisión `38447fb`. La VM no pudo crear los namespaces de la sonda y no acreditó ejecución de soluciones. La preparación de distribución produjo un artefacto con checksums del tar y de sus archivos internos.

### Resultados de referencia (no acreditan el estado actual)

- En un host compatible, la sonda real compiló y ejecutó muestras de los tres lenguajes; cancelación y `SIGTERM` retiraron procesos, unidad, cgroup y temporales.
- En PostgreSQL 17 y Chromium se comprobó recuperación del borrador, restauración con revisión nueva, protección del plan y de pestañas antiguas, y cambio entre recomendaciones sin perder el borrador ni duplicar elecciones.
- Superar muestras locales no equivale a una aceptación oficial del juez.

## Matriz de trazabilidad requisito → prueba

| Requisito | Pruebas que lo cubren | Tipo |
|---|---|---|
| F-004 Ejecución aislada | `run_snapshot.py`, sonda del sandbox, límites por prueba | E2E / sandbox |
| F-005 Revisiones | `RestorationTest`, `persistence.py` | Integración / unidad |
| F-006 Sesiones | Doble cierre, bloqueo de workspace, índices parciales | Concurrencia / integración |
| F-007 Seguimiento | `learning-chronology.sql`, bordes 60/30 días | Integración |
| F-008 Motor adaptativo | `Bkt`, `Elo`, `Fsrs7`, `Hybrid`, evaluaciones sombra | Unidad |
| F-009 Tutor | `TutorTest`, `ChatProviderTest`, `ci-tutor.spec.ts` | Unidad / E2E |
| F-010 Copias | `RestorationTest`, copias v1–v5, roundtrip | Unidad / integración |
| NF-01 Aislamiento | Sonda del sandbox, Bubblewrap/cgroups | Seguridad / sandbox |
| NF-02 Privacidad | Detector de publicación, claves en memoria, consentimiento | Seguridad |
| NF-07 Accesibilidad | Criterios de diseño §26 (revisión manual + pruebas automáticas) | Verificación visual |

## Cómo informar resultados

Al informar en un PR, indicar revisión, entorno, comandos, fixtures, resultados y limitaciones. Separar éxitos, fallos, omisiones y bloqueos; distinguir servicios reales de dobles. No adjuntar volcados, trazas de datos privados ni credenciales. Vincular al check de la revisión evaluada; los resultados de referencia no acreditan el estado actual.

## Navegación

[Anterior: 06-desarrollo.md](06-desarrollo.md) | [Índice: docs/README.md](README.md) | [Siguiente: 08-despliegue.md](08-despliegue.md)
