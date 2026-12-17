# Anexo B — Modelo entidad-relación

El esquema se define mediante migraciones Flyway versionadas (V1–V16). A continuación se resume el modelo entidad-relación basado en el código y las migraciones del repositorio.

## Diagrama entidad-relación

```mermaid
erDiagram
    problem ||--o{ problem_source : "tiene versiones de fuente"
    problem ||--o{ draft : "borradores por lenguaje"
    problem ||--o{ revision : "revisiones inmutables"
    problem ||--o{ test_case : "pruebas"
    problem ||--o{ execution : "ejecuciones"
    problem ||--o{ practice_session : "sesiones"
    problem ||--o{ official_result : "veredictos declarados"
    problem_source ||--o{ test_case : "contiene pruebas"
    draft ||--o{ revision : "deriva revisiones"
    revision ||--o{ execution : "genera ejecuciones"
    practice_session ||--o{ learning_observation : "produce observaciones"
    practice_session ||--o{ official_result : "declara veredictos"
    execution ||--o{ execution_case : "produce casos de prueba"
    study }o--|| problem : "sigue"
    classification_change }o--|| problem : "afecta"
    elo_anchor }o--|| problem : "ancla dificultad"
    bkt_shadow_snapshot }o--|| problem : "caché maestría BKT"
    fsrs_shadow_snapshot }o--|| problem : "caché estado FSRS-7"
    adaptive_decision ||--o{ adaptive_choice : "vincula elecciones"
```

## Entidades principales

| Entidad | Descripción | Clave principal |
|---|---|---|
| `problem` | Identidad, origen, metadatos y ficha de un reto | `id` (UUID) |
| `problem_source` | Versión vigente de la fuente de una ficha (huella, enunciado, límites) | `problem_id` + versión |
| `test_case` | Entrada, salida esperada opcional, procedencia, versión y validación | `id` |
| `draft` | Código mutable vigente de un reto y lenguaje | `problem_id` + lenguaje |
| `revision` | Instantánea inmutable de código y lenguaje | `id` (UUID) |
| `execution` | Trabajo local sobre una revisión y pruebas concretas | `id` (UUID) |
| `execution_case` | Resultado de cada caso de prueba de una ejecución | `execution_id` + caso |
| `official_result` | Veredicto oficial declarado manualmente | `id` (UUID) |
| `practice_session` | Oportunidad de aprendizaje con contexto y posible reflexión | `id` (UUID) |
| `study` | Estado de seguimiento por reto | `problem_id` |
| `classification_change` | Cambios de clasificación con justificación/procedencia | `id` |
| `learning_observation` | Hecho capturado al cerrar una sesión (R-601, sombra) | `id` + `session_id` |
| `elo_anchor` | Anclas de dificultad por nivel revisado (R-608) | `(problema, clave de huella, política)` |
| `bkt_shadow_snapshot` | Caché reconstruible de maestría BKT por concepto | `(concepto, policy_version)` |
| `fsrs_shadow_snapshot` | Caché reconstruible de estado FSRS-7 por problema | `(problema, política)` |
| `adaptive_decision` | Decisión inmutable del recomendador híbrido (R-610) | `id` |
| `adaptive_choice` | Elección vinculada a una sesión (una por decisión) | `id` |

## Relaciones e integridad

- Un reto tiene muchas fuentes, borradores, revisiones, pruebas, ejecuciones y sesiones.
- Una revisión pertenece a un reto y un lenguaje; genera ejecuciones.
- Una sesión pertenece a un reto; produce como máximo una `learning_observation` (unicidad por `session_id`, `ON CONFLICT DO NOTHING`).
- `study` guarda `review_at` (fecha de repaso vigente) en lugar de inferirla del calendario.
- Índices parciales garantizan una sesión activa global y una sin terminar por `(problem_id, review)`.
- Bloqueo de fila y comprobación de generación en escritura (`409 espacio_cambiado`).

## Índices justificados

Índices de reconstrucción de `learning_observation` por `(problem_id, finished_at, session_id)` y `(finished_at, session_id)`. Índices parciales de apoyo a la captura por revisión y por sesión para veredicto `AC`. Índice único parcial en `(problem_id, client_operation_id)` sin nulos (V15).

## Navegación

[Anterior: Anexo A — Arquitectura](arquitectura.md) | [Índice: docs/README.md](../README.md) | [Siguiente: Anexo C — API REST](api-rest.md)
