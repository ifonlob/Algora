# Handoff — Motor adaptativo de Algora

> Transferencia entre modelos. Base auditables: **`develop@6839edc`** (merge #39; incluye #32–#40 y toda la cadena R-601–R-609/R-605/R-606). Fecha: 2026-12-12. Este documento resume y enlaza; los contratos vigentes viven en `docs/learning-engine.md`, `docs/arquitectura.md`, `docs/agentes.md` y `docs/auditoria-integral.md`.

## Arquitectura y archivos

Monolito Spring Boot / JDBC / PostgreSQL 17 (Flyway V1–V13) + frontend React. Toda la HTTP pasa por `backend/src/main/java/es/retolab/WorkspaceApi.java:18` (350 líneas, 51 endpoints, constructor de 16 dependencias —deuda registrada en `ROADMAP.md` §14; evaluación de separación en `auditoria-integral.md`).

| Pieza | Archivo(s) | Política |
|---|---|---|
| Captura de evidencias | `Learning.java:25` (`pedagogia-v1`), captura `oportunidades-v1` al cerrar sesión; tabla V8 `learning_observation` | Congela revisión, lenguaje, concepto primario y snapshot de clasificación |
| Taxonomía | `Taxonomy.java:33` (`taxonomia-v1`), `backend/src/main/resources/taxonomia-v1.json` | 20 conceptos canónicos (14 core = `Learning.SKILLS`), 17 en anexo provisional |
| Revisión de clasificaciones | `ClassificationReview.java:38` | Promoción con justificación/procedencia; `taxonomyVersion` en `provenance` |
| BKT | `Bkt.java:23` (`bkt-v1`), `BktShadow.java:37`, snapshot V10, `GET /learning/bkt/shadow` | Solo `INCLUDED`+resueltos (`ELIGIBLE`, `BktShadow.java:47`) |
| Evaluación BKT | `BktEvaluator`/`BktEvaluation`, `GET /learning/bkt/evaluation` | Anti-fuga; sin soporte ⇒ `INSUFFICIENT_SUPPORT` |
| Elo | `Elo.java:27` (`elo-v1`, K=32), `EloShadow.java:71`, anclas+snapshot V11, `GET /learning/elo/shadow` | Solo primera oportunidad elegible por problema; ancla por `classification_version` congelada |
| Grafo | `PrerequisiteGraph.java:56`, `GET /learning/graph[/readiness]` | Aristas solo `SUGERENCIA_PEDAGOGICA` de la taxonomía; nunca bloquea |
| FSRS | `Fsrs7.java:25` (transcripción double de fsrs-rs v7.0.0, BSD-3), `FsrsShadow.java:73` (`fsrs-v1`), V12 rating + V13 snapshot, `GET /learning/fsrs/shadow` | Replay solo de repasos **con valoración explícita**; fallback `SIN_VALORACIONES` |
| Híbrido | `Hybrid.java:78` (`hibrido-v1`), `HybridShadow.java:74`, `GET /learning/hybrid/shadow` | Ver estado abajo |
| Señales estáticas | `StaticSignals.java:107` (`señales-v1`), `GET /problems/{id}/revisions/{revisionId}/signals` | Propuestas sin ejecución; no escriben clasificaciones |
| Recomendador vigente | `Learning.java:27` (`recomendaciones-v2`) en `Dashboard` | Familias REVIEW/REINFORCE/NEXT con razones; **es el que ve el usuario** |

## Contratos entre algoritmos

- **Fuente única**: `learning_observation` (V8). Cada modelo lee con su propio filtro de elegibilidad —no reutilices la de otro— sobre el concepto **congelado** al cierre (`concepts[0]`), nunca sobre la clasificación vigente.
- **Sombras escriben solo en su tabla derivada** (V10 BKT, V11 Elo, V13 FSRS): fuera de la copia v3 (`Backup.java:13`), descartadas en delete/restore, se recalculan antes de responder y con 0 observaciones no persisten filas. Ninguna toca dashboard, `pedagogia-v1`, `study.review_at` ni indicadores.
- **Híbrido** (`Hybrid.java:78`): por familia (sin mezclar categorías), media ponderada renormalizando solo factores presentes (ausente ≠ cero; sin factores ⇒ `score:null` + marca `AUSENTE` + orden base v2), pesos §8.2 sin calibrar (0.35/0.25/0.20/0.10/0.10), desempate estable y diversidad por concepto. Fuentes: necesidad=BKT, adecuación=Elo (nivel revisado vigente, nunca provisional), repaso=una fecha (vigente o FSRS), novedad=actividad 60 días, objetivo=preferencias. **Factor de grafo diferido** (`deferredFactors`, sin peso) pese a que R-506 ya está en la base: incorporarlo exige política nueva.
- **Grafo** comparte `BktShadow.ELIGIBLE` como criterio de aplicación elegible (tres estados: `CON_EVIDENCIA`/`SIN_EVIDENCIA`/`SIN_DATOS`).

## Estado real: qué está expuesto y qué no

- **Expuesto por API y verificado**: los cinco componentes + evaluación BKT + señales + captura de observaciones (`GET /learning-observations`) + candidatos/promoción de clasificaciones. Todos responden `mode:"shadow"`, `calibrated:false` donde aplica.
- **Frontend**: el dashboard muestra solo `recomendaciones-v2`. **Nada del motor adaptativo llega aún a la UI** (ni endpoints sombra, ni `reviewAt` en `Challenge`, ni captura de valoración de repaso en la interfaz; el tipo TS `Challenge` ni siquiera declara los campos aditivos). R-511/R-509 son las tareas de exposición.
- **Datos reales**: sin valoraciones de repaso en uso real, FSRS está en `SIN_VALORACIONES`; BKT v1 solo tiene aciertos elegibles (sin negativos fiables) ⇒ evaluación `INSUFFICIENT_SUPPORT`. Todo lo demás son trazas del modelo, no calibración.

## Carencias confirmadas (no invenciones)

1. Valoración de repaso sin UI que la pida (captura API sí, V12); sin ella FSRS no tiene entradas reales.
2. Sin evidencia negativa elegible para BKT/Elo en v1 (fallos/infra nunca son negativos binarios, por diseño).
3. Paridad binaria `f32` de FSRS-7 sin verificar (sin `cargo` en el entorno; la transcripción `double` está contrastada fuente a fuente, no ejecutada contra el binario: decisión diferida a R-607).
4. Factor de grafo fuera del híbrido; pesos y anclas Elo sin calibrar; señales estáticas sin consumidor.
5. `WorkspaceApi` monolítico (16 deps): cada sombra nueva rompe las construcciones manuales en tests —evaluado, no refactorizado—.
6. Runner de subagentes de esta sesión **no aplica** los permisos `edit/write` del frontmatter (sí aplica shell): los revisores se ejecutan por CLI nativo o con verificación posterior de `git status` (ver `docs/agentes.md#permisos-efectivos`).

## Pruebas y comandos

- Completa: `bash scripts/task check` (331 tests en `6839edc`, PostgreSQL 17/Testcontainers, Flyway V1–V13 en fresco).
- Dirigidas clave: `-Dtest=BktTest,BktShadowTest,BktEvaluationTest,BktEvaluatorTest,EloTest,EloShadowTest,Fsrs7Test,FsrsShadowTest,FsrsShadowReplayTest,HybridTest,HybridShadowTest,PrerequisiteGraphTest,PrerequisiteGraphDbTest,StaticSignalsTest,ClassificationReviewTest,RecommendationsTest,SessionsReviewTest,ReviewRatingTest,ObservationsTest` (desde `backend/` con `./mvnw -B test`).
- Migraciones sobre base existente: aplicadas V1–V11 con datos y luego V12/V13 en PostgreSQL 17 desechable, con filas supervivientes (2026-12-12, ver `docs/verificacion.md`).
- CI: 6 jobs por PR (Backend, Frontend, PostgreSQL+Playwright, Runner Static, Documentación, CI Gate).

## Decisiones pendientes

- **R-607**: incorporación/rechazo por experimento (con R-610: simulación y evaluación con separación temporal) — es la puerta antes de activar nada.
- **Separación de `WorkspaceApi`** por dominios (evaluación en `auditoria-integral.md`): primero contrato HTTP de las 50+ operaciones, luego extraer sombras.
- Factor de grafo en el híbrido (política nueva), UI de valoración de repaso, exposición frontend de sombras (R-511), activación (R-611).

## Riesgos conocidos

- Parámetros sin calibrar presentados como estimaciones (mitigado con `calibrated:false` y conteos, no con silencio).
- Snapshots sombra rancios por carreras con restore: se autocorrigen al recalcular, nunca son fuente de verdad.
- Anclas Elo: si la clasificación cambió de nivel antes del primer uso, la oportunidad queda «sin ancla» (fail-closed deliberado).
- Conflictos recurrentes en `WorkspaceApi` al integrar ramas paralelas: integrar en secuencia y fusionar `develop` antes de cada merge.

## Siguiente secuencia recomendada

1. **Auditoría integral** (`docs/auditoria-integral.md` Fases 2–5) sobre `6839edc` o su sucesor ya integrado, con los especialistas por CLI nativo en worktrees desechables.
2. Correcciones P0/P1 que salgan de la auditoría (ramas independientes, implementador ≠ revisor).
3. Contrato HTTP + extracción de sombras desde `WorkspaceApi` (sin cambiar rutas ni comportamiento).
4. R-610 (evaluación con datos sintéticos y separación temporal) → R-607 (decisión por experimento) → solo entonces exposición frontend (R-511) y activación (R-611).
