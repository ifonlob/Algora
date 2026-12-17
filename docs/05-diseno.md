# 5. Diseño

## Arquitectura del sistema

Algora sigue una arquitectura modular con un backend separado de un runner de ejecución por una frontera de seguridad, PostgreSQL como base de datos y un frontend web. Es una aplicación local, privada y monousuario, ligada a `127.0.0.1`, sin autenticación ni separación multiusuario en el estado actual.

### Diálogo de componentes

```mermaid
flowchart LR
    U((Estudiante)) <--> SPA["React 19 · TypeScript · Vite 8 · CodeMirror 6"]
    SPA -->|"/api/v1 · mismo origen (proxy Vite en dev)"| API["Spring Boot 3.5 · Java 21 · JDBC · Flyway"]
    API -->|JDBC / migraciones versionadas| PG[(PostgreSQL 17)]
    API -->|CodeRunner · loopback · token efímero| RUN["Runner Python 3 · Bubblewrap · cgroups v2"]
    RUN -->|sin red · límites de caja| TC["JDK 7 o 17 · GCC C17 · G++ C++11"]
    API -->|AIProvider · consentimiento por consulta| IA["Proveedor IA opcional"]
    API -->|Importación permitida (solo lectura)| AER["¡Acepta el reto! (fuente oficial)"]
    API <-->|Exportación / restauración JSON privada| BK["Copia privada del cuaderno"]
```

### Módulos lógicos del backend

| Módulo | Responsabilidad | No debe hacer |
|---|---|---|
| Catálogo y fuentes | Identidad, fichas, volúmenes, clasificación y procedencia | Sobrescribir datos personales al importar |
| Cuaderno | Borradores, revisiones, notas, favoritos y estados de trabajo | Reasignar ejecuciones históricas |
| Pruebas y corrección | Versiones de pruebas, comparadores, resultados y orígenes | Declarar aceptación oficial |
| Ejecución | Coordinación, perfiles, trabajos y adaptación `CodeRunner` | Ejecutar procesos arbitrarios en el backend |
| Tutor | Consentimiento, contexto, niveles, `AIProvider`, validación e historial | Alterar código o dominio automáticamente |
| Aprendizaje | Sesiones, repasos, evidencias, observaciones y recomendaciones | Confundir actividad con dominio ni depender del LLM |
| Datos personales | Exportación, restauración, borrado y generación de cuaderno | Exponer secretos o mezclar dos cuadernos |
| Configuración y operación | Perfiles, preferencias, estado de servicios y límites | Permitir que el cliente eleve permisos del runner |

### Dirección de dependencias

Los casos de uso coordinan dominio y puertos; los adaptadores concretan el acceso a PostgreSQL, el runner, HTTP externo y los proveedores. El dominio de aprendizaje consume evidencia persistida y versionada, no resultados directamente de una respuesta del LLM. La capa de presentación no conoce secretos ni protocolos internos del runner. Evitar ciclos y repositorios genéricos que oculten las restricciones de un agregado.

### Invariantas y fronteras

- Un backend por base del cuaderno.
- Loopback por diseño: base, web y ejecutor ligados a `127.0.0.1`, sin socket de Docker dentro de la caja de ejecución.
- Aislamiento o nada: si Bubblewrap/cgroups no están disponibles, la ejecución se rechaza con diagnóstico de infraestructura.
- Nunca hay ejecución directa insegura.
- El tutor es opcional y no es autoridad de la corrección ni del progreso.
- Una ejecución local no es un envío ni un veredicto oficial.

## Modelo de datos y relaciones

El esquema se define mediante migraciones Flyway versionadas (V1–V16). A continuación se describen las entidades principales y sus relaciones, basadas en el código y las migraciones del repositorio.

### Diagrama entidad-relación (resumido)

```mermaid
erDiagram
    problem ||--o{ problem_source : tiene
    problem ||--o{ draft : tiene
    problem ||--o{ revision : tiene
    problem ||--o{ test_case : tiene
    problem ||--o{ execution : tiene
    problem ||--o{ practice_session : tiene
    problem ||--o{ official_result : tiene
    problem_source ||--o{ test_case : contiene
    draft ||--o{ revision : deriva
    revision ||--o{ execution : genera
    practice_session ||--o{ learning_observation : produce
    practice_session ||--o{ official_result : declara
    execution ||--o{ execution_case : produce
    study }o--|| problem : sigue
    classification_change }o--|| problem : afecta
```

### Entidades principales

| Entidad | Descripción | Clave |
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
| `learning_observation` | Hecho capturado al cerrar una sesión (sombra R-601) | `id` + `session_id` |
| `elo_anchor` | Anclas de dificultad por nivel revisado (R-608) | `(problema, clave de huella, política)` |
| `bkt_shadow_snapshot` | Caché reconstruible de maestría BKT por concepto | `(concepto, policy_version)` |
| `fsrs_shadow_snapshot` | Caché reconstruible de estado FSRS-7 por problema | `(problema, política)` |
| `adaptive_decision` | Decisión inmutable del recomendador híbrido (R-610) | `id` |
| `adaptive_choice` | Elección vinculada a una sesión (una por decisión) | `id` |

### Relaciones clave

- Un reto tiene muchas fuentes (`problem_source`), borradores (`draft`), revisiones (`revision`), pruebas (`test_case`), ejecuciones (`execution`) y sesiones (`practice_session`).
- Una revisión pertenece a un reto y un lenguaje; genera ejecuciones.
- Una sesión pertenece a un reto; produce como máximo una `learning_observation` (unicidad por `session_id`, `ON CONFLICT DO NOTHING`).
- El `study` por reto guarda `review_at` (fecha de repaso vigente) en lugar de inferirla del calendario.
- Los índices parciales garantizan una sesión activa global y una sin terminar por `(problem_id, review)`.

### Clases y contratos técnicos (backend, `es.retolab`)

| Clase | Responsabilidad | Pureza |
|---|---|---|
| `RetolabApplication` | Punto de entrada Spring Boot | — |
| `Api` | Definición de endpoints `/api/v1` y controladores | HTTP |
| `Catalog` | Catálogo, cobertura, inventario por ficha/volumen, `needsReview` | Lectura BD |
| `Practice` | Borradores, revisiones, ejecución, cierre de sesiones | Escritura BD |
| `Learning` | Progreso, evidencias, observaciones, recomendaciones v2, capturas | Lectura/escritura BD |
| `Bkt` | Núcleo puro de Bayesian Knowledge Tracing | Puro (sin BD) |
| `Elo` | Núcleo puro de rating Elo personal | Puro (sin BD) |
| `Fsrs7` | Transcripción de FSRS-7 (fsrs-rs v7.0.0) | Puro (sin BD) |
| `Hybrid` | Núcleo puro del ranking híbrido ponderado | Puro (sin BD) |
| `PrerequisiteGraph` | Grafo de prerrequisitos (Kahn, readiness) | Puro (sin BD) |
| `StaticSignals` | Señales léxicas de una revisión almacenada | Puro (sin BD) |
| `Taxonomy` | Taxonomía pedagógica versionada `taxonomia-v1` | Carga recurso |
| `Importer` | Importación del catálogo desde fuente oficial | Lectura red |
| `CodeRunner` | Contrato de ejecución aislada | Adaptador |
| `SandboxRunner` | Adaptación de `CodeRunner` al runner local | Adaptador |
| `Tutor` / `AIProvider` / `ChatProvider` | Consentimiento, contexto, niveles, proveedor IA | Adaptador |
| `Backup` | Exportación/restauración JSON del cuaderno | Escritura BD |
| `Db` | Acceso a PostgreSQL, snapshots repetibles | Adaptador BD |
| `BktShadow` / `EloShadow` / `FsrsShadow` | Proyecturas sombra de los algoritmos | Lectura BD |
| `BktEvaluation` / `RankingEvaluation` / `TemporalEvaluation` / `TemporalTrials` | Evaluaciones comparadas y temporales | Solo lectura |
| `AdaptiveDecisionApi` / `AdaptiveDecisions` | Captura y evaluación de decisiones adaptativas | Escritura BD |
| `ReviewSimulation` | Simulación de intervalos de repaso (sombra) | Puro |
| `WorkspaceApi` | Preferencias del workspace y generación | Escritura BD |
| `ClassificationReview` | Promoción de clasificaciones revisadas (R-502) | Escritura BD |
| `Comparison` | Comparación exacta de salidas (normaliza CRLF a LF) | Puro |
| `Language` | Perfiles de lenguaje (Java/C/C++) | Puro |

## Navegación y arquitectura de información

Los destinos se agrupan por tarea: **Inicio, Catálogo, Cuaderno/Progreso, Plan de práctica, Ajustes**. Cada reto tiene su propio espacio; el historial y el tutor se integran en su contexto.

- Se mantiene activo el destino actual.
- Se muestran etiquetas además de iconos en navegación expandida.
- Se preservan búsqueda, filtros y posición del catálogo al volver desde un reto cuando resulta viable.
- Las rutas directas recuperan el contexto correcto sin depender de haber visitado Inicio.
- El modo Operate predomina para escribir y ejecutar; el modo Read para el enunciado y las explicaciones.

## Componentes de frontend

Archivos principales de `frontend/src/`:

| Archivo | Responsabilidad |
|---|---|
| `App.tsx` | Enrutamiento y composición de la aplicación |
| `CatalogScreen.tsx` | Catálogo, búsqueda, filtros y paginación |
| `CodeEditor.tsx` | Editor CodeMirror 6 por lenguaje, borradores y resaltado |
| `PracticeScreen.tsx` | Sesión de práctica, ejecución y cierre |
| `PracticePanels.tsx` | Paneles de pruebas, resultados y tutor |
| `JudgeActions.tsx` | Ejecutar muestras, enviar al juez, confirmar AC |
| `LearningScreens.tsx` | Progreso, evidencias y recomendaciones de aprendizaje |
| `SessionSwitch.tsx` | Cambio transaccional de sesión (pausa/reanudación) |
| `api.ts` | Cliente HTTP centralizado a `/api/v1` |
| `types.ts` | Tipos TypeScript compartidos |
| `ui.tsx` | Componentes de interfaz reutilizables |
| `draft.ts` / `languages.ts` | Gestión de borradores y perfiles de lenguaje |
| `styles.css` | Fuente efectiva de tokens CSS y estilos del sistema visual |
| `main.tsx` | Punto de entrada React |

## Diagramas de secuencia

### Ejecución de una muestra y comparación

```mermaid
sequenceDiagram
    participant U as Estudiante
    participant F as Frontend (React)
    participant A as Backend (Spring Boot)
    participant R as Runner (Python)
    participant C as Compilador (JDK/GCC/G++)
    U->>F: Escribe código y ejecuta muestra
    F->>A: POST /problems/{id}/runs (idempotente, código, lenguaje, tests)
    A->>A: Crea revisión inmutable + lista de pruebas (misma transacción)
    A->>R: Envía trabajo por CodeRunner (loopback, token efímero)
    R->>C: Compila y ejecuta en caja Bubblewrap/cgroups (sin red)
    C-->>R: Salida, stderr, diagnóstico, límites
    R-->>A: Resultado de ejecución (cola/compiling/exec/finalizado/fallo/cancelado)
    A-->>F: Resultado vinculado a la revisión exacta
    F-->>U: Muestra entrada esperada, obtenida, stderr, primera discrepancia
```

### Cierre transaccional de sesión con pausa/reanudación

```mermaid
sequenceDiagram
    participant U as Estudiante
    participant F as Frontend
    participant A as Backend
    participant PG as PostgreSQL
    U->>F: Pausar o reanudar sesión (cuerpo vacío, generación)
    F->>A: PUT /sessions/{id}/pause o /resume (?previous=UUID)
    A->>PG: Bloquea fila de workspace y comprueba generación
    alt Transición válida
        A->>PG: Pausa, apertura o reanudación + vínculo en una transacción
        A-->>F: 200 + Sesión actualizada (idempotente)
    else Transición inválida
        A->>PG: Revierte (409 conflicto / espacio_cambiado)
        A-->>F: 409
    end
    F-->>U: Sesión con borrador y contexto conservados
```

### Captura de observación de aprendizaje al cerrar sesión (R-601)

```mermaid
sequenceDiagram
    participant U as Estudiante
    participant F as Frontend
    participant A as Backend (Learning.endSession)
    participant PG as PostgreSQL
    U->>F: Cerrar sesión (código, lenguaje, reviewRating opcional)
    F->>A: PUT /sessions/{id}
    A->>PG: Congela revisión exacta, lenguaje, fechas, autonomía, clasificación (snapshot Catalog)
    A->>PG: Inserta learning_observation (unicidad session_id, ON CONFLICT DO NOTHING)
    A-->>F: Sesión cerrada (sin reescritura de observación previa)
    F-->>U: Cierre confirmado; observación en modo sombra (no alimenta dashboard)
```

## Decisiones de diseño justificadas

| Decisión | Justificación |
|---|---|
| Backend Spring Boot + JDBC (sin JPA) | Control explícito de SQL, sin sobrecarga de mapeo; coherente con un proyecto individual modular |
| Runner separado (Python + Bubblewrap/cgroups v2) | Aislamiento de código no confiable del proceso web y del estado persistente; nunca ejecución directa insegura |
| Flyway versionado | Migraciones y compatibilidad por delante de cambios destructivos; copias v1–v3 siguen legibles |
| CodeMirror 6 | Editor integrado con resaltado Java/C/C++ y borradores independientes por lenguaje |
| PostgreSQL 17 | Integridad mediante claves y restricciones; índices parciales para unicidad de sesión activa |
| Motor adaptativo en sombra, `calibrated: false` | Los algoritmos son hipótesis explicables; la calibración empírica es R-607 del roadmap, no se afirma eficacia demostrada |
| Consentimiento por consulta del tutor | Evitar envío de código o contexto sin autorización explícita del usuario |
| Copias JSON privadas versionadas | Recuperación portátil sin exponer secretos; validación de relaciones en transacción |
| Un backend por base del cuaderno | Simplicidad operativa para despliegue local monousuario |

## Navegación

[Anterior: 04-guia-estilos.md](04-guia-estilos.md) | [Índice: docs/README.md](README.md) | [Siguiente: 06-desarrollo.md](06-desarrollo.md)
