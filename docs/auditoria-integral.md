# Auditoría integral multiagente de Algora

> Estado a 2026-12-12: **Fase 0 completada; auditoría definitiva pendiente de la integración de las PR abiertas.** Este documento fija las precondiciones verificadas, la estabilización de la cadena apilada y la evaluación de separación de `WorkspaceApi`, para que las Fases 2–4 se ejecuten sobre un commit único y completo.

## Fase 0 — Precondiciones verificadas

- **Skills y equipo**: las 23 skills originales están registradas y cargan por el mecanismo nativo (verificación en [verificacion](verificacion.md#recuperación-de-skills-y-delegación-real-del-equipo-2026-12-11)); los siete especialistas (`mathematical-engineer`, `learning-scientist`, `software-architect`, `qa-engineer`, `ux-ui-engineer`, `security-reviewer`, `backend-engineer`) reconocen y delegan desde el orquestador, con las salvedades de permisos efectivas documentadas en [agentes](agentes.md#permisos-efectivos-en-el-runner-de-subagentes-de-esta-sesión).
- **Base común**: `develop@b73d61c` tiene CI en verde e integra R-601–R-605 (captura, taxonomía, revisión, catálogo), BKT (R-602), grafo (R-506), Elo (R-608), recomendador v2 (R-507) y la configuración de agentes/skills (PR #40) —salvo lo listado como pendiente abajo—. Migraciones en `develop`: V1–V11.
- **Pendiente de integración humana** (todas CLEAN, listas y con CI Gate en verde tras su estabilización): #35 (R-508), #36 (R-606), #37 (R-604, V12), #38 (R-605, V13), #39 (R-609). Orden: #35 y #36 en cualquier orden; después #37; después #38; #39 la última, tras fusionar en su rama el `develop` que ya contenga #33/#36 (suma `BktEvaluation` y el endpoint `signals`, con su ajuste de aridad en tests).
- **Commit fijado de auditoría**: el HEAD de `develop` resultante de integrar la cadena anterior y verificarlo con `scripts/task check` completo. Hasta entonces no se audita sobre combinaciones parciales.

## Estabilización de la cadena apilada (2026-12-12)

Los conflictos semánticos de `WorkspaceApi` se repitieron en cada integración (firmas duplicadas o truncadas al fusionar ramas que añaden dependencias sombra distintas). Se estabilizó en orden secuencial —dependencias integradas o apiladas estabilizadas, fusión de `develop`, unión semántica conservando servicios/endpoints/contratos/pruebas, inspección de **todas** las instanciaciones de `WorkspaceApi`, inventario de rutas sin pérdidas, dirigidas + `check` completo, publicación y CI—:

| PR | Rama | Check local | CI |
|---|---|---|---|
| #32 R-608 | `feature/r-608-elo-adaptativo` | 225 tests | ✅ (tras corregir la unión con R-506) |
| #33 R-603 | `feature/r-603-comparacion-bkt` | 216 tests | ✅ |
| #34 R-507 | `feature/r-507-recomendador` | 251 tests (tras el arreglo de la firma duplicada) | ✅ y mergeada |
| #35 R-508 | `feature/r-508-sesiones-repaso` | 258 tests | ✅ (revisión `software-architect`: APTO) |
| #36 R-606 | `feature/r-606-analisis-estatico` | 268 tests | ✅ |
| #37 R-604 | `feature/r-604-unidad-repaso` | 280 tests | ✅ |
| #38 R-605 | `feature/r-605-fsrs` | 298 tests | ✅ |
| #39 R-609 | `feature/r-609-recomendador-hibrido` | 314 tests | ✅ |

Deuda registrada en `ROADMAP.md` §14: concentración de responsabilidades y dependencias en `WorkspaceApi`.

## Evaluación: separación de `WorkspaceApi` por dominios

Evaluada por `software-architect` y `qa-engineer` en solo lectura sobre `79ebfd9` (340 líneas, 50 endpoints, 16 dependencias, 9 construcciones directas en tests; solo 12/50 operaciones ejercitadas por MockMvc y ningún test de registro global de rutas). **Ambos recomiendan separar, condicionado**, sin ejecutar todavía la refactorización:

- **Recomendación arquitectónica (alternativa B)**: ocho controladores en el mismo paquete (`WorkspaceApi` 3 ops/3 deps, `CatalogApi` 10/4, `PracticeApi` 11/1, `RunsApi` 4/1, `LearningApi` 6/1, `LearningShadowApi` 7/6, `TutorApi` 6/2, `BackupApi` 3/1), mismos servicios, DTOs, prefijo `/api/v1`, `ApiErrors` y filtro locales. Máximo por constructor: 6 en vez de 16; media 2,375. Alternativa A (monolito con registro explícito del orden) solo como contención temporal hasta la auditoría; sin microservicios ni fachadas nuevas.
- **Red de seguridad previa exigible (QA)**: primero, contrato automatizado de las 50 operaciones (hoy ningún `@WebMvcTest`/`@SpringBootTest` garantiza el registro conjunto) y línea base verde reproducible; después extraer las sombras (elimina además las nueve construcciones acopladas con `null`), y luego el resto por riesgo (práctica/ejecuciones y copias, los de mayor riesgo). Criterio de éxito: que añadir un modelo no obligue a tocar tests ajenos, no reducir líneas.
- **Riesgos a vigilar en la extracción** (QA): la ruta literal `DELETE /tutor/provider` frente a `DELETE /tutor/{id}`; el límite de 32 MiB solo para `/backup` en el filtro; las operaciones de clasificación deben permanecer juntas aunque crucen prefijos (`/catalog/*` y `/problems/{id}/classification-review`) en un mismo caso de uso.
- **Decisión**: no ejecutar hasta completar la auditoría integral y estabilizar las ramas; incorporar esta evaluación como hallazgo P2 de arquitectura en la Fase 5 y, si la auditoría la confirma, planificarla como refactor incremental propio (nivel 4) con revisión independiente y sin cambios de comportamiento.

## Fases siguientes (cuando `develop` contenga la cadena completa)

1. **Fase 2** (paralelo): `mathematical-engineer` (BKT/Elo/FSRS-7/grafo/híbrido contra fuentes primarias, con oráculos independientes) y `learning-scientist` (coherencia pedagógica y escenarios reproducibles, sin afirmar eficacia sin datos).
2. **Fase 3** (paralelo): `software-architect` (límites, persistencia, reconstrucción, aislamiento del modo sombra; esta evaluación de controladores se revisa con su evidencia) y `qa-engineer` (verificaciones completas y matriz E2E de escenarios).
3. **Fase 4** (paralelo): `ux-ui-engineer` (recorrido real con navegador/Playwright y capturas) y `security-reviewer` (runner, privacidad, copias, permisos y harness).
4. **Fase 5**: síntesis del orquestador con hallazgos P0–P3 contrastados y este documento actualizado; **Fase 6**: plan incremental por ramas/PR con implementador y revisor distintos, a aprobar antes de aplicar refactorizaciones o cambios de comportamiento; **Fase 7**: revisión del ROADMAP completo sin modificarlo hasta aprobación.

## Verificación del motor adaptativo (2026-12-12)

Revisión independiente (matemática/temporal y persistencia/seguridad) sobre `feature/r-609-senales`: se confirmaron y corrigieron la ausencia de corte único en la foto híbrida, el soporte de ranking basado en desacuerdos sin aciertos, el tiempo de disponibilidad usado como tiempo de evento en FSRS temporal, la cohorte cold-start mezclada con la comparación v2, la captura concurrente que podía devolver vacío, el reintento de una elección ya cerrada y la doble versión `hibrido-v1/v2`. La evidencia ejecutada (342 tests, migración sobre base existente y navegador real) queda en `docs/verificacion.md`. No se refactorizó `WorkspaceApi` ni se activó el híbrido; la deuda de ese controlador sigue registrada en `ROADMAP.md` §14.
