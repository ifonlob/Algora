# Anexo H — Motor adaptativo: BKT, Elo, FSRS-7, grafo e híbrido

## Ámbito y advertencia de estado

Este anexo documenta el motor adaptativo de Algora tal como está implementado en el repositorio (versión publicada v1.0.0 y rama `develop`). **Todos los componentes son hipótesis explicables sin calibrar empíricamente** (tarea R-607 del roadmap). Algora los muestra como estimaciones experimentales, nunca como dominio certificado. La decisión de incorporación, rechazo o continuidad corresponde a R-607; la validación de utilidad y activación, a R-610/R-611.

Se distingue estrictamente entre:

- **Teoría:** fundamentos, fórmulas y referencias primarias de cada algoritmo.
- **Implementación:** cómo lo codifica Algora (`es.retolab.*`), qué datos consume, qué expone por API y qué limitaciones tiene en esta versión.

Ningún resultado numérico presentado como «de prueba» debe interpretarse como calibración real ni como evidencia pedagógica sobre estudiantes.

## 1. BKT — Bayesian Knowledge Tracing

### 1.1 Teoría

BKT estima la probabilidad de que un estudiante domine un concepto a partir de una secuencia de aciertos y fallos. Modelo clásico de dos estados (sabe / no sabe) de Corbett y Anderson.

Definiciones:
- $P(L_0)$: probabilidad previa de dominio antes de cualquier observación.
- $P(T)$: probabilidad de transición (aprender el concepto entre dos oportunidades).
- $P(G)$: probabilidad de acertar por suposición (guess), sabiendo o no.
- $P(S)$: probabilidad de fallar aunque se seba (slip).

Para una maestría actual $p = P(\text{sabe})$ y un resultado observado $y \in \{0,1\}$ (1 = acierto), la actualización de Bayes es:

$$q = P(\text{sabe} \mid y) = \frac{p \cdot P(y \mid \text{sabe})}{p \cdot P(y \mid \text{sabe}) + (1-p) \cdot P(y \mid \text{no sabe})}$$

con:

- Si $y = 1$ (acierto): $P(1 \mid \text{sabe}) = 1 - S$, $P(1 \mid \text{no sabe}) = G$.
- Si $y = 0$ (fallo): $P(0 \mid \text{sabe}) = S$, $P(0 \mid \text{no sabe}) = 1 - G$.

Luego se aplica la transición de aprendizaje:

$$p' = q + (1 - q) \cdot T$$

La predicción del siguiente intento, antes de observar su resultado, es:

$$\hat{p} = p(1 - S) + (1 - p)G$$

Parámetros finitos en $[0,1]$; un resultado de probabilidad cero (denominador nulo o $q$ no finito) se rechaza al actualizar, sin tocar el estado.

Referencias primarias:
- Corbett, A. T. y Anderson, J. R. «Knowledge tracing: Modeling the acquisition of procedural knowledge». *User Modeling and User-Adapted Interaction*, 1994. https://doi.org/10.1007/BF01099821
- pyBKT, artículo v2 (referencia de implementación, sin dependencia de Python en Algora). https://arxiv.org/abs/2105.00385v2

### 1.2 Implementación en Algora

Clase pura `es.retolab.Bkt` (sin BD, sin aleatoriedad, sin efectos laterales). Política `bkt-v1`.

- `replay(observaciones)` devuelve la serie de estados posteriores en orden `(finished_at ASC, session_id ASC)`.
- Actualización solo sobre observaciones `learning_observation` con `decision = 'INCLUDED'`, `classification_status = 'REVIEWED'`, concepto no nulo y categoría `AUTONOMOUS_SOLVED` o `ASSISTED_SOLVED` (outcome correcto). `REVIEW` se excluye (mide retención, no aplicación nueva). Todo `EXCLUDED` se excluye: en la política v1 no existen negativos fiables (un fallo de compilación o sin testigo nunca es un «fallo» BKT).
- Persistencia derivada: migración V10 añade `bkt_shadow_snapshot` (maestría, nº de observaciones aplicadas, aciertos, última observación, parámetros JSONB, `computed_at`) por `(concepto, policy_version)`. Es una caché reconstruible: `recompute(concepto)` replaya desde las observaciones y hace upsert solo si hay observaciones elegibles; con n=0 no persiste nada y borra un snapshot previo. La caché no entra en la copia v3 y se descarta al borrar/restaurar.
- Endpoint: `GET /api/v1/learning/bkt/shadow?concept=…` (solo lectura, foto de solo lectura, `mode: shadow`, `calibrated: false`). Sin concepto enumera solo los que tienen observaciones elegibles, hasta 200.

### 1.3 Parámetros reales (vector de prueba, no calibrado)

Vector sintético de referencia `(L0, T, G, S) = (0.30, 0.15, 0.20, 0.10)`:

| Magnitud | Valor |
|---|---|
| Predicción inicial $\hat{p}$ | 0.41 |
| Maestría tras acierto | 0.709756 |
| Maestría tras fallo | 0.193220 |
| Tolerancia en pruebas | ≤ 1e-6 |

Estos valores aparecen etiquetados como «sin calibrar» en código y en la API. La calibración con datos reales es R-603.

### 1.4 Pseudocódigo (núcleo puro)

```
function predict(p, S, G):
    return p * (1 - S) + (1 - p) * G

function update(p, y, S, G, T):
    if y == 1:
        likelihood_know = 1 - S
        likelihood_not = G
    else:
        likelihood_know = S
        likelihood_not = 1 - G
    num = p * likelihood_know
    den = num + (1 - p) * likelihood_not
    if den == 0 or not finite(num/den):
        reject update   // probabilidad cero
    q = num / den
    return q + (1 - q) * T

function replay(observations, L0, T, G, S):
    p = L0
    states = []
    for obs in observations ordered by (finished_at, session_id):
        states.append(predict(p, S, G))  // predicción antes de observar
        p = update(p, obs.y, S, G, T)
        states.append(p)                 // estado posterior
    return states
```

### 1.5 Limitaciones BKT (R-607)

- Con los datos actuales (monousuario, pocos retos clasificados, escasas observaciones elegibles) solo hay actualizaciones por acierto; no hay clase de fallo evaluable.
- No hay intervalos de confianza en v1; un solo estudiante y parámetros sin calibrar impiden afirmar eficacia.
- El factor de grafo queda diferido y sin peso en el híbrido (`deferredFactors`).

---

## 2. Elo — rating personal frente a dificultad

### 2.1 Teoría

El Elo estima el nivel de un estudiante frente a la dificultad de cada reto. Para un rating $R$ del estudiante y una dificultad $D$ del reto, la esperanza de acierto es:

$$E = \frac{1}{1 + 10^{(D - R) / 400}}$$

Tras observar un resultado $S \in \{0,1\}$ (1 = acierto, 0 = fallo), el rating se actualiza:

$$R' = R + K \cdot (S - E)$$

con $K$ el factor de ajuste. Cálculo con la forma logística equivalente para evitar desbordamiento de la exponencial; con diferencia extrema, $E$ satura a 0 o 1 en `double` (nunca fuera de $[0,1]$).

Referencias primarias:
- Klinkenberg, S. y cols. (adaptaciones educativas de Elo). https://doi.org/10.1016/j.compedu.2011.02.003
- Pelánek (2017). https://doi.org/10.1016/j.compedu.2016.03.017

### 2.2 Implementación en Algora

Clase pura `es.retolab.Elo` (sin BD, sin aleatoriedad). Política `elo-v1`.

- Parámetros: $K = 32$, rating inicial 1200, anclas por nivel revisado 1–5 de 800/1000/1200/1400/1600. Espaciado uniforme de 200 puntos (hipótesis inicial declarada); nivel 3 anclado en el rating inicial.
- Elegibilidad: solo la primera oportunidad candidata por problema actualiza, en orden `finished_at, session_id`. Categoría `AUTONOMOUS_SOLVED`/`ASSISTED_SOLVED` ($S=1$); `REVIEW` nunca actualiza; `EXCLUDED` nunca actualiza.
- Anclas: tabla `elo_anchor` (V11) conserva asignación histórica de nivel y dificultad por `(problema, clave de huella, política)`. La clave de huella prefiere `classification_version` (hash del JSON completo, nivel incluido); solo sin ella usa `reviewed_source` y, en última instancia, `classification_source_version`. El nivel se deriva de la clasificación revisada vigente solo si lo congelado liga ese nivel; sin coincidencia, la oportunidad es «sin ancla» y no se inventa dificultad.
- Caché retirada: `elo_shadow_snapshot` de V11 queda por compatibilidad de esquema; ya no se lee ni se publica.
- Endpoint: `GET /api/v1/learning/elo/shadow` (recalcula sobre foto PostgreSQL `REPEATABLE READ READ ONLY`, sin fijar anclas ni escribir caché). `mode: shadow`, `calibrated: false`, `policyVersion: elo-v1`.

### 2.3 Parámetros reales (hipótesis sin calibrar)

| Parámetro | Valor |
|---|---|
| $K$ | 32 |
| Rating inicial | 1200 |
| Ancla nivel 1 | 800 |
| Ancla nivel 2 | 1000 |
| Ancla nivel 3 | 1200 |
| Ancla nivel 4 | 1400 |
| Ancla nivel 5 | 1600 |
| Banda de éxito hipotética | 0.60–0.80 (inclusive) |

La banda 0.60–0.80 es una hipótesis; se muestra soporte y se declara estimación insuficiente para retos sin clasificar. El volumen nunca ancla.

### 2.4 Pseudocódigo

```
function expected(R, D):
    return 1 / (1 + 10^((D - R) / 400))   // forma logística equivalente, sin desbordar

function update(R, S, D, K):
    E = expected(R, D)
    return R + K * (S - E)

function replay(opportunities, R0, K):
    R = R0
    for opp in opportunities ordered by (finished_at, session_id):
        if opp.first_for_problem and opp.category in {AUTONOMOUS, ASSISTED}:
            R = update(R, opp.S, opp.D, K)
    return R
```

### 2.5 Limitaciones Elo (R-608)

- No hay datos poblacionales en un uso monousuario con que calibrar $K$, anclas ni dificultades por reto; cambiarlos exige una política nueva y versionada.
- Sin observaciones cruzadas no se identifica dificultad poblacional.
- Un rating con pocas aplicadas es un número sin interpretar; el experimento es no concluyente.

---

## 3. FSRS-7 — repetición espaciada

### 3.1 Teoría

FSRS-7 (Free Spaced Repetition Scheduler v7) modela la probabilidad de recordar un ítem tras un tiempo $t$ dado su estabilidad $S$ y dificultad $D$:

$$P(\text{recordar} \mid t, S, D) = e^{-t / S \cdot w(D)}$$

donde $w(D)$ es una función de dificultad. Tras cada valoración $r \in \{1,2,3,4\}$ (`AGAIN`/`HARD`/`GOOD`/`EASY`), el estado $(S, D)$ se actualiza mediante los 34 parámetros versionados de fsrs-rs v7.0.0 (BSD-3-Clausura). El siguiente intervalo se elige para alcanzar una retención objetivo.

Referencias primarias:
- FSRS-7 de `fsrs-rs` v7.0.0. https://github.com/open-spaced-repetition/fsrs-rs/releases/tag/v7.0.0
- Trabajo de origen de repetición espaciada basada en recuperabilidad. https://doi.org/10.1145/3534678.3539081

### 3.2 Implementación en Algora

Clase `es.retolab.Fsrs7`, transcripción en `double` de `fsrs-rs` v7.0.0 (`model_v7.rs`, `inference_v7.rs`, `parameter_clipper_v7.rs`, BSD-3-Clause, 34 parámetros versionados por defecto). Política `fsrs-v1`, sin calibrar, modo sombra.

- Replay por problema a partir de sesiones de repaso cerradas con valoración explícita (`review=true`, `finished_at` y `review_rating` no nulos), orden `finished_at ASC, id ASC`.
- Corte temporal estricto: solo entra una valoración con `finished_at < computed_at`; una valoración exactamente en `computed_at` queda fuera de estado, propuesta y conteos.
- Grados: `AGAIN=1, HARD=2, GOOD=3, EASY=4` (`Learning.ReviewRating.fsrsRating`). Primera valoración → `initState`; siguientes → `nextState` con días calendario UTC entre cierres (mínimo 0).
- Propuesta: fecha UTC del último cierre valorado + `max(1, round(intervalo a retención objetivo))` días; retención objetivo **0.90 provisional** versionada. La propuesta se ancla en el último cierre valorado, nunca en `computedAt`.
- Guarda anti-NaN: antes de serializar o proponer se exige estado usable —componentes finitos, estabilidades en $[0.0001, 36500]$ y dificultad en $[1,10]$, intervalo finito en $[0,36500]$; si no, el problema queda `ESTADO_NO_FINITO`, sin propuesta ni snapshot.
- Persistencia derivada: migración V13 crea `fsrs_shadow_snapshot` por `(problema, política)`. Caché reconstruible fuera de la copia v3; `Backup` la descarta al borrar/restaurar.
- Endpoint: `GET /api/v1/learning/fsrs/shadow[?problemId=…]` (solo lectura, `mode: shadow`, `calibrated: false`, lista ≤200). Sin valoración: `SIN_VALORACIONES`, sin propuesta ni fecha inventada.

### 3.3 Ejemplo numérico (modelo de memoria sintético, hipótesis sin calibrar)

Bajo la hipótesis `memoria-sintetica-v1` (estabilidad inicial uniforme en $[7,21)$ días, retención verdadera $e^{-t/S}$, valoración sorteada con esa probabilidad), versión y sin calibrar:

| Configuración | Ítems | Horizonte | Intervalo | Repasos | Retención en repaso | Retención al horizonte | AGAIN |
|---|---|---|---|---|---|---|---|
| Intervalos fijos [2, 7, 21] | 40 | 180 días | fijos | 400 (2,22/día) | 0,746 | 0,799 | 27,0 % |
| FSRS-7 | 40 | 180 días | adaptativo | 305 (1,69/día) | 0,878 | 0,839 | 12,1 % |
| Intervalos fijos [2, 7, 21] | 200 | — | fijos | 2000 (11,11/día) | 0,802 / 0,864 | — | 19,7 % |
| FSRS-7 | 200 | — | adaptativo | 1507 (8,37/día) | 0,872 / 0,852 | — | 12,5 % |

Estos resultados son **condicionales al modelo inventado**, no evidencia sobre estudiantes, y no autorizan a tocar `study.review_at` ni el plan. Con 200 ítems y semillas 1 y 7 la retención al horizonte de FSRS-7 fue ligeramente menor que la de fijos pese a menor carga.

### 3.4 Limitaciones FSRS-7 (R-605)

- Paridad binaria f32 contra el binario ascendente pendiente (no hay `cargo`/`rustc` en el entorno).
- Sin activación en el plan ni en `study.review_at`; ni endpoint de escritura ni UI (la valoración ya se captura por API desde R-604).
- Con los datos monousuario actuales el experimento es no concluyente.

---

## 4. Grafo de prerrequisitos

### 4.1 Teoría

Un grafo dirigido de conceptos donde una arista $A \rightarrow B$ expresa que «A prepara para B». La ordenación topológica de Kahn (Doignon y Falmagne distingue relaciones de conocimiento de la estimación del estudiante) ordena los conceptos en $O(V+E)$. Una arista existente (conocimiento) no estima al estudiante (evidencia).

Referencias primarias:
- Kahn (1962), ordenación topológica. https://doi.org/10.1145/368996.369025
- Doignon y Falmagne (1985), espacios del conocimiento. https://doi.org/10.1016/S0020-7373(85)80031-6

### 4.2 Implementación en Algora

Clase `es.retolab.PrerequisiteGraph` (R-506, solo lectura, sin persistencia ni migración). Todo se deriva del artefacto `taxonomia-v1` y de `learning_observation`.

- Nodos: 20 conceptos canónicos (id, nombre, tramo), incluidos los aislados.
- Aristas: solo las de `prerequisites` de la taxonomía, tipo `SUGERENCIA_PEDAGOGICA`. Las clasificaciones persistidas no se convierten en aristas. `source: "taxonomia"`, `includesReviewedClassifications: false`, `blocksFreeChoice: false` (siempre).
- Ordenación topológica de Kahn con desempate FIFO por orden de declaración en la taxonomía. Se exponen: cierre transitivo de prerrequisitos, dependientes directos, nivel por camino más largo desde una fuente.
- `validateProposedEdges` es puro: acepta aristas id→id y devuelve códigos estables (`concepto_desconocido`, `auto_arista`, `arista_duplicada`, `ciclo`).
- `readiness` clasifica cada prerrequisito directo e indirecto: `CON_EVIDENCIA` (≥1 observación INCLUDED revisada con el concepto primario), `SIN_EVIDENCIA` (hay observaciones atribuibles pero ninguna elegible), `SIN_DATOS` (no hay ninguna). Lo desconocido es `SIN_DATOS`, nunca falso.
- Endpoint: `GET /api/v1/learning/graph` y `/learning/graph/readiness?concept=…`. Un concepto desconocido o del anexo devuelve `400 concepto_no_canonico`. Nunca bloquea la elección de retos.

### 4.3 Limitaciones grafo (R-506)

- Las clasificaciones persistidas no se convierten en aristas; no hay tipo `REQUISITO_DECLARADO`.
- Usar el grafo para recomendar es R-507/R-609; en este incremento solo ordena, valida y describe.

---

## 5. Híbrido — recomendador combinado

### 5.1 Teoría

Ranking híbrido que, dentro de cada categoría, calcula una media ponderada de factores conocidos, renormalizando por los pesos disponibles. Si no hay factor presente, se usa la ruta base y se declara falta de personalización; se distingue factor ausente de cero observado. Diversificación por concepto con desempate estable por ID.

Referencia relacionada (replay contrafactual de Li y cols., no aplicable al historial libre de Algora porque no registra selección aleatoria): https://arxiv.org/abs/1003.0146v2

### 5.2 Implementación en Algora

Clase pura `es.retolab.Hybrid` (sin BD). Política `hibrido-v1` (sombra, R-609) e `hibrido-v2` (recomendador principal por defecto desde 2026-12-12, R-611, con autorización expresa del propietario).

Pesos de §8.2 del roadmap como hipótesis versionada sin calibrar (suman 1):

| Factor | Peso | Semántica |
|---|---|---|
| necesidad | 0,35 | $1 -$ maestría BKT del concepto primario |
| adecuación | 0,25 | cercanía de la esperanza Elo a la banda 0.60–0.80 |
| repaso | 0,20 | urgencia de una fecha (1 si vencida/hoy; $1 - \text{días}/90$ en el futuro) |
| novedad | 0,10 | sin trabajo reciente en 60 días |
| objetivo | 0,10 | primario entre conceptos objetivo de preferencias |

Score: $\displaystyle \text{score} = \frac{\sum (w \cdot f)}{\sum w}$ sobre los factores presentes. `availableWeight` expone el denominador. Factor ausente (`value: null`, `present: false`) no entra en numerador ni denominador; un cero observado sí entra. Sin ningún factor presente: `score: null`, `availableWeight: 0`, `personalizacion: "AUSENTE"`.

- `GET /api/v1/learning/hybrid/shadow` devuelve `{mode:"shadow", calibrated:false, policyVersion:"hibrido-v1", weights, deferredFactors, families[], computedAt}`.
- Cada familia trae el ranking híbrido (acotado a 200, con `totalCandidates` y `truncated`) y, al lado, la `v2Suggestion` que `recomendaciones-v2` elige hoy.
- Las tres familias se devuelven siempre, sin mezclar categorías. Dentro de la familia manda el score descendente; después se diferencian los retos cuyo concepto primario ya apareció (diversidad por concepto).
- Factor de grafo diferido (`grafo_prerrequisitos`): sin peso, declarado en `deferredFactors`.

### 5.3 Pseudocódigo

```
function rank(candidates, weights):
    for c in candidates:
        present = [f for f in factors if f.present]
        if present is empty:
            c.score = null
            c.availableWeight = 0
            c.personalizacion = "AUSENTE"
        else:
            c.score = sum(w*f.value for f in present) / sum(w.weight for f in present)
            c.availableWeight = sum(w.weight for f in present)
            c.personalizacion = "PRESENTE"
    order by score desc (nulls last), then baseOrder, then id
    defer repeated primary concepts after alternatives
    return candidates
```

### 5.4 Limitaciones híbrido (R-609 / R-611)

- Con los datos actuales la mayoría de candidatos carece de necesidad/repaso y la comparación es mecánica y no concluyente.
- No sustituye a `recomendaciones-v2`: no cambia el dashboard, no persiste rankings (sin migración en v1), no escribe `study`.
- `hibrido-v2` es recomendador principal por defecto desde 2026-12-12 (autorización expresa del propietario), pero no es validación científica: los parámetros siguen sin calibrar y la eficacia no está demostrada.
- No hay replay contrafactual posible: el historial libre no registra selección aleatoria.

---

## 6. Señales estáticas léxicas (R-606, `señales-v1`)

Clase pura `es.retolab.StaticSignals` (sin BD, sin red, sin ejecutar ni compilar el código analizado, sin dependencias de parsing). Analizador léxico acotado que descarta comentarios, literales y directivas de preprocesador, y cuenta patrones sobre tokens.

| Señal | Patrón | Concepto propuesto |
|---|---|---|
| LOOPS | `for`/`while`/`do` | bucles |
| CONDITIONALS | `if` (sin ternario) | condicionales |
| CONSOLE_INPUT | `Scanner` / `scanf…` / `cin` | entrada-y-salida |
| CONSOLE_OUTPUT | `System.out` / `printf…` / `cout` | entrada-y-salida |
| RECURSION | llamada `f(` dentro de su definición (`f ≠ main`) | recursion |
| MAP / SET | tipos `Map/Set`… con `<` | map-y-set |
| LIST | `List/vector/…` con `<` | colecciones |
| ARRAY | declarador `[]` / `new tipo[n]` | arrays |
| SORT | `sort(` / `qsort(` | ordenación |

Toda propuesta lleva `status: "propuesta"`, va fusionada por concepto y no escribe en clasificación ni indicadores. Sin persistencia ni migración nuevas. Endpoint: `GET /problems/{id}/revisions/{revisionId}/signals` (solo lectura sobre revisión almacenada, sin recibir ni devolver código).

Falsos positivos/negativos conocidos: macros, sobrecarga, lambdas, clases anidadas, homonimia de nombres, alias, arrays en C/C++. La incorporación o rechazo se decide en R-607.

---

## 7. Evaluación comparada y temporal

### 7.1 Evaluación BKT (R-603)

Brier medio $\sum (p - y)^2 / n$ y log loss medio con recorte a $[10^{-15}, 1 - 10^{-15}]$. Anti-fuga: predicción del estado **antes** de aplicar cada observación. Línea base: tasa histórica previa suavizada Laplace (1,1), $(aciertos+1)/(total+2)$. Veredicto compara solo Brier (`MODEL_LOWER_BRIER` / `MODEL_NOT_LOWER_BRIER`). Soporte mínimo `MIN_SUPPORT=30` y ambas clases; sin soporte, métricas `null` y veredicto `INSUFFICIENT_SUPPORT`.

Endpoint: `GET /api/v1/learning/bkt/evaluation[?concept=…]` (solo lectura, `calibrated: false`, `mode: shadow`).

### 7.2 Evaluación temporal real (fase 4, #58)

`TemporalTrials` extrae de `learning_observation` y `practice_session` hacia `TemporalEvaluation` sin fuga: `predictAt = started_at`, `availableAt = finished_at`, solo entra lo disponible estrictamente antes de predecir. Endpoint de solo lectura: `GET /api/v1/learning/temporal/{bkt|elo|fsrs}?from=&until=`.

---

## 8. Captura persistente para evaluación (R-610, `decisiones-adaptativas-v1`)

Consultar `GET /learning/hybrid/shadow` no registra ninguna impresión. Solo la acción explícita «Guardar comparativa» (PUT con identificador elegido por el cliente) persiste el informe sombra completo (candidatos por familia, factores, puntuaciones, abstenciones por factor ausente, elección v2) junto a versiones de híbrido, baseline, BKT, Elo, FSRS, taxonomía y captura (`adaptive_decision`, V14).

Elegir practicar desde la comparativa guardada crea la sesión y la vincula (`adaptive_choice`, una por decisión). El seguimiento distingue: `PENDING`, `UNKNOWN` (nunca negativo), `POSITIVE` con `observationId`, `NEGATIVE` exclusivamente como recuerdo declarado (`DECLARED_RECALL`, valoración `AGAIN`). La evaluación declara `INSUFFICIENT` sin al menos 30 pares informativos.

## 9. Activación experimental como recomendador principal (R-611)

Con autorización expresa del propietario (2026-12-12), `hibrido-v2` es recomendador principal por defecto y `recomendaciones-v2` queda como referencia y fallback. `GET /learning/experiment/dashboard/main` devuelve la foto del dashboard con sugerencias compuestas por el motor activo.

## 10. Referencias primarias bibliográficas

Ver Anexo G (Bibliografía) para la lista completa de DOIs y URLs citadas en este anexo.

## 11. Limitaciones globales R-607

| Limitación | Estado |
|---|---|
| Calibración empírica de BKT/Elo/FSRS-7 | Pendiente (R-607) |
| Paridad binaria FSRS-7 con `fsrs-rs` v7.0.0 | Pendiente (sin `cargo`/`rustc`) |
| Activación del híbrido en el plan | Pendiente (R-610/R-611) |
| Eficacia pedagógica demostrada | No demostrada; datos monousuario insuficientes |
| UI de captura de valoración de repaso | Pendiente (R-611) |

## Navegación

[Anterior: Anexo G — Bibliografía](bibliografia.md) | [Índice: docs/README.md](../README.md) | [Siguiente: —]
