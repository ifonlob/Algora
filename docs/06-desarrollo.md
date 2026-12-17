# 6. Desarrollo

## Stack tecnológico

| Capa | Tecnología | Versión |
|---|---|---|
| Frontend | React | 19 |
| Frontend | TypeScript | — |
| Frontend | Vite | 8 |
| Frontend | CodeMirror | 6 |
| Backend | Spring Boot | 3.5 |
| Backend | Java | 21 |
| Backend | Persistencia | JDBC (sin JPA), Jackson, Flyway |
| Datos | PostgreSQL | 17 (Docker Compose) |
| Ejecución | Python | 3 |
| Ejecución | Aislamiento | Bubblewrap, cgroups v2, systemd de usuario |
| Perfiles Java | OpenJDK 17 (`--release 7`) o JDK 7 real | opcional `RETOLAB_SANDBOX_JDK7` |
| Perfiles C | GCC | `-std=c17` |
| Perfiles C++ | G++ | `-std=c++11` |
| E2E | Playwright + Chromium | con backend y PostgreSQL reales; CI sin runner |
| Build backend | Maven wrapper | `mvnw` (versión fijada, SHA-256 verificada) |
| Build frontend | npm | `npm ci` desde `package-lock.json` |

## Estructura del repositorio

```
algora/
├── backend/                 # Spring Boot 3.5, Java 21, JDBC, Flyway
│   ├── src/main/java/es/retolab/   # clases del dominio y adaptadores
│   └── src/main/resources/         # catálogos, taxonomía, migraciones Flyway
├── frontend/                # React 19, TypeScript, Vite 8, CodeMirror 6
│   └── src/                 # App, pantallas, componentes, api, estilos
├── runner/                  # Servicio Python 3, Bubblewrap, cgroups v2
├── scripts/                 # Arranque, preparación de release, CI, pruebas
├── docs/                    # Documentación académica y técnica
├── compose.yaml             # PostgreSQL 17 y servicios locales
└── .env.example             # Plantilla de variables de entorno
```

No se introducen TypeScript, monorepo, Docker para el producto ni Redis (el producto usa Docker solo para PostgreSQL local; el stack de desarrollo sigue siendo independiente en `client`/`server` según el entorno real del repositorio).

## Implementación frontend

El frontend vive en `frontend/` y se sirve mediante Vite en desarrollo (puerto 5173, proxy de `/api` al backend local). En la release, Spring Boot sirve la web compilada en el mismo puerto de loopback (8741).

### Archivos y responsabilidades

- `App.tsx`: enrutamiento y composición.
- `CatalogScreen.tsx`: catálogo, búsqueda, filtros, paginación; conservación de filtros al volver del editor.
- `CodeEditor.tsx`: editor CodeMirror 6 con resaltado Java/C/C++, plantillas por esquema de entrada, borradores independientes por lenguaje.
- `PracticeScreen.tsx`: sesión de práctica, ejecución de pruebas y cierre.
- `PracticePanels.tsx`: paneles de pruebas, resultados y tutor.
- `JudgeActions.tsx`: ejecutar muestras, enviar al juez, confirmar aceptación del juez (manual).
- `LearningScreens.tsx`: progreso, evidencias y recomendaciones de aprendizaje.
- `SessionSwitch.tsx`: cambio transaccional de sesión (pausa/reanudación).
- `api.ts`: cliente HTTP centralizado a `/api/v1`.
- `types.ts`, `ui.tsx`, `draft.ts`, `languages.ts`: tipos, componentes UI, borradores y perfiles de lenguaje.
- `styles.css`: fuente efectiva de tokens CSS.

### Contrato con el backend

La API local está en `/api/v1`. Los cambios requieren `X-RetoLab: 1` y `X-RetoLab-Workspace` (UUID de `GET /workspace`). Los `POST` y `PUT` requieren JSON salvo las dos transiciones sin cuerpo de sesión. Los GET de listas grandes aceptan `page` a partir de cero. Los errores incluyen `code`, `detail` y `diagnosticId`; `409` indica desactualización, `429` capacidad agotada y `503` una integración no utilizable.

## Implementación backend

El backend es un proceso Spring Boot 3.5 por espacio, con módulos distinguidos por servicios y cambios de estado acotados. No se exponen entidades Java de persistencia. Las migraciones Flyway fijan dominio e integridad mediante claves y restricciones.

### Contrato de la aplicación (resumen de endpoints)

| Recurso | Operación principal |
|---|---|
| `/catalog`, `/catalog/coverage`, `/catalog/coverage/inventory`, `/problems/{id}` | Filtros, búsqueda por título o ID con `#`, repasos programados |
| `/catalog/classification-candidates`, `/problems/{id}/classification-review` | Promoción a revisada con justificación (R-502) |
| `/imports`, `/imports/latest`, `/personal-problems` | Trabajo de importación y fichas personales |
| `/problems/{id}/draft`, `/study` | Borrador por lenguaje; guardar con UUID de versión |
| `/problems/{id}/revisions`, `/restorations`, `/tests`, `/official` | Revisiones, restauraciones, pruebas y envíos vinculados |
| `/problems/{id}/runs`, `/runs/{uuid}` | Encolar, consultar y cancelar ejecuciones |
| `/problems/{id}/tutor`, `/tutor/{uuid}`, `/services` | Consulta de tutor, cancelación, configuración de servicios |
| `PUT /tutor/provider`, `DELETE /tutor/provider` | Sustituir o retirar configuración temporal del tutor |
| `/dashboard`, `/sessions`, `/workspace/preferences` | Evidencias, sesiones y preferencias |
| `/dashboard/evidence/{problemId}` | Procedencia de indicadores del reto |
| `/learning-observations` | Observaciones adaptativas (R-601, sombra) |
| `/learning/bkt/shadow`, `/learning/elo/shadow`, `/learning/fsrs/shadow` | Prototipos sombra de algoritmos (no calibrados) |
| `/learning/graph`, `/learning/graph/readiness` | Grafo de prerrequisitos (R-506, solo lectura) |
| `/learning/hybrid/shadow`, `/learning/experiment/…` | Híbrido y captura de decisiones (R-609/610/611) |
| `/backup`, `/personal-data/deletion` | Exportar, restaurar y borrar datos |

## Implementación del runner

Servicio privado Python 3 con contrato `CodeRunner`. El backend almacena la cola y consulta este proceso por loopback con token efímero. El runner llama a Bubblewrap y a systemd; la app HTTP no recibe permiso para iniciar procesos del estudiante ni usa la API de Docker.

### Perfiles y límites

Cada prueba se ejecuta en una caja con:
- Montaje de solo lectura del JDK (17 o 7) o componentes de GCC, bibliotecas de la distribución, código y entrada.
- Espacio de trabajo y temporal en tmpfs acotados.
- Espacio de nombres de red sin compartir interfaces del anfitrión; sin montar directorio personal, proyecto, sockets de administración ni configuración de la aplicación.
- Compilación Java con `-proc:none`.
- Cgroup por trabajo; el servicio de usuario mata el grupo al cancelar o agotar el plazo.

Límite local por prueba (verificado en Linux x8-64 con OpenJDK 17.0.19, Azul Zulu OpenJDK 1.7.0_352 real, GCC 15.2 y G++ 15.2):

| Límite | Valor |
|---|---:|
| CPU durante el trabajo | 1 CPU |
| Compilación / ejecución, pared | 8 s / 2,5 s |
| Plazo independiente de la caja | 13 s |
| Memoria total del cgroup, sin swap | 384 MiB |
| Heap de la JVM | 128 MiB |
| Tareas (`TasksMax`) | 48 |
| Captura salida | 64 KiB |

La API solo anuncia perfiles comprobados (arranque compila y ejecuta un programa de prueba por perfil).

## Algoritmos

### Comparación de salidas

La comparación es exacta: normaliza CRLF a LF y conserva el resto, incluidos invisibles. Espacios, Unicode y salto final siguen siendo significativos. Una prueba sin salida esperada no acredita corrección.

### Motor adaptativo (hipótesis sin calibrar)

Todos los núcleos son puros (sin BD ni aleatoriedad) y se exponen en modo sombra con `calibrated: false`.

- **BKT (R-602):** `es.retolab.Bkt`. Predicción `p(1−S)+(1−p)G`; acierto `q=p(1−S)/(p(1−S)+(1−p)G)`; fallo `q=pS/(pS+(1−p)(1−G))`; posterior `p'=q+(1−q)T`. Parámetros finitos en [0,1]; resultado de probabilidad cero se rechaza al actualizar. Vector sintético de prueba `(L0,T,G,S)=(0.30,0.15,0.20,0.10)`: predicción 0.41, tras acierto 0.709756, tras fallo 0.193220. Valores de prueba, no calibrados.
- **Elo (R-608):** `es.retolab.Elo`. `E=1/(1+10^((D−R)/400))`, `R'=R+K(S−E)`. K=32, rating inicial 1200, anclas por nivel revisado 1–5 de 800/1000/1200/1400/1600. Solo la primera oportunidad elegible por problema actualiza; `REVIEW` nunca actualiza.
- **FSRS-7 (R-605):** `es.retolab.Fsrs7`, transcripción de fsrs-rs v7.0.0 (BSD-3-Clause, 34 parámetros). Retención objetivo 0.90 provisional. Replay desde valoraciones explícitas (`AGAIN`/`HARD`/`GOOD`/`EASY`), orden `finished_at ASC, id ASC`. Guarda anti-NaN: se rechaza estados no finitos en vez de recortar en silencio.
- **Grafo de prerrequisitos (R-506):** `es.retolab.PrerequisiteGraph`. Ordenación topológica de Kahn (O(V+E)), aristas `SUGERENCIA_PEDAGOGICA` de `taxonomia-v1`. `blocksFreeChoice` siempre `false`.
- **Híbrido (R-609 / hibrido-v2 R-611):** `es.retolab.Hybrid`. Media ponderada de factores (necesidad 0.35, adecuación 0.25, repaso 0.20, novedad 0.10, objetivo 0.10), renormalizada sobre los presentes. `score = Σ(w·f)/Σ(w)`. Factor ausente no entra en numerador ni denominador.
- **Señales estáticas léxicas (R-606):** `es.retolab.StaticSignals`. Analizador léxico acotado; propuestas con `status: "propuesta"`, sin escribir en clasificación ni indicadores.

### Dificultades resueltas (documentadas)

| Dificultad | Solución aplicada |
|---|---|
| Ejecución de código no confiable | Runner separado con Bubblewrap/cgroups v2, sin red y límites de caja |
| Comparación exacta de salidas con invisibles | Normalización CRLF→LF, conservación del resto, primera discrepancia |
| Una sola sesión activa sin sesiones huérfanas | Pausa/reanudación transaccional en una transacción de BD con bloqueo de workspace |
| Pérdida de borrador al cambiar de reto/lenguaje | Borradores independientes por lenguaje, no sobrescritura |
| Ejecución local ≠ veredicto oficial | AC declarado manualmente sobre revisión exacta; distintivo de ejemplos no es aceptación oficial |
| Tutor sin alterar código/dominio | Cambios revisables, aplicación explícita, consentimiento por consulta |
| Copias portables sin secretos | Exportación JSON excluyendo claves; validación de relaciones en transacción |
| Motor adaptativo sin calibrar | Modo sombra, `calibrated: false`, decisión R-607 pendiente |
| Paridad FSRS con binario ascendente | Pendiente (no hay `cargo`/`rustc` en el entorno); documentado como diferido |

## Integración

- Backend ↔ PostgreSQL: JDBC + Flyway, migraciones V1–V16.
- Backend ↔ runner: `CodeRunner` por loopback con token efímero; cola en backend.
- Backend ↔ proveedor IA: `AIProvider` opcional, consentimiento por consulta, clave en memoria del backend.
- Backend ↔ fuente oficial ¡Acepta el reto!: importación acotada, solo lectura HTTPS permitida, sin redistribución automática.
- Frontend ↔ backend: proxy de Vite en desarrollo; mismo origen en release.

## Dificultades resueltas (registro honesto)

Se documentan como dificultades resueltas aquellas con evidencia en el código o en las pruebas del repositorio. No se inventan dificultades ni soluciones. Entre las dificultades abiertas o pendientes figuran la calibración empírica del motor adaptativo (R-607), la paridad binaria FSRS-7 con el binario ascendente y la activación del híbrido en el plan (R-610/R-611).

## Navegación

[Anterior: 05-diseno.md](05-diseno.md) | [Índice: docs/README.md](README.md) | [Siguiente: 07-pruebas.md](07-pruebas.md)
