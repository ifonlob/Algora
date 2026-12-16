# Algora — Roadmap de desarrollo y evolución del producto

> Plan de trabajo priorizado para consolidar Algora como un cuaderno fiable de programación competitiva y, después, evolucionarlo hacia una plataforma de aprendizaje adaptativo. Este roadmap ordena el desarrollo; no certifica que las tareas estén hechas ni autoriza ampliar el alcance sin revisión.

| Campo | Valor |
|---|---|
| Documento | `ROADMAP.md` |
| Revisión documental | 1.0 |
| Base | Estado funcional facilitado el 5 de diciembre de 2026 |
| Enfoque | Incrementos pequeños, verificables y compatibles con datos existentes |
| Alcance actual | Local, privado, monousuario; Java, C y C++ |
| Referencias | `SPEC.md`, `ARCHITECTURE.md`, `DESIGN.md`, `PRODUCT.md`, `README.md`, `docs/arquitectura.md`, `docs/verificacion.md`, `docs/development-workflow.md` |

## 0. Cómo leer y mantener el roadmap

Cada fase contiene entregables, dependencias, prioridades y criterios de cierre. No asignar fechas ni porcentajes de finalización sin conocer disponibilidad, esfuerzo real y resultado de pruebas. Los hitos son puertas de calidad, no fechas prometidas.

Estados de tareas:

| Estado | Significado |
|---|---|
| `BASE DOCUMENTADA` | Funcionalidad descrita como existente en el resumen; no revalidada aquí. |
| `POR VERIFICAR` | Debe comprobarse si ya existe y satisface criterios. No presupone un bug. |
| `PENDIENTE` | Mejora o ampliación identificada, sin evidencia de cierre. |
| `EN CURSO` | Tarea aceptada con cambios identificables. |
| `BLOQUEADA` | Dependencia concreta, permiso, servicio, entorno o decisión pendiente. |
| `HECHA` | Cumple criterios, cuenta con evidencia y documentación actualizada. |
| `DIFERIDA` | Fuera del incremento autorizado o sin beneficio validado. |

Prioridades: **P0** crítico confirmado (pérdida de datos, fuga, ejecución insegura, fallo esencial); **P1** alta (fiabilidad y utilidad central); **P2** media (calidad, extensión pedagógica, rendimiento justificado); **P3** exploratoria o bajo impacto. Una auditoría puede elevar una tarea a P0, pero la prioridad alta no demuestra que exista un defecto.

Esfuerzo orientativo: S (cambio acotado y sus tests), M (varios componentes o contrato), L (trabajo transversal), XL (investigación o proyecto independiente). Confirmar tras inspeccionar el repo. Dividir L/XL en incrementos; no usar la estimación como compromiso temporal.

Los responsables son roles sugeridos, no agentes cuya disponibilidad se haya comprobado. El orquestador integra y valida; no repartir edición simultánea de los mismos archivos. Las casillas sin marcar representan trabajo pendiente de verificación o implementación, no ausencia de una funcionalidad existente.

## 1. Situación de partida

Algora ya no parte de una maqueta. Según la descripción facilitada, existe el flujo de práctica, una integración real de PostgreSQL, un ejecutor local para tres lenguajes y herramientas de aprendizaje. La prioridad es consolidar y ampliar sin reconstruir lo que funciona.

| Área | Base documentada | Qué queda por contrastar o ampliar |
|---|---|---|
| Catálogo | 749 títulos en 8 volúmenes descubiertos. | Recuento vigente, fichas completas, disponibilidad y permisos por fuente. |
| Muestras | 22 fichas iniciales con muestras comprobadas; #595 se intenta completar al arrancar. | Cobertura por volumen y verificación individual. |
| Clasificación | 10 clasificaciones revisadas, estimaciones provisionales separadas. | Más conceptos revisados, dificultad y prerrequisitos contrastados. |
| Editor | CodeMirror 6; Java, C, C++; plantillas y borradores separados. | Regresiones, accesibilidad, guardados y flujo en pantallas pequeñas. |
| Persistencia | PostgreSQL, revisiones, conflictos, respaldo de pendientes. | Atomicidad, consistencia y pruebas ante fallos reales. |
| Runner | Python, Bubblewrap, cgroups v2; perfiles probados. | Revisar fronteras, límites, reinicios y cancelación en host real. |
| Comparador | CRLF a LF, resto exacto; diff. | Comprobadores especiales solo si están justificados. |
| Envío oficial | Manual fuera de Algora y veredicto declarado. | Mantener separación; estudiar integración solo si es autorizada. |
| Tutor | Pistas iniciales locales, consultas consentidas, proveedor compatible, diff. | Evaluación didáctica, robustez, cuotas, compatibilidad de proveedores. |
| Aprendizaje | Reglas de 60/30 días, sesiones, repasos e indicios explicables. | Ampliar evidencia, clasificación y recomendaciones; experimentos futuros. |
| Copias | JSON formato 2, lectura formato 1, restauración limpia. | Pruebas de compatibilidad y recuperación con fallos. |
| Despliegue | Loopback, monousuario, `./scripts/dev`. | Acceso remoto no implementado; requiere proyecto de seguridad separado. |

Las cifras son históricas, no datos actuales obtenidos del sitio. No asumir que todos los títulos tienen enunciado, muestras o clasificación. Las pruebas descritas previamente por el proyecto deben consultarse en `docs/verificacion.md` antes de cambiar estados a HECHA.

## 2. Estrategia y objetivos

Orden de inversión recomendado:

1. Preservar el cuaderno y el aislamiento del runner.
2. Hacer que la práctica diaria funcione con más retos reales, no solo unos ejemplos.
3. Mejorar el cuaderno, la interpretación de errores y el diseño sin reescribir el stack.
4. Aumentar la calidad de las clasificaciones y la utilidad del plan de aprendizaje.
5. Evaluar el tutor con evidencia, manteniendo privacidad y funcionamiento sin IA.
6. Experimentar con algoritmos adaptativos y visualización, con comparación frente al sistema vigente.
7. Considerar integraciones oficiales y despliegue remoto únicamente tras decisión explícita.

El éxito no se mide por cantidad de funcionalidades ni volumen de código generado. Se mide por facilidad para empezar a practicar, ausencia de pérdidas silenciosas, fiabilidad de resultados, cobertura verificable, utilidad de las recomendaciones y mejora de autonomía.

### 2.1 Hitos y dependencias

```mermaid
flowchart TD
    M0[M0: Inventario y linea base] --> M1[M1: Integridad y seguridad]
    M1 --> M2[M2: Catalogo y muestras]
    M1 --> M3[M3: Cuaderno y sistema visual]
    M1 --> M4[M4: Calidad del tutor]
    M2 --> M5[M5: Clasificacion y recomendaciones]
    M3 --> M5
    M5 --> M6[M6: Experimentos adaptativos]
    M2 --> M7[M7: Visual Lab]
    M3 --> M7
    M1 --> M8[M8: Integraciones y despliegue opcionales]
    M4 --> M8
    M5 --> M8
```

M2, M3 y M4 pueden avanzar en paralelo después de M1 si no comparten archivos o contratos pendientes. M6 y M7 son ampliaciones independientes que pueden diferirse; M8 no presupone que deban implementarse antes. La aprobación de un hito no autoriza automáticamente el siguiente si cambia alcance, coste, privacidad o exposición.

## 3. M0 — Inventario, auditoría y línea base

**Objetivo:** obtener una descripción fiel del repositorio y detectar discrepancias documentales antes de implementar. Prioridad P1. Cierre de la línea base documentado en [verificación de R-003/R-007](docs/verificacion.md#cierre-de-la-línea-base-m0-r-003-y-r-007).

| ID | Tarea | Prioridad / esfuerzo | Responsable / dependencia |
|---|---|---|---|
| R-001 | Inspeccionar árbol, estado Git, comandos, versiones y documentación. | P1 / S | Orquestador / ninguna |
| R-002 | Contrastar requisitos F-001–017 con código y `docs/verificacion.md`. | P1 / M | Orquestador + reviewer / R-001 |
| R-003 | Ejecutar compilación, lint, tipos, tests y arranque local disponibles. | P1 / M | QA / R-001 |
| R-004 | Registrar cobertura real y estado de perfiles, sin importar datos masivamente. | P1 / S | Research + runner / R-003 |
| R-005 | Revisar arquitectura, contratos de API, migraciones y nombres heredados. | P1 / M | Backend + database / R-001 |
| R-006 | Auditar pantallas con Playwright, ambos temas y tamaños representativos. | P1 / M | UI/UX + QA / R-003 |
| R-007 | Establecer métricas reproducibles y backlog de hallazgos con evidencias. | P1 / M | Orquestador / R-002–006 |

### Criterios de cierre M0

**Corte del 05-12-2026:** [matriz requisito–evidencia y hallazgos](docs/verificacion.md#auditoría-m0-del-5-de-diciembre-de-2026). R-001, R-002 y R-005 HECHAS como inventario y contraste, no como aceptación de todos los requisitos. R-003 EN CURSO: build, siete unitarias y diez recorridos pasaron; quedan dos pruebas de catálogo que requieren el índice ampliado. R-004 HECHA para la instancia local medida. R-006 HECHA como revisión inicial de las vistas y temas, sin certificar accesibilidad. R-007 EN CURSO: línea base y prioridades registradas; depende del cierre de R-003. M0 queda abierto; el P0 de recuperación tiene precedencia.

**Actualización del 06-12-2026:** R-003 y R-007 HECHAS para el alcance de M0. Se completa la evidencia de los dos recorridos de catálogo faltantes en un entorno desechable y R-107 está integrado. Esto no cierra M1 ni las aceptaciones funcionales detalladas de los hitos siguientes.

- [x] Identificar qué requisitos ya se cumplen, cuáles fallan, cuáles no están implementados y cuáles no se pudieron comprobar.
- [x] Registrar comandos reales, entorno, versiones, resultados y limitaciones.
- [x] Obtener recuentos separados de títulos, fichas, muestras y clasificaciones; no repetir la cifra histórica como actual.
- [x] Identificar diferencias entre este conjunto documental, `PRODUCT.md`, `docs/arquitectura.md` y `DESIGN.md`; comprobar que las referencias al editor describen el comportamiento real de CodeMirror 6.
- [x] Clasificar hallazgos P0/P1 con evidencia; corregir primero cualquier P0 real.

**Entregables:** inventario y línea base en la ubicación de documentación acordada; matriz requisito-prueba; backlog de hallazgos. No duplicar informes previos si basta ampliarlos.

## 4. M1 — Estabilidad, seguridad e integridad

**Objetivo:** proteger el trabajo y garantizar que ejecutar código no comprometa el equipo. Cualquier P0 confirmado interrumpe tareas cosméticas.

| ID | Tarea | Prioridad / esfuerzo | Dependencias | Estado |
|---|---|---|---|---|
| R-101 | Auditar aislamiento de compilación/ejecución y disponibilidad efectiva de Bubblewrap/cgroups. | P1; P0 si escape/fallback inseguro / L | M0 | HECHA — [runner real y fallo cerrado](docs/verificacion.md#auditoría-aislamiento-runner-r-101) |
| R-102 | Verificar perfiles Java, C, C++, límites y probes; corregir diagnósticos ambiguos. | P1 / M | R-101 | HECHA — [perfiles y límites reales](docs/verificacion.md#verificar-perfiles-java-c-c-límites-y-probes-r-102) |
| R-103 | Probar cancelación, bucles, salida excesiva, descendientes y limpieza. | P1; P0 si impacto grave / L | R-101 | HECHA — [cancelación comprobada](docs/verificacion.md#cancelación-bucles-salida-excesiva-descendientes-y-limpieza-r-103), completada con R-111 |
| R-104 | Probar snapshot exacto de código/pruebas/perfil y resultados tardíos. | P1 / M | M0 | HECHA — [atribución comprobada en integración](docs/verificacion.md#atribución-de-una-ejecución-tardía-r-104) |
| R-105 | Validar autoguardado, conflictos, respuestas fuera de orden y cambio de lenguaje. | P1; P0 si pérdida / L | M0 | HECHA — [dos pestañas y acuse tardío en Chromium](docs/verificacion.md#restauración-de-revisión-respaldo-local-y-recuperación-r-106) |
| R-106 | Validar restauración de revisión, respaldo local y recuperación tras caída de API. | P1 / M | R-105 | HECHA — [Chromium y PostgreSQL desechable](docs/verificacion.md#restauración-de-revisión-respaldo-local-y-recuperación-r-106) |
| R-107 | Impedir que la restauración sustituya un plan personal cuando sea el único dato guardado; conservar formatos 1 y 2, rollback y protección de pestañas antiguas. | P0 confirmado / M | M0 (interrupción por pérdida comprobada) | HECHA — [PR #7 integrada](https://github.com/ifonlob/Algora/pull/7), [CI de `develop`](https://github.com/ifonlob/Algora/actions/runs/47668459214) y [verificación local](docs/verificacion.md#protección-del-plan-durante-la-restauración-r-107) |
| R-108 | Auditar loopback, CORS/CSRF según mecanismo real, secretos, XSS, URLs y SQL. | P1; P0 si fuga/exposición grave / L | M0 | HECHA en el alcance local — [auditoría integrada en #19](https://github.com/ifonlob/Algora/pull/19) |
| R-109 | Revisar consentimiento de tutor, contexto y aplicación de diffs obsoletos. | P1; P0 si envío sin permiso / M | M0 | HECHA — [consentimiento, contexto y propuesta obsoleta comprobados](docs/verificacion.md#contexto-y-consentimiento-del-tutor-r-109) |
| R-110 | Comprobar comparador exacto, truncamientos, errores y estados de veredicto. | P1 / M | R-104 | HECHA — [comparación y estados comprobados](docs/verificacion.md#comparador-exacto-truncamientos-y-estados-de-veredicto-r-110) |
| R-111 | Recuperación de trabajos tras reinicio y registros operativos acotados. | P1 / M | R-103, R-104 | HECHA — [reinicio comprobado en host real y PostgreSQL](docs/verificacion.md#reinicio-de-trabajos-y-registros-operativos-r-111) |
| R-112 | Compatibilidad con el entorno oficial de Acepta el Reto: perfil Java 7 real aislado si hay un JDK 7 verificable, C++11 explícito y metadatos de perfil honestos. | P1 / M | R-102 | EN CURSO — implementada en `feature/r-compat-entorno-oficial`: JDK 7 real opcional (`RETOLAB_SANDBOX_JDK7`, Azul Zulu 1.7.0_352 con SHA-256 verificado) dentro de la misma caja Bubblewrap/cgroups, con fallback `--release 7` etiquetado aproximado; C/C++ con versión de GCC fijada por el entorno y compatibilidad aproximada declarada (el juez no publica versión ni estándar C). Pendiente de evidencia final y PR. |

### Criterios de cierre M1

**Corte efectivo del 10-12-2026:** base local cerrada en `develop` `e88e71b`,
con [CI Gate verde](https://github.com/ifonlob/Algora/actions/runs/48617383346) y
[evidencia de M1](docs/verificacion.md#corte-efectivo-de-m1). M1 satisface la
dependencia de M2–M4; se mantienen las demás dependencias del roadmap.

| Tarea | Evidencia de referencia para revalidar si cambia el alcance |
|---|---|
| R-107 | `systematic-debugging` y regresión RED/GREEN por API con PostgreSQL 17 desechable y la ruta real de restauración. Verificar plan como único dato, concurrencia de preferencias, copia v1/v2, rollback, generación y rechazo de pestaña antigua. Revisión independiente de transacción y seguridad; [reproducción del corte M0](docs/verificacion.md#auditoría-m0-del-5-de-diciembre-de-2026). |
| R-101–103 | `python-pro` + `secure-code-guardian`: host Linux autorizado, Bubblewrap, systemd de usuario, cgroups v2 y compiladores. Registrar perfiles, fallo cerrado, cancelación, descendientes y limpieza. Revisar independientemente los controles; si se modifica una frontera, añadir `differential-review`. |
| R-105/R-106 | PostgreSQL desechable y `playwright-expert`: dos pestañas del mismo borrador, acuses fuera de orden, recuperación tras corte, cambio de lenguaje y restauración. Controlar el orden de eventos y comprobar versión y contenido final. Revisión independiente si se modifica una garantía de integridad. |
| R-104/R-110 | Verificar snapshot, perfil y resultados tardíos con cambios de código/pruebas; comparar con oráculo y casos límite, incluido truncamiento; distinguir resultado local de veredicto oficial. Usar `property-based-testing` cuando el dominio aporte cobertura. Revisión funcional y de integridad. |
| R-111 | Reiniciar backend sobre PostgreSQL 17 y runner real con un intento activo; comprobar estados, historial, ausencia de reenvío del tutor, retirada de recursos propios y rotación de registros. Revisar la frontera de limpieza y el orden de arranque. |

- [x] Compilar y ejecutar muestras controladas en los tres lenguajes, bajo aislamiento real. Ante capacidades ausentes, el perfil falla cerrado.
- [x] Verificar límites y cancelación en un entorno autorizado y de prueba, sin poner en riesgo el equipo ni datos personales.
- [x] No perder código confirmado ni sobrescribir silenciosamente pendientes en escenarios de carrera y recuperación.
- [x] Restaurar copias de ambos formatos y probar rechazo de datos inválidos y de clientes obsoletos.
- [x] Confirmar que ninguna ejecución, consulta de tutor o veredicto se reasigna al código editado después.
- [x] Mantener funciones esenciales sin IA, y guardar con runner indisponible si API funciona.
- [x] Ningún P0 conocido sin mitigación. La verificación con proveedor externo (R-405, P1) queda en M4 y no bloquea la base local.

**Requisitos:** F-005–013, F-016–017; NF-001–004, NF-007, NF-009, NF-012. **Invariantes:** INV-01–05, INV-08–15. Roles: runner, security, backend, database, frontend y QA. Seleccionar especialistas según el [protocolo de selección de skills y auditorías, §6.1](https://github.com/ifonlob/Algora/blob/5e191aa827f1fd0cbde3e4626f7e516d3d110158/AGENTS.md#61-selección-de-skills-y-auditorías-integrales).

## 5. M2 — Catálogo completo en cobertura progresiva

**Objetivo:** aumentar los retos realmente practicables, sin infringir condiciones de uso ni presentar cobertura falsa. No tratar los 749 títulos históricos como un lote necesariamente disponible o permitido.

### 5.1 Importador y trazabilidad

| ID | Tarea | Prioridad / esfuerzo | Dependencias | Estado |
|---|---|---|---|---|
| R-201 | Verificar fuentes, permisos, estructura de volúmenes, categorías y archivos públicos. | P1 / M | M0 | HECHA — [fuentes y permisos contrastados](docs/arquitectura.md#fuentes-usos-y-permisos-del-catálogo-r-201), [#11 integrada](https://github.com/ifonlob/Algora/pull/11) |
| R-202 | Probar importación incremental/idempotente, fallos parciales y protección de datos personales. | P1 / M | M1, R-201 | EN CURSO — [verificación local con PostgreSQL 17](docs/verificacion.md#importación-incremental-y-conservación-de-datos-r-202); pendiente de integración |
| R-203 | Definir inventario de cobertura por ficha y volumen con fecha e incidencias. | P1 / M | R-202 | EN CURSO — implementada en `feature/r-203-inventario-cobertura` sobre R-202 ([verificación local](docs/verificacion.md#inventario-de-cobertura-por-ficha-y-volumen-r-203)); pendiente de integración tras #24 |
| R-204 | Ampliar muestras por lotes revisables; ejecutar pruebas de importación y correspondencia. | P1 / L | R-203 | EN CURSO — modo `BATCH` implementado en `feature/r-204-lotes-muestras` ([verificación](docs/verificacion.md#lotes-revisables-de-muestras-r-204)); pendiente de integración y de ejecutar lotes reales |
| R-205 | Establecer detección de contenido cambiado y revisión de material derivado. | P2 / M | R-202 | POR VERIFICAR |
| R-206 | Revisar etiquetas agrupadas, filtros, búsqueda y navegación de resultados incompletos. | P1 / M | R-203 | POR VERIFICAR |
| R-207 | Mejorar fichas privadas y acceso al original, sin asumir derechos de reproducción. | P2 / M | R-201 | POR VERIFICAR |

### 5.2 Estrategia de cobertura

No iniciar una descarga masiva como primera tarea. Usar lotes limitados, reanudables y auditables. Seleccionar primero retos de fundamentos con muestras disponibles y esquemas de entrada diversos. Ampliar después por volumen y conceptos prioritarios; el usuario conserva importación manual de ficha. Un lote solo cuenta como preparado si se ha comprobado identidad, procedencia, entrada/salida y parseo. Si falta permiso o material, registrar «no disponible/no autorizado» y ofrecer enlace original o ficha privada.

| Indicador | Definición |
|---|---|
| Descubiertos | Identidades únicas provenientes de fuentes admitidas. |
| Fichas disponibles | Identidades con metadatos de ficha y procedencia exigidos. |
| Muestras comprobadas | Fichas con ejemplos públicos obtenidos y comprobados según política. |
| Clasificaciones revisadas | Fichas con etiquetas/dificultad revisadas y versión vigente. |
| Cobertura de muestras | Muestras comprobadas / descubiertos, y recuentos absolutos. |
| Cobertura didáctica | Clasificaciones revisadas / descubiertos, y recuentos absolutos. |
| Incidencias | Fallo de descarga/parseo, falta de permiso, sin muestra, cambio de fuente u otra causa. |

Mostrar numerador, denominador y fecha del recuento; si denominador es cero, informar no aplicable. La meta aspiracional es cubrir todo el catálogo accesible y autorizado; no prometer 100% si faltan muestras o permisos. Los objetivos intermedios se fijan tras M0 y R-201 con un número de fichas por lote que puedan comprobarse realmente.

**Precisión operativa del inventario (R-203).** El endpoint aditivo `GET /api/v1/catalog/coverage/inventory` expone por ficha y por volumen, con `countedAt` como instante de la consulta sobre la BD local (no una medición en vivo del catálogo oficial), reutilizando la semántica vigente de `Catalog.coverage()`: *fichas disponibles* = ficha con fuente actual (`problem_source.current`); *muestras comprobadas* = prueba pública de la versión de fuente vigente con salida y validación (el esquema exige ambos para `PUBLIC`, criterio idéntico al `hasSample`/`sample` existente); *clasificaciones revisadas* = clasificación revisada vigente (`REVIEWED_CLASSIFICATION`), separada de la provisional y de la obsoleta por cambio de huella. Los ratios con denominador cero se devuelven `null` (no aplicable), nunca `NaN`. Las incidencias por ficha son códigos estables derivados solo de la BD: `SIN_FUENTE_ACTUAL`, `SIN_MUESTRAS_PUBLICAS`, `SIN_COMPROBAR`, `CLASIFICACION_PROVISIONAL`, `CLASIFICACION_OBSOLETA` y `SIN_CLASIFICAR`, con a lo sumo una incidencia de clasificación por ficha; el contrato preciso está en [arquitectura](docs/arquitectura.md#inventario-de-cobertura-por-ficha-y-volumen-r-203). Esto no rebaja los criterios anteriores: «descubierto» sigue sin equivaler a disponible, comprobado en muestras ni revisado.

### 5.3 Pruebas adicionales y comparadores

| ID | Tarea | Prioridad / esfuerzo | Dependencias |
|---|---|---|---|
| R-208 | Documentar método de validación de casos adicionales y su estado de procedencia. | P1 / M | R-110, R-201 |
| R-209 | Añadir casos límite validados a una selección de retos, con referencia contrastada. | P2 / M | R-208 |
| R-210 | Identificar fichas que requieren comprobador especial y decidir alcance. | P2 / M | R-204, R-208 |
| R-211 | Implementar primer comprobador específico si existe necesidad demostrada. | P2 / L | R-210, R-101 |

No introducir tolerancia general ni `trim()` como atajo. Una salida sugerida por IA queda propuesta hasta comprobarla. No revelar ni intentar obtener pruebas privadas del juez. Probar comparadores positivos, negativos, límites y versionado; una prueba histórica mantiene reglas originales.

### Cierre M2

- [ ] Se dispone de un proceso reproducible por lotes, con cobertura real y fecha.
- [ ] Los nuevos problemas preparados permiten practicar sin copiar manualmente ejemplos.
- [ ] Repetición y fallo parcial no dañan borradores ni ficha válida.
- [ ] Las limitaciones de contenido y comparadores se muestran explícitamente.
- [ ] La ampliación continua queda dividida en tareas de volumen/concepto, no en un porcentaje artificial de completitud.

Roles: research, backend, database, QA, reviewer. Requisitos F-002–003, F-008–009, NF-011.

## 6. M3 — Cuaderno de resolución, diseño y productividad

**Objetivo:** que Algora sea una herramienta de estudio profesional, con interacción ágil y legible. Conservar identidad y CodeMirror 6. `DESIGN.md` es referencia de intención; CSS real es fuente de tokens.

| ID | Tarea | Prioridad / esfuerzo | Dependencias | Estado inicial |
|---|---|---|---|---|
| R-301 | Consolidar tokens, tipografía, colores semánticos y componentes existentes. | P2 / M | M0, M1 | POR VERIFICAR |
| R-302 | Refinar navegación, Inicio y catálogo con acciones prioritarias y filtros persistentes. | P1 / M | M1, R-206 | POR VERIFICAR |
| R-303 | Revisar cuaderno Operate/Read, paneles, tamaños, teclado, pestañas móviles. | P1 / L | R-105, R-106 | POR VERIFICAR |
| R-304 | Mejorar estados de guardado, conflicto, recuperación, ejecución y cancelación. | P1 / M | R-103–106 | POR VERIFICAR |
| R-305 | Mejorar resultados por prueba y diff con caracteres invisibles y diagnóstico original. | P1 / M | R-110 | POR VERIFICAR |
| R-306 | Revisar cambio de lenguaje, plantillas, archivo de salida, exportación y restauración. | P1 / M | R-105, R-106 | POR VERIFICAR |
| R-307 | Refinar tutor plegable, historial de consulta y consentimiento visible. | P1 / M | R-109 | POR VERIFICAR |
| R-308 | Revisar accesibilidad de CodeMirror, contraste, foco, teclado, zoom y reducción de movimiento. | P1 / L | R-301, R-303 | POR VERIFICAR |
| R-309 | Medir apertura, búsqueda, fluidez, bundle y consumo; optimizar solo cuellos demostrados. | P2 / M | R-303, R-206 | PENDIENTE |
| R-310 | Estudiar modo concentración, atajos adicionales y mejoras rápidas de práctica. | P2 / M | R-303, R-308 | PENDIENTE |

### Criterios de diseño y aceptación

- [ ] Comparar pantallas antes/después, claro y oscuro, en tamaños representativos (por ejemplo 360, 768, 1024, 1440 y 1920 px, ajustables al entorno).
- [ ] Ejecutar recorrido de primera práctica y recuperación con teclado; no ocultar acciones esenciales en móvil.
- [ ] Conservar foco, historial de editor, texto y lenguaje al cambiar de panel o procesar respuestas asíncronas.
- [ ] No crear un sistema visual paralelo ni sustituir CodeMirror por Monaco. Usar logo SVG existente cuando corresponda.
- [ ] Priorizar información útil frente a tarjetas, gradientes y gráficos ornamentales. No mostrar datos falsos ni funciones futuras como operativas.
- [ ] Verificar objetivo WCAG 2.2 AA con comprobaciones automáticas y manuales; documentar limitaciones, no certificar sin evidencia.

Roles: UI/UX, frontend, QA. Skills: `impeccable`, `web-design-guidelines`, `vercel-react-best-practices`, `typescript-pro`, `playwright-expert`. Requisitos F-001, F-004–010, F-012, NF-005–006.

## 7. M4 — Tutor pedagógico fiable y privado

**Objetivo:** aumentar la calidad de ayuda sin convertir el tutor en generador automático de soluciones ni depender de un proveedor gratuito particular.

| ID | Tarea | Prioridad / esfuerzo | Dependencias | Estado inicial |
|---|---|---|---|---|
| R-401 | Inventariar contrato `AIProvider`, integración local y salida estructurada reales. [Configuración de claves en Ajustes](docs/verificacion.md#identificación-de-proveedor-y-claves-del-tutor); queda pendiente la prueba con credenciales de NVIDIA. | P1 / S | M0, R-109 | EN CURSO |
| R-402 | Crear corpus de evaluación de tutor con retos y código autorizados de Java, C y C++. | P1 / M | R-401, R-201 | PENDIENTE |
| R-403 | Auditar niveles de ayuda, exactitud, complejidad y conservación del planteamiento. | P1 / M | R-402 | PENDIENTE |
| R-404 | Refinar instrucciones versionadas y validación de salida; evitar revelar solución prematuramente. | P1 / M | R-403 | PENDIENTE |
| R-405 | Probar consentimiento por consulta, cancelación, timeout, cuota y respuesta inválida. | P1 / M | R-109, R-401 | POR VERIFICAR |
| R-406 | Evaluar modelos locales y remotos realmente disponibles, coste, términos y privacidad. | P2 / M | R-402, R-405 | PENDIENTE |
| R-407 | Mejorar contexto, límites de consumo y diagnóstico del proveedor; sin envíos automáticos. | P2 / M | R-403, R-405 | POR VERIFICAR |
| R-408 | Estudiar streaming o acciones pedagógicas adicionales si el contrato y las pruebas lo permiten. | P2 / M | R-404, R-407 | DIFERIDA |

### 7.1 Batería de evaluación sugerida

Evaluar cada proveedor sobre los mismos casos autorizados y versiones de instrucciones. Incluir: pregunta orientadora sin solución, error de sintaxis, error de formato, excepción, algoritmo incorrecto, alternativa con restricción «sin sort», complejidad temporal y espacial, caso límite, comparación y solicitud explícita de solución. Añadir respuesta estructurada inválida y contenido que intente cambiar instrucciones del tutor. Revisar resultados por una persona o referencia contrastada, no por autocalificación del mismo modelo como única evidencia.

Indicadores: exactitud del diagnóstico, adecuación al nivel, respeto de restricciones, conservación del razonamiento, siguiente paso útil, formato válido, latencia, consumo y error de proveedor. Registrar conjunto, modelo, fecha y versión de instrucciones. No elegir modelo solo por tamaño o benchmark general. El modelo local puede ser preferible por privacidad; el remoto requiere consentimiento y condiciones vigentes verificadas.

Para R-402–407 aplicar `prompt-engineer` y, al tocar contexto, consentimiento o salida, `secure-code-guardian`. Usar la [rúbrica y los niveles de evidencia](docs/verificacion.md#evaluación-del-tutor); el corpus y la evaluación técnica no autorizan inferencia remota ni la selección de otro modelo.

### Cierre M4

- [ ] Tutor básico y plan siguen funcionando sin proveedor de IA.
- [ ] No se envían notas automáticamente ni consultas remotas sin consentimiento específico.
- [ ] Se puede cancelar; las respuestas tardías no modifican código ni cambian proveedor.
- [ ] La solución completa exige confirmación; un diff no se aplica si el editor cambió.
- [ ] Existe evaluación de calidad con ejemplos, fallos conocidos y decisión de proveedor explícita, sin prometer gratuidad ilimitada.

Roles: ai-engineer, backend, frontend, security y QA. Requisitos F-012, F-016, NF-001, NF-004, NF-010–012.

## 8. M5 — Clasificación pedagógica y aprendizaje explicable

**Objetivo:** mejorar el sistema actual basado en evidencias antes de introducir modelos probabilísticos. La escasez de clasificaciones revisadas es un cuello de botella: un algoritmo más sofisticado no corrige etiquetas incorrectas.

| ID | Tarea | Prioridad / esfuerzo | Dependencias | Estado inicial |
|---|---|---|---|---|
| R-501 | Definir taxonomía revisable de conceptos, dificultad, prerrequisitos y confianza. | P1 / M | R-201, R-203 | EN CURSO — implementada en `feature/r-501-taxonomia` ([verificación local](docs/verificacion.md#taxonomía-pedagógica-versionada-r-501)); pendiente de integración |
| R-502 | Revisar lotes de fichas y registrar justificación/procedencia; separar etiquetas provisionales. | P1 / L | R-501, R-204 | EN CURSO — mecanismo de promoción implementado en `feature/r-502-revision-clasificaciones` ([verificación local](docs/verificacion.md#revisión-de-clasificaciones-por-lotes-r-502)); pendiente de integración y de ejecutar lotes reales revisados |
| R-503 | Auditar reglas de 60 días y autonomía/consolidación; deduplicación y fechas. | P1 / M | M1, M0 | HECHA para la regla cronológica — [PR #8 integrada](https://github.com/ifonlob/Algora/pull/8), [regresión](docs/verificacion.md#cronología-de-repasos-r-503) |
| R-504 | Auditar observaciones de 30 días y comparación de revisiones/pruebas compatibles. | P1 / M | R-104, R-110 | HECHA — [PR #16 integrada](https://github.com/ifonlob/Algora/pull/16) y [verificación en PostgreSQL](docs/verificacion.md#observaciones-de-30-días-y-comparación-compatible-r-504) |
| R-505 | Hacer trazables indicadores, evidencias, clasificación y versión de reglas. | P1 / M | R-503, R-504 | EN CURSO — [trazabilidad y reconstrucción](docs/verificacion.md#trazabilidad-de-los-indicadores-r-505); pendiente de integración |
| R-506 | Modelar grafo de prerrequisitos acíclico y validar relaciones, sin bloquear libre elección. | P2 / L | R-501, R-502 | EN CURSO — implementada en `feature/r-506-grafo-prerrequisitos` (grafo consultable desde la taxonomía `taxonomia-v1`, sin persistencia ni bloqueo; aristas solo `SUGERENCIA_PEDAGOGICA` taxonómicas en este incremento); no HECHA: las aristas revisadas las aportan el uso de R-502/lotes reales y el grafo no se cablea a recomendación (R-507/R-609) |
| R-507 | Mejorar recomendador por refuerzo, consolidación y reto siguiente con razones explícitas. | P1 / M | R-502, R-505 | EN CURSO — implementada en `feature/r-507-recomendador` ([verificación local](docs/verificacion.md#recomendador-con-razones-explícitas-r-507)); integrada en develop, pendiente de auditoría integral |
| R-508 | Mejorar sesiones, reflexión, repaso y vencimiento; respetar código oculto inicialmente. | P2 / M | R-503, R-303 | EN CURSO — precisión del cierre (código en blanco) y fecha de vencimiento expuesta en `feature/r-508-sesiones-repaso` ([verificación local](docs/verificacion.md#sesiones-reflexión-y-repaso-r-508)); integrada en develop, pendiente de auditoría integral. El detalle de ficha sigue transportando borradores aunque la vista de repaso los oculte (fuera de alcance). |
| R-509 | Refinar panel de progreso y mapa de conocimientos con datos reales y accesibilidad. | P2 / L | R-505–507, R-301 | PENDIENTE |
| R-510 | Incorporar feedback sobre recomendaciones y revisar patrones de error descartables. | P2 / M | R-504, R-507 | PENDIENTE |

### 8.1 Ruta de conocimientos propuesta

Esta secuencia es orientativa, no universal ni equivalente a volúmenes oficiales. Revisar dependencias y ejercicios reales antes de etiquetar:

| Tramo | Conceptos prioritarios |
|---|---|
| Fundamentos | Entrada/salida, tipos, desbordamientos, condicionales, bucles, simulación simple. |
| Estructuras básicas | Arrays, cadenas, matrices, listas, conteo de frecuencias, Map/Set o equivalentes. |
| Eficiencia inicial | Complejidad, búsqueda lineal/binaria, ordenación, dos punteros, sumas prefijas y ventana deslizante. |
| Descomposición | Recursividad, divide y vencerás, estructuras de pila/cola, invariantes. |
| Estrategias | Greedy, backtracking, grafos, BFS/DFS y programación dinámica básica. |
| Profundización | Caminos mínimos, estructuras avanzadas, combinatoria, teoría de números y DP avanzada, según objetivos. |

Cada habilidad necesita definición, ejemplos, no-ejemplos, relaciones revisadas y criterios de aplicación. No deducir uso de un algoritmo exclusivamente por nombre de una clase o palabra clave. La IA puede proponer etiquetas, no publicarlas automáticamente como revisadas.

**Precisión operativa de la taxonomía (R-501).** La secuencia anterior es orientativa; la fuente canónica machine-readable es [`taxonomia-v1.json`](backend/src/main/resources/taxonomia-v1.json) (20 conceptos: los 14 `coreSkill` que ya derivaba `Learning.SKILLS`, sin cambio de salida, más 6 promovidos por aparecer como concepto en estimaciones y en esta tabla: Sumas prefijas, Dos punteros, Divisibilidad, Algoritmos voraces, Grafos y Programación dinámica). Cada concepto lleva `id` slug único, nombre único, tramo, definición, ejemplos y no-ejemplos; `prerequisites` son ids (arista A→B: «A prepara para B») y el grafo se valida acíclico con Kahn al cargar. Las escalas son las observadas en los datos: `level` entero 1–5 (el 0 de `CatalogTopics` es centinela interno, no nivel clasificable) y `confidence` ∈ {`BAJA`, `MEDIA`, `ALTA`}. El vocabulario solo provisional de las estimaciones (17 textos) queda en un anexo separado, nunca como concepto canónico en silencio. La taxonomía gobierna clasificaciones nuevas: no reescribe clasificaciones guardadas ni congela retroactivamente observaciones R-601, y no altera `needsReview`. Contrato completo en [arquitectura](docs/arquitectura.md#taxonomía-pedagógica-versionada-taxonomia-v1-r-501) y en [learning-engine](docs/learning-engine.md#taxonomía-pedagógica-taxonomia-v1-r-501).

### 8.2 Recomendador inicial

Conservar reglas vigentes y evaluar mejoras transparentes. Generar candidatos elegibles, priorizar repasos, conceptos objetivo y refuerzo, variar los retos y manejar «datos insuficientes». Propuesta experimental: `0.35*necesidad + 0.25*adecuacion + 0.20*repaso + 0.10*novedad + 0.10*objetivo`, con variables 0–1 y pesos versionados; no introducirla como fórmula científicamente calibrada ni sustituir silenciosamente el recomendador actual. Definir qué hacer ante valores ausentes y explicar motivos al usuario.

**Precisión operativa del recomendador (R-507).** La política vigente es `recomendaciones-v2` (sobre `pedagogia-v1`, sin cambios): tres familias como máximo —una por familia, sin repetir reto— en orden `REVIEW` (repaso vencido más antiguo) > `REINFORCE` (concepto objetivo sin aplicación autónoma vigente y/o dificultad observada) > `NEXT` (sin trabajo reciente con concepto primario objetivo o prerrequisito directo practicado), con desempates deterministas y razones derivadas de códigos/factores auditables. Sin candidato auditable en una familia, esta se omite (lista vacía = datos insuficientes en la API); no se rellena con marcadores. La fórmula ponderada experimental anterior **no** se adopta en R-507: queda como propuesta a comparar en R-609. Contrato completo en [arquitectura](docs/arquitectura.md#recomendador-explicable-recomendaciones-v2-r-507). En R-609 la fórmula se compara en sombra como `hibrido-v1` (mismos pesos, hipótesis sin calibrar) sin sustituir a v2: véase el contrato del comparador en [arquitectura](docs/arquitectura.md#recomendador-híbrido-en-sombra-hibrido-v1-r-609).

### Cierre M5

R-503 corrige la pérdida de fechas sin alterar los filtros (F-014, E2E-08). La regresión por API en PostgreSQL desechable verifica que un repaso anterior no consolida y uno posterior válido sí. R-504 completa las comprobaciones de compatibilidad y deduplicación. R-505 enlaza los registros que sustentan el cálculo vigente.

- [ ] Aumenta la clasificación revisada con justificación; la cobertura se informa con cifras reales.
- [ ] Repetir compilaciones o sesiones no duplica evidencia; retos provisionales y fallos de infraestructura no penalizan.
- [ ] Aplicación autónoma y consolidación respetan criterios y ventanas vigentes; cambios explícitamente versionados.
- [ ] El usuario puede inspeccionar observaciones y razones, descartarlas y elegir libremente cualquier reto.
- [ ] El plan ofrece recomendaciones útiles sin IA, sin confundir dificultad general, esfuerzo personal y dominio.

Roles: ai-engineer, research, backend, database, frontend, QA. Requisitos F-002, F-013–015, NF-011.

## 9. M6 — Aprendizaje adaptativo experimental: BKT, FSRS y análisis de código

**Estado inicial:** DIFERIDA hasta cerrar fundamentos de M5. **No son funcionalidades actuales.** Objetivo: comprobar si un método adaptativo añade valor sobre reglas sencillas, sin convertir el progreso en una puntuación opaca.

| ID | Tarea | Prioridad / esfuerzo | Dependencias |
|---|---|---|---|
| R-601 | Definir e implementar la captura trazable de oportunidades, elegibilidad versionada y reproducción cronológica. Implementada en `feature/r-601-evidencias-aprendizaje` (captura `oportunidades-v1` en modo sombra, copia v3, sin backfill); pendiente de integración tras la PR #23 de R-505 — no integrada, no HECHA. | P2 / M | R-107, R-503, R-505 |
| R-602 | EN CURSO — implementada en `feature/r-602-bkt` (apilada sobre R-501/R-204, sin integrar): núcleo puro `Bkt` (política `bkt-v1`, vector sintético sin calibrar), elegibilidad solo `INCLUDED`+`AUTONOMOUS_SOLVED`/`ASSISTED_SOLVED`, snapshot V10 reconstruible fuera de la copia v3 y lectura sombra `GET /learning/bkt/shadow`. No HECHA: falta la comparación y calibración de R-603. | P2 / L | R-601, R-502 |
| R-603 | EN CURSO — implementada en `feature/r-603-comparacion-bkt` (sobre `origin/develop` con R-602 integrada, integrada en develop, pendiente de auditoría integral): evaluación comparada derivada en sombra `GET /learning/bkt/evaluation` —predicciones previas al intento contra la línea base `tasa-historica-previa-suavizada-v1` (Laplace 1,1, solo historial anterior del mismo concepto), Brier/log loss y bandas con recuentos solo con soporte (n≥30 y ambas clases), generador sintético con semilla solo para pruebas—, sin persistencia nueva y sin tocar dashboard ni `pedagogia-v1`. No HECHA: sin datos reales con ambas clases el resultado es «no concluyente» y la decisión de incorporación es R-607. | P2 / L | R-602 |
| R-604 | EN CURSO — implementada en `feature/r-604-unidad-repaso` (apilada sobre R-608 Elo + R-508 sesiones/repaso, integrada en develop, pendiente de auditoría integral): decisión cerrada —unidad = el problema (su planteamiento), valoración explícita opcional `AGAIN`/`HARD`/`GOOD`/`EASY` solo al cerrar un repaso, nunca derivada— con captura aditiva V12 (`practice_session.review_rating`, copia v3/v2 verificada, observación R-601 sin cambios), núcleo puro FSRS-7 transcrito de `fsrs-rs` v7.0.0 y simulador determinista `memoria-sintetica-v1` frente a intervalos configurables en modo sombra ([decisión](docs/learning-engine.md#unidad-y-valoración-del-repaso-r-604-decisión-en-rama) y [verificación](docs/verificacion.md#unidad-y-valoración-del-repaso-r-604)). No HECHA: la paridad binaria `f32` con el binario ascendente, la petición en UI y cualquier activación son R-605; si el revisor exige esa paridad antes de integrar el núcleo, la comparativa numérica queda bloqueada a R-605. | P2 / L | R-508, R-601 |
| R-605 | EN CURSO — implementada en `feature/r-605-fsrs` (apilada sobre R-604, integrada en develop, pendiente de auditoría integral): prototipo FSRS-7 en sombra sobre las valoraciones explícitas ya almacenadas (política `fsrs-v1`, retención objetivo 0.90 provisional, núcleo transcrito de `fsrs-rs` v7.0.0 fijado en R-604), replay determinista por problema con reloj controlado (`computedAt` explícito), fallback `SIN_VALORACIONES` sin propuesta inventada, guarda anti-NaN `ESTADO_NO_FINITO`, snapshot V13 reconstruible fuera de la copia v3 y lectura sombra `GET /learning/fsrs/shadow`; jamás escribe `study.review_at`. No HECHA: la paridad binaria `f32` contra el binario ascendente sigue pendiente (sin `cargo` en el entorno) y la decisión de incorporación es R-607 ([contrato](docs/arquitectura.md#prototipo-fsrs-en-sombra-r-605) y [verificación](docs/verificacion.md#prototipo-fsrs-en-sombra-r-605)). | P2 / L | R-604 |
| R-606 | Evaluar análisis estático Java/C/C++ para señales de estructuras y patrones, sin ejecución adicional. | P2 / L | R-501, M1 | EN CURSO — integrada en develop (merge #36), pendiente de auditoría integral — prototipo léxico determinista `señales-v1` como propuestas, sin ejecución ni escritura de clasificaciones ([señales estáticas](docs/learning-engine.md#señales-estáticas-léxicas-r-606-señales-v1-implementado-en-rama)); pendiente de integración y de la decisión R-607 |
| R-607 | Decisión de incorporación, rechazo o continuidad de cada experimento. | P2 / M | R-603, R-605, R-606 |
| R-608 | EN CURSO — implementada en `feature/r-608-elo-adaptativo` (apilada sobre R-601/R-502/BKT R-602, integrada en develop, pendiente de auditoría integral): núcleo puro `Elo` (política `elo-v1`, K=32, rating inicial 1200 y anclas por nivel 800/1000/1200/1400/1600 sin calibrar), elegibilidad de primera oportunidad por problema solo `INCLUDED` autónoma/asistida con ancla revisada congelada (V11), snapshot fuera de la copia v3 y lectura sombra `GET /learning/elo/shadow`. No HECHA: falta validar su utilidad/activación, que exige datos (R-610/R-611). | P3 / XL | R-601, R-502 |
| R-609 | EN CURSO — implementada en rama `feature/r-609-recomendador-hibrido` (apilada sobre R-605/R-507, integrada en develop, pendiente de auditoría integral): comparativa en sombra `hibrido-v2` (pesos de §8.2 como hipótesis sin calibrar, renormalización sobre factores presentes, ausente ≠ cero, diversidad por concepto y factor de grafo R-506 con peso 0.10 solo en NEXT) con desglose por factor junto a la elección de `recomendaciones-v2` en `GET /learning/hybrid/shadow`, comparación opcional en Progreso, valoración explícita de repaso (V12) y captura persistente explícita de decisiones (V14, R-610), sin cambiar el dashboard ni `recomendaciones-v2`. No HECHA: sin datos reales suficientes la comparación es mecánica/no concluyente; deciden R-610/R-607 ([contrato](docs/arquitectura.md#recomendador-híbrido-en-sombra-hibrido-v1-r-609) y [verificación](docs/verificacion.md#recomendador-híbrido-en-sombra-r-609)). | P2 / L | R-507, R-602, R-506, R-608, R-605 |
| R-610 | EN CURSO — infraestructura en `feature/r-609-senales`: cortes estrictos `availableAt < predictAt` para BKT/Elo/FSRS con Brier/log loss frente a referencia determinista, comparación de rankings congelados por pares informativos y captura inmutable de decisiones/elecciones (V14) con copia v4; escenarios sintéticos identificados y abstención sin soporte. No HECHA: sin datos reales suficientes no hay conclusión de eficacia (deciden R-607/R-611). | P2 / L | R-602, R-608, R-605, R-609 |
| R-611 | EN CURSO — activación experimental en `feature/activacion-motor-adaptativo`: `hibrido-v2` como recomendador principal predeterminado (`GET /learning/experiment/dashboard/main` compone Inicio/Plan/Progreso desde el ranking híbrido, con `recomendaciones-v2` de referencia y fallback visible por familia, captura idempotente de la decisión mostrada y sugerencia extra de repaso FSRS sin tocar `study.review_at`); selector reversible en el plan (`Preferences.recommender`, defecto híbrido). No HECHA: activación experimental autorizada por el propietario sin eficacia demostrada; R-607 sigue decidiendo la continuidad con datos. | P2 / L | R-509, R-603, R-609, R-610, R-607 |

Seguimiento de R-105 y R-611: [regresión del flujo de práctica](docs/verificacion.md#flujo-de-práctica-tras-astra). R-607 permanece pendiente de validación empírica.
R-609/R-611: [cambio entre recomendaciones y evidencias durante pausas](docs/verificacion.md#cambio-entre-recomendaciones-2026-12-16).

### Secuencia de PR del motor adaptativo

Cada fila tiene una rama desde `develop` y un PR revisable. La rama se abre
cuando sus contratos y prerrequisitos están integrados. Se conservan las puertas
de M5 y M6; la autorización para experimentar no equivale a habilitar sus salidas
en el plan o el progreso. Véase [política y referencias](docs/learning-engine.md).

| Orden | Rama prevista | Puerta de aceptación |
|---|---|---|
| Previo | `fix/r-107-proteger-plan-personal`, `fix/r-503-cronologia-repasos`, R-504/R-505 | R-107 protege el destino; R-503 distingue repaso anterior y posterior; R-504/R-505 identifican qué hechos se pueden atribuir y reconstruir. |
| 1 | `feature/r-601-evidencias-aprendizaje` | Cierre idempotente, procedencia y exclusión explicables, reconstrucción tras exportar/restaurar en PostgreSQL; sin inventar historial. |
| 2 | `feature/r-602-bkt` | Fórmulas y rangos verificados, parámetros versionados, estado reproducible por concepto revisado, modo sombra. |
| 3 | `feature/r-506-grafo-prerrequisitos` | Taxonomía y aristas revisadas (R-501/R-502); DAG, recorridos y orden determinista; sin bloqueo de retos. Puede avanzar independientemente de BKT cuando cumpla sus propias dependencias. |
| 4 | `feature/r-608-elo-adaptativo` | Anclas revisadas, solo primeras oportunidades elegibles y dificultad del reto fija en el primer experimento; comparar contra una línea base. |
| 5 | `feature/r-605-fsrs` | Unidad y valoraciones decididas en R-604; paridad con referencia versionada, reloj fijo y conservación del calendario anterior. |
| 6 | `feature/r-609-recomendador-hibrido` | Candidatos y categorías auditables, ranking determinista, razones derivadas de datos, respaldo del recomendador vigente. |
| 7 | `feature/r-610-evaluacion-modelos` | Reproducción sintética aislada; evaluación temporal con recuentos, línea base y resultados «no concluyente» cuando falten datos. |
| 8 | `feature/r-611-experiencia-adaptativa` | Inicio, Progreso, Plan, Cuaderno y Ajustes consumen datos reales; sin pistas involuntarias; Playwright, accesibilidad y vuelta al plan base. |

### Estabilización del motor adaptativo activo

`hibrido-v2` permanece como motor predeterminado; `recomendaciones-v2` sigue
como referencia y respaldo operativo. La estabilización corrige defectos de
R-501/R-506/R-507/R-509/R-511 y R-601–R-611; no valida eficacia ni recalibra los modelos.

| Fase | Rama e incidencia | Base y puerta de aceptación |
|---|---|---|
| 1 · Elo y concurrencia | [`fix/adaptive-elo-concurrency` · #55](https://github.com/ifonlob/Algora/issues/55) · INTEGRADA (PR #61, merge `726195d`) | `origin/develop` con #54. PostgreSQL 17: regresión roja/verde, ráfagas con y sin nueva evidencia, huellas personales, restauración y primera sesión. |
| 2 · Decisiones y sesiones | [`fix/adaptive-decision-integrity` · #56](https://github.com/ifonlob/Algora/issues/56) · INTEGRADA (PR #62, merge `de129a7`) | Fase 1 integrada. Oferta visible congelada, trazabilidad hasta evaluación y sesiones/repasos verificados en Playwright. |
| 3 · FSRS-7 temporal | [`fix/fsrs-review-consistency` · #57](https://github.com/ifonlob/Algora/issues/57) · INTEGRADA (PR #63, merge `d1142c9`) | Fases 1–2 integradas. Propuesta vencida elegible, corte y orden reproducibles, calendario convencional intacto. |
| 4 · Evidencia y evaluación | [`fix/adaptive-evidence-evaluation` · #58](https://github.com/ifonlob/Algora/issues/58) · INTEGRADA (PR #64, merge `a87b522`) | Fases 1–3 integradas. Propiedades, oráculos y evaluación sin fuga ni afirmaciones de eficacia sin soporte. |
| 5 · Copia y reconstrucción | [`fix/adaptive-backup-integrity` · #59](https://github.com/ifonlob/Algora/issues/59) · INTEGRADA (PR #65, merge `8e345ec`) | Fases 1–4 integradas. Exportación, rechazo sin efectos, compatibilidad y equivalencia tras restaurar en PostgreSQL 17. |
| 6 · Selección e interfaz | [`fix/adaptive-selection-ux` · #60](https://github.com/ifonlob/Algora/issues/60) · EN CURSO | Fases 1–5 integradas. Elegibilidad y orden reproducibles, errores y estados vacíos diferenciados, accesibilidad, flujo completo de práctica con AC oficial versionado y recorridos de navegador. |

Cada fase abre una PR hacia `develop` desde la base comprobada, con
`scripts/task check`, revisión independiente y CI Gate del HEAD publicado.
La integración es manual. Las pruebas que escriben, restauran o eliminan
datos se ejecutan solamente en instancias desechables.

### Condiciones de investigación

- BKT clásico: observaciones binarias fiables, priors y probabilidades de aprendizaje/acierto/error explícitas. No convertir cada compilación, error sintáctico o pista en evidencia binaria. No afirmar calibración poblacional a partir de un solo usuario. Pruebas de rangos, actualizaciones, orden temporal y deduplicación.
- FSRS: definir qué es recordar/aplicar un concepto, qué significa cada valoración y si el repaso es del mismo problema o uno equivalente. No inferir rating por tiempo empleado. Verificar licencia y versión de la implementación elegida. No alterar calendario vigente antes de evaluar.
- Análisis estático: herramientas como un parser de Java pueden identificar estructuras sintácticas, no demostrar corrección o dominio; evaluar parsers apropiados para C/C++ aparte. No ejecutar código libre fuera del runner ni enviar fuentes automáticamente a terceros.
- Guardar evidencias de experimentos y comparar con baseline. Mantener el sistema vigente como fallback y permitir desactivar el experimento. Si no mejora decisiones de estudio, no desplegarlo.

### Criterios de aceptación para pasar a producción local

Existe beneficio definido y observado sobre el sistema de reglas; cálculos deterministas y probados; datos y parámetros trazables; UI indica incertidumbre y diferencia de estimación frente a evidencia; no se pierden sesiones o calendarios al migrar; reversión comprobada; funciona sin LLM. Si faltan datos, cerrar como experimento no concluyente en lugar de inventar porcentajes.

## 10. M7 — Algora Visual Lab y aprendizaje interactivo

**Estado inicial:** DIFERIDA, propuesta. Se trata de visualizadores de algoritmos conocidos, no de un depurador que ejecuta arbitrariamente el código del alumno. Objetivo: unir comprensión visual con práctica del catálogo.

| ID | Tarea | Prioridad / esfuerzo | Dependencias |
|---|---|---|---|
| R-701 | Diseñar alcance, navegación y modelo de pasos de un algoritmo; revisar licencias de referencias externas. | P2 / M | M3, R-501 |
| R-702 | Construir motor determinista de pasos, controles y estado reproducible. | P2 / L | R-701 |
| R-703 | Primeros visualizadores: búsqueda lineal y binaria, Bubble/Selection/Insertion Sort. | P2 / L | R-702 |
| R-704 | Añadir código revisado, invariantes, complejidad, casos y enlaces a retos clasificados. | P2 / M | R-703, R-502 |
| R-705 | Probar paso atrás, pausa, entradas vacías/duplicadas, teclado y movimiento reducido. | P2 / M | R-703, R-308 |
| R-706 | Ampliar conteo de frecuencias, dos punteros, sumas prefijas, ventana deslizante. | P2 / L | R-704, R-705 |
| R-707 | Añadir recursividad, pila de llamadas, divide y vencerás, grafos y DP por incrementos. | P3 / XL | R-706 |

### Diseño pedagógico del primer incremento

Una pantalla debe mostrar datos editables, paso actual, operación destacada, contadores definidos, pseudocódigo o implementación de referencia y explicación breve. Avance, retroceso, pausa y velocidad; la animación no debe ser la única forma de entender. Usar un modelo determinista que permita reconstruir estados anteriores; limitar tamaños de entrada para mantener fluidez. Mostrar complejidad teórica con supuestos y no inferirla de la cantidad de pasos de un único ejemplo.

Enlaces a retos con clasificación revisada, con advertencia de que el tema orienta el algoritmo. No marcar habilidad consolidada por mirar una animación. Una actividad de comprensión o práctica posterior puede aportar evidencia según reglas aprobadas. No copiar implementación, recursos ni diseño de otras plataformas sin licencia y atribución.

### Cierre M7 inicial

Visualizadores correctos y reproducibles de cinco algoritmos básicos, entradas editables, controles accesibles, explicación comprobada, código de referencia revisado y retos relacionados cuando existan. Pruebas de estados y navegación; ninguna función simulada se presenta como ejecución real del código libre.

## 11. M8 — Integraciones externas y despliegue remoto (alcance opcional)

**Estado inicial:** DIFERIDA. El producto actual no tiene cuentas ni autenticación remota. No exponer frontend, backend, base o runner simplemente cambiando la dirección de escucha.

| ID | Tarea | Prioridad / esfuerzo | Dependencias |
|---|---|---|---|
| R-801 | Investigar si existe mecanismo oficial autorizado para verificar envíos/veredictos. | P3 / M | R-201 |
| R-802 | Decidir utilidad, permiso, privacidad y modelo de identidad de integración oficial. | P3 / M | R-801 |
| R-803 | Si se autoriza, prototipo de verificación con procedencia distinta de declaración manual. | P3 / L | R-802, R-104 |
| R-804 | Definir requisitos reales de acceso remoto y modelo de amenazas. | P3 / L | M1 |
| R-805 | Diseñar autenticación/autorización y separación de datos según alcance elegido. | P3 / XL | R-804 |
| R-806 | Diseñar aislamiento reforzado de runner, cuotas y protección operativa para acceso remoto. | P3 / XL | R-804, R-101 |
| R-807 | Diseñar despliegue, TLS, secretos, backup, observabilidad, actualizaciones y recuperación. | P3 / XL | R-805, R-806 |
| R-808 | Validar seguridad end-to-end y decidir si publicar o mantener local. | P3 / L | R-807, M4 |

No automatizar acceso privado, resolver captchas, extraer casos secretos ni enviar código al juez por vías no autorizadas. Si no hay integración permitida, conservar el flujo manual. El despliegue personal remoto y el multiusuario público son alcances distintos; definir propiedad de datos, credenciales, límites, consentimiento, aislamiento y mantenimiento antes de elegir arquitectura. Una implementación experimental local no acredita seguridad de producción. No usar credenciales personales ni datos reales como fixtures de prueba.

## 12. Calidad continua y mantenimiento

Estas tareas se aplican en todas las fases:

| ID | Actividad | Frecuencia / criterio |
|---|---|---|
| R-Q01 | Pruebas de regresión de guardado, ejecución, tutor y copias. | Cada cambio que afecte invariantes. |
| R-Q02 | Revisión de dependencias, vulnerabilidades y licencias. | Ante cambios y revisiones programadas; no actualización masiva sin tests. |
| R-Q03 | Capturas y comprobación visual antes/después. | Cambios de interfaz relevantes. |
| R-Q04 | Revisión de migraciones, compatibilidad y rollback. | Cada cambio de persistencia o formato. |
| R-Q05 | Revisión de términos, cuotas y modelos externos. | Antes de añadir/cambiar proveedor o fuente. |
| R-Q06 | Actualizar documentación y decisiones de arquitectura. | Junto con cambio de contrato o alcance. |
| R-Q07 | Validar restauración y recuperación operacional. | Después de cambios relevantes y en revisiones de mantenimiento. |
| R-Q08 | Auditar exposición local y aislamiento. | Tras cambios de host, runner o despliegue. |

## 13. Indicadores, baseline y puertas de calidad

Registrar valores reales; no fijar resultados objetivo hasta M0, salvo garantías de seguridad/integridad. La fecha, entorno y definición acompañan cada medición.

| Área | Indicador | Método / interpretación |
|---|---|---|
| Integridad | Pérdidas silenciosas en pruebas de guardado, conflictos y restauración | Debe ser cero en escenarios aceptados; cualquier caso confirmado es P0. |
| Runner | Perfiles disponibles tras probe real | Recuento de perfiles verificados, no mera detección de ejecutables. |
| Seguridad | Incidentes de acceso fuera de frontera en pruebas controladas | Cualquier fallo crítico bloquea la fase; no afirmar cobertura absoluta. |
| Catálogo | Descubiertos, fichas, muestras, revisados e incidencias | Recuento independiente por volumen y fecha; cobertura con denominador. |
| Productividad | Pasos y duración de primera práctica | Recorrido reproducible, arranque frío/caliente separados. |
| Experiencia | Regresiones de interfaz, teclado y temas | Pruebas E2E y verificación visual/manual. |
| Tutor | Exactitud, respeto de nivel, privacidad, formato y cuota | Corpus común y revisión de respuestas; HTTP 200 no basta. |
| Aprendizaje | Evidencias elegibles, observaciones trazables, utilidad de recomendaciones | No usar número de compilaciones como nota de habilidad. |
| Repaso | Intentos completados y transferencia a problemas similares | Conservar incertidumbre y ayuda utilizada; no penalizar tiempo. |
| Rendimiento | Latencia de apertura, guardado, búsqueda, ejecución | Distribución y entorno documentados, no porcentajes inventados. |

### Puertas de calidad

- Antes de ampliar catálogo: importador conserva datos y fuentes permitidas.
- Antes de valorar dominio: clasificación revisada, evidencia elegible y cálculo explicable.
- Antes de incorporar un modelo: consentimiento, condiciones, calidad y coste verificados.
- Antes de habilitar un compilador: aislamiento y probe real satisfactorios.
- Antes de desplegar remotamente: nuevo modelo de amenazas, autenticación/autorización según alcance, runner reforzado y pruebas reales.
- Antes de declarar una tarea HECHA: criterios de aceptación y evidencia reproducible.

## 14. Riesgos y mitigación

| Riesgo | Impacto | Mitigación / tarea |
|---|---|---|
| Pérdida de borrador por concurrencia o desconexión | Crítico | R-105–107, pruebas con dos pestañas y copia comprobada. |
| Fallo de aislamiento del runner | Crítico | R-101–103, fallo cerrado, no ampliar exposición. |
| Fuga de código o notas a proveedor | Alto/crítico | R-109, R-405, consentimiento y contexto acotado. |
| Cambio de fuente o condiciones de uso | Alto | R-201–205, no extraer masivamente sin comprobar. |
| Clasificación errónea y recomendaciones engañosas | Alto | R-501–505, revisión y evidencia insuficiente. |
| Comparador inadecuado | Alto | R-110, R-210–211, versionado y estados explícitos. |
| Cuotas o retirada de modelo | Medio/alto | R-406–407, fallback local y funciones independientes. |
| Sobrecarga de contexto y conflictos multiagente | Medio | Tareas pequeñas, skills pertinentes, permisos delimitados y revisión. |
| Sobreingeniería del aprendizaje | Medio | R-601–607, modo sombra y decisión basada en beneficio. |
| Incompatibilidad de copias por renombrado | Alto | R-005, R-107; conservar `RETOLAB_*` y formatos hasta migración explícita. |
| Diseño genérico o regresiones por rediseño | Medio/alto | M3, `DESIGN.md`, capturas y pruebas. |
| Exposición remota prematura | Crítico | M8 diferido; no publicar puertos como solución. |
| Concentración en `WorkspaceApi` (340 líneas, 50 endpoints, constructor de 16 dependencias; origen de los conflictos repetidos al integrar ramas sombra) | Medio/alto | Deuda registrada (2026-12-12): no refactorizar hasta completar la auditoría integral; evaluación de separación por dominios en [auditoría integral](docs/auditoria-integral.md), sin cambio de contratos HTTP. |

## 15. Orquestación de agentes y skills

| Rol sugerido | Tareas preferentes | Skills pertinentes |
|---|---|---|
| Agente principal | Prioridades, contratos, dependencias, integración, decisión y verificación final. | `writing-plans` o skill de ejecución según el encargo; `verification-before-completion` para el cierre. |
| Backend | API, casos de uso, importación, guardado y reglas. | `spring-boot-engineer`, `api-designer` |
| Database | JDBC, PostgreSQL, Flyway, constraints, concurrencia, migraciones. | `postgres-pro`; `property-based-testing` si hay invariantes generables |
| Frontend | React, TypeScript, CodeMirror, estados, recuperación y contratos. | `typescript-pro`, `vercel-react-best-practices` |
| UI/UX | Operate/Read, tokens, accesibilidad y visualizaciones. | `impeccable`, `web-design-guidelines` |
| Runner | Perfiles, aislamiento, límites, estados, integración. | `python-pro`, `secure-code-guardian`; diferencial si cambia una frontera |
| Research | Fuentes autorizadas, clasificaciones, documentación y modelos vigentes. | Skills pertinentes a tema y comprobación de fuentes |
| AI engineer | Tutor, evaluación, aprendizaje y experimentos. | `prompt-engineer`, `secure-code-guardian` |
| QA | Regresión, navegador, contratos y dependencias reales. | `test-driven-development`, `playwright-expert` o propiedades según el caso |
| Seguridad / revisión | Auditoría independiente y revisión de invariantes. | `requesting-code-review`, `receiving-code-review`; `differential-review` para cambios sensibles |

Estos roles son funciones, no agentes configurados. Para selección, permisos, concurrencia, contexto y revisión, aplicar el [protocolo de orquestación y subagentes, §6.2](https://github.com/ifonlob/Algora/blob/5e191aa827f1fd0cbde3e4626f7e516d3d110158/AGENTS.md#62-orquestador-y-subagentes) y consultar el [inventario operativo](docs/skills.md).

## 16. Plantilla de tarea para el backlog

Usar esta plantilla en el sistema existente de seguimiento o en documentación de tareas. No crear un tracker paralelo si ya existe uno.

```markdown
### R-XXX - Titulo concreto
- Estado: PENDIENTE | POR VERIFICAR | EN CURSO | BLOQUEADA | HECHA | DIFERIDA
- Prioridad: P0/P1/P2/P3
- Esfuerzo: S/M/L/XL, tras inspeccion
- Requisitos: F-..., NF-...
- Invariantes: INV-...
- Dependencias:
- Objetivo y problema observado:
- Evidencia / pasos de reproduccion:
- Alcance y exclusiones:
- Archivos afectados (confirmados):
- Responsable / skills:
- Criterios de aceptacion:
  - [ ] ...
- Plan de pruebas y rollback si procede:
- Resultado real (fecha, entorno, comando):
- Limitaciones / riesgo residual:
- Cambios de documentacion:
```

Una tarea bloqueada debe explicar qué falta y cómo retomarla. Una tarea ya implementada puede cerrarse tras verificar el criterio, sin reescribirla para aparentar avance. Si una tarea no aporta valor, diferirla con razón.

## 17. Continuidad del incremento

R-107 y M1 se cerraron con las evidencias del [apartado 4](#4-m1--estabilidad-seguridad-e-integridad). Para continuar, selecciona las tareas elegibles según las dependencias de [catálogo](#5-m2--catálogo-completo-en-cobertura-progresiva) y del [motor adaptativo](#secuencia-de-pr-del-motor-adaptativo). Un P0 confirmado tiene precedencia.

## 18. Definition of Done y evolución del roadmap

Una tarea pasa a HECHA cuando se ha confirmado alcance, criterios, implementación (o existencia previa), tests pertinentes, verificación real cuando procede, revisión de seguridad/integridad, ausencia de regresiones conocidas y actualización documental. Un resultado bloqueado por credenciales, servicios o entorno queda POR VERIFICAR/BLOQUEADA con explicación, nunca HECHA por un mock.

Aplicar los [criterios de cierre del incremento, §17.2](https://github.com/ifonlob/Algora/blob/5e191aa827f1fd0cbde3e4626f7e516d3d110158/AGENTS.md#172-definition-of-done-del-incremento) y enlazar la evidencia actual en [docs/verificacion.md](docs/verificacion.md). Instalar o documentar una skill no cambia estados funcionales ni abre tareas nuevas por sí solo.

Al cerrar un incremento: revisar hallazgos, actualizar estado y evidencia, registrar riesgos, medir impacto con método explícito y decidir próximo trabajo. Mantener el roadmap vivo; no inventar fechas de lanzamiento o prometer cobertura total. Si cambia un requisito, actualizar `SPEC.md`; si cambia un contrato, `ARCHITECTURE.md` y documentación detallada; si cambia diseño, `DESIGN.md` y CSS de forma coordinada.

**Principio final:** primero fiabilidad y práctica real, después aprendizaje adaptativo y expansión. Algora debe crecer en utilidad, no solo en complejidad.
