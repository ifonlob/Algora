# Algora — Arquitectura técnica y decisiones de ingeniería

> Referencia técnica para desarrollar, auditar y mantener Algora sin comprometer el aislamiento del código, la integridad del cuaderno ni la autonomía del aprendizaje.

| Campo | Valor |
|---|---|
| Documento | `ARCHITECTURE.md` |
| Revisión documental | 1.0 |
| Alcance | Local, privado, monousuario; Java, C y C++ |
| Referencias internas | `SPEC.md`, `DESIGN.md`, `ROADMAP.md`, `README.md`, `PRODUCT.md`, `docs/arquitectura.md`, `docs/verificacion.md`, `docs/development-workflow.md` |

## 0. Interpretación y fuentes de verdad

- **Base documentada:** tecnologías, comportamientos y garantías descritos por el proyecto. Los contratos específicos y sus límites se documentan en `docs/arquitectura.md`.
- **Contrato de arquitectura:** invariantes y criterios que deberán preservarse o comprobarse. No acredita su implementación efectiva.
- **Propuesta:** estructura, contrato o mecanismo recomendado cuando falte una definición en el código. No autoriza migraciones ni reescrituras por sí solo.
- **Pendiente:** dato que debe extraerse del repositorio o verificarse con pruebas reales.

`docs/arquitectura.md` conserva decisiones y contratos técnicos específicos del repositorio; este documento raíz ofrece el mapa global, fronteras y reglas de evolución. Consultar ambos antes de editar. Si divergen, determinar qué está implementado, qué está aprobado y qué debe cambiar; no mantener dos contratos incompatibles. Los comandos efectivos, variables, nombres de rutas y esquemas son los que se descubran en los fuentes, las migraciones, la configuración y `README.md`.

## 1. Objetivos arquitectónicos

1. Reducir la latencia y la complejidad percibida al practicar sin depender de servicios externos para funciones esenciales.
2. Separar ejecución de código no confiable del proceso web y del estado persistente.
3. Mantener el código editable, sus revisiones y las evidencias reproducibles.
4. Permitir importar contenido y ampliar el catálogo sin alterar el cuaderno personal.
5. Mantener al tutor como integración opcional y no como autoridad de la corrección o el progreso.
6. Ofrecer degradación controlada, copias portables y recuperación tras fallos.
7. Conservar una arquitectura comprensible para un proyecto individual, modular sin proliferar servicios.
8. Preparar ampliaciones mediante fronteras estables, sin asumir despliegue remoto ni multipropietario en el estado actual.

### 1.1 Decisiones de arquitectura

| Decisión | Base o criterio |
|---|---|
| Backend | Spring Boot, Java 21+, JDBC y Flyway; conservar stack actual. |
| Frontend | React, TypeScript, Vite, CodeMirror 6. No sustituir por Monaco o Next.js por defecto. |
| Datos | PostgreSQL 17 mediante Docker Compose. Migraciones y compatibilidad por delante de cambios destructivos. |
| Runner | Servicio Python separado, Bubblewrap y cgroups v2 mediante systemd de usuario en Linux. Backend accede localmente a través de `CodeRunner`. No asumir Judge0 ni ejecutar código dentro de Spring. |
| IA | `AIProvider` opcional y configurable, compatible con la API documentada. No acoplar producto a proveedor concreto. |
| Importación | Fuentes públicas permitidas, cobertura explícita y escrituras conservadoras. |
| Aprendizaje | Reglas basadas en evidencias; LLM no modifica indicadores. Algoritmos probabilísticos son evolución. |
| Despliegue | Local, ligado a `127.0.0.1`, una sola persona; no declarar autenticación o separación multiusuario existentes. |

El diseño preferido es un backend modular con un runner separado por frontera de seguridad, PostgreSQL y un frontend web. No introducir microservicios de negocio, Kubernetes, broker, event sourcing completo o múltiples bases de datos sin una necesidad medida.

## 2. Contexto del sistema

```mermaid
flowchart LR
    U[Estudiante en su equipo] --> UI[React + TypeScript + CodeMirror]
    UI -->|API local /api/v1| API[Spring Boot / Java 21+]
    UI --> LOCAL[Respaldo local y preferencias]
    API -->|JDBC / Flyway| DB[(PostgreSQL 17)]
    API -->|CodeRunner| RUN[Runner Python separado]
    RUN --> ISO[Bubblewrap + cgroups v2]
    ISO --> CC[Compiladores Java / C / C++]
    API -->|Importacion permitida| AER[Fuentes publicas de Acepta el reto]
    API -->|AIProvider, consulta consentida| LLM[Proveedor local o remoto opcional]
    U -->|Envio manual fuera de Algora| AER
    API --> BACKUP[Exportacion / restauracion JSON privada]
```

Diagrama lógico de componentes; los puertos y protocolos efectivos se detallan en la documentación de instalación y en los contratos técnicos. La conexión del navegador con el sitio oficial no representa una integración automática de envíos. El proveedor local o remoto se configura por el usuario; el backend conserva las restricciones de consentimiento.

## 3. Estructura del repositorio y responsabilidades

| Ruta / componente conocido | Responsabilidad |
|---|---|
| `frontend/` | Interacción, editor, navegación, preferencias, respaldo local, cliente API y estados de interfaz. |
| `frontend/src/styles.css` | Fuente efectiva de tokens CSS y estilos del sistema visual. |
| `backend/` | API local `/api/v1`, casos de uso, políticas, JDBC, Flyway e integración con runner, importación e IA. |
| `runner/` | Compilar y ejecutar en aislamiento, aplicar límites, gestionar artefactos temporales y diagnósticos. |
| `scripts/dev` | Arranque documentado de desarrollo local; leer antes de modificar. |
| `docs/arquitectura.md` | Contratos detallados y decisiones técnicas existentes. |
| `docs/verificacion.md` | Evidencias y comandos de pruebas ejecutadas. |
| `PRODUCT.md` | Descripción de producto existente. |
| `SPEC.md`, `DESIGN.md`, `ROADMAP.md`, `docs/development-workflow.md` | Requisitos, diseño, prioridades y flujo de trabajo. |

### 3.1 Módulos lógicos sugeridos

La siguiente división es conceptual. No crear paquetes o carpetas duplicados si el código ya ofrece fronteras equivalentes.

| Módulo | Responsabilidad | No debe hacer |
|---|---|---|
| Catálogo y fuentes | Identidad, fichas, volúmenes, clasificación y procedencia. | Sobrescribir datos personales al importar. |
| Cuaderno | Borradores, revisiones, notas, favoritos y estados de trabajo. | Reasignar ejecuciones históricas. |
| Pruebas y corrección | Versiones de pruebas, comparadores, resultados y orígenes. | Declarar aceptación oficial. |
| Ejecución | Coordinación, perfiles, trabajos y adaptación `CodeRunner`. | Ejecutar procesos arbitrarios en el backend. |
| Tutor | Consentimiento, contexto, niveles, `AIProvider`, validación e historial. | Alterar código o dominio automáticamente. |
| Aprendizaje | Sesiones, repasos, evidencias, observaciones y recomendaciones. | Confundir actividad con dominio o depender del LLM. |
| Datos personales | Exportación, restauración, borrado y generación de cuaderno. | Exponer secretos o mezclar dos cuadernos. |
| Configuración y operación | Perfiles, preferencias, estado de servicios y límites. | Permitir que el cliente eleve permisos del runner. |

### 3.2 Dirección de dependencias

Propuesta: casos de uso coordinan dominio y puertos; adaptadores concretan acceso a PostgreSQL, runner, HTTP externo y proveedores. El dominio de aprendizaje consume evidencia persistida y versionada, no resultados directamente de una respuesta del LLM. La capa de presentación no conoce secretos ni protocolos internos del runner. Evitar ciclos y repositorios genéricos que oculten las restricciones de un agregado. Mantener las abstracciones proporcionadas al tamaño del proyecto.

## 4. Invariantes de datos y confianza

| ID | Invariante |
|---|---|
| INV-01 | Un borrador pertenece a un reto y lenguaje; cambiar de lenguaje no altera otros borradores. |
| INV-02 | Una revisión identifica una instantánea exacta e inmutable de código y lenguaje para efectos históricos. |
| INV-03 | Toda ejecución referencia revisión, pruebas/versiones, comparador y perfil correspondientes al momento de ejecución. |
| INV-04 | Resultado local, estado de trabajo y veredicto oficial declarado son dimensiones independientes. |
| INV-05 | Una prueba sin salida esperada o comprobador válido no acredita corrección; una propuesta no validada no acredita dominio. |
| INV-06 | Una clasificación provisional nunca cuenta como evidencia de habilidad según las reglas vigentes. |
| INV-07 | Una importación incompleta o repetida no borra información válida ni datos personales. |
| INV-08 | Restaurar una revisión crea otra y conserva las anteriores. |
| INV-09 | Guardados antiguos o de otra pestaña no sobrescriben silenciosamente cambios nuevos o un cuaderno restaurado. |
| INV-10 | Cada consulta remota del tutor requiere consentimiento; las notas no se envían automáticamente. |
| INV-11 | Una sugerencia de código solo se aplica con acción explícita y coincidencia de revisión/código/lenguaje. |
| INV-12 | Compilar y ejecutar código no confiable requiere aislamiento disponible y límites; nunca fallback inseguro. |
| INV-13 | Los fallos de infraestructura no se convierten en evidencia negativa de habilidad. |
| INV-14 | Las copias privadas excluyen secretos; restaurar exige espacio personal vacío, validación y desactivación de permiso remoto. |
| INV-15 | Los resultados oficiales son declarados manualmente y asociados a la revisión enviada, no inferidos del runner. |

**G0 ratificada el 26-12-2026 (`INV-04`/`INV-15`).** El WS autorizado para envíos propios aporta una cuarta señal informativa (`remote_evidence = 'WS_CONTRASTED'`). Ni el ID ni el WS modifican el estado de trabajo, el resultado local, `official_result`, BKT, Elo o FSRS. Solo la confirmación humana explícita (`attested: true`) crea el resultado vinculado y `judge_link` con `binding = 'DECLARADO'`. Se preservan las reglas de aprendizaje y la valoración FSRS manual. El envío es exclusivamente humano; alterar esa semántica en S8 requiere aprobación adicional. Ensayos aislados G2 tras acreditar G1; publicación tras G1–G3. Véase [dossier operativo](docs/juez-oficial-autorizacion-y-operacion.md).

El [análisis semántico del editor](docs/editor-semantico.md) usa un cupo
aislado del ejecutor local. No crea revisiones ni resultados; solo una
edición explícita aceptada vuelve al flujo normal del borrador.

Convertir estas invariantes en pruebas de dominio, integración y E2E cuando sea posible. No exigir un rediseño de clases para introducir sus IDs; sirven para trazabilidad documental.

## 5. Frontend

### 5.1 Responsabilidades y estado

El frontend usa React, TypeScript, Vite y CodeMirror 6. La UI presenta rutas, mantiene interacción y sincroniza con la API. La autoridad de los borradores confirmados, revisiones, pruebas, ejecuciones, veredictos y aprendizaje reside en el backend y PostgreSQL. El navegador mantiene respaldo de pendientes y preferencias, no una base de datos paralela de resultados.

Separar conceptualmente:
- Estado del servidor: ficha, borradores confirmados, revisiones, resultados y progreso.
- Estado de sesión/editor: documento activo, selección, cursor, historial local, pestañas y paneles.
- Preferencias locales: tema, tamaño del editor y otros ajustes que efectivamente use la aplicación.
- Estado de operaciones: guardado, cola, importación, consulta de tutor, errores y conflictos.

No introducir otra librería de estado o caché sin inspeccionar el stack. Evitar `any` para contratos críticos, efectos que replican estado derivado, múltiples fuentes de la misma verdad y memoización indiscriminada.

### 5.2 Identidad del editor y sincronización

La clave lógica del documento es el par reto/lenguaje (y el contexto de cuaderno o sesión de repaso cuando corresponda). Las respuestas asíncronas se correlacionan con esa identidad y su versión, no con el componente visible en el momento de recibirlas. Preservar selección, historial de deshacer y scroll razonablemente. No recrear CodeMirror por cambios en resultados o estado de tutor. Revisar extensiones y accesibilidad reales de CodeMirror; las recomendaciones específicas de Monaco no aplican automáticamente.

El estado de guardado debe reflejar persistencia confirmada por API. Antes de cambiar de contexto, conservar modificaciones pendientes de forma recuperable. La restauración y borrado invalidan generación anterior del cuaderno. Almacenar borradores localmente con namespace suficiente para no mezclar reto, lenguaje y cuaderno; tratar cuota o indisponibilidad de almacenamiento como error visible.

### 5.3 Peticiones y errores

Usar cliente HTTP coherente con contratos reales, cancelación cuando proceda y control de respuestas tardías. Las peticiones GET pueden refrescarse sin reemplazar un borrador local pendiente. No reintentar ciegamente operaciones mutantes. Distinguir error de red, validación, conflicto y dependencia indisponible. No enviar secretos ni código a consola o herramientas de telemetría por defecto.

### 5.4 UX, accesibilidad y rendimiento

`DESIGN.md` dirige tokens, temas, modos Operate/Read, estados y responsive. Usar estados textuales, foco, teclado, pestañas pequeñas y paneles redimensionables. Evitar HTML no saneado en enunciados, diagnósticos o contenido de IA. Mantener el editor funcional si el tutor falla. Medir bundle, tiempos de apertura y fluidez con catálogo representativo antes de optimizar. Paginación y filtros deben evitar cargas innecesarias; virtualizar únicamente tras justificarlo.

## 6. Backend y API local

### 6.1 Capas y responsabilidades

- Controladores: HTTP, validación sintáctica, transformación de DTO y respuestas, no lógica extensa de negocio.
- Casos de uso/servicios: reglas de dominio, transacciones, coordinación de trabajos y control de consistencia.
- Acceso a datos: JDBC, consultas parametrizadas, mapeo explícito, repositorios adecuados a invariantes.
- Adaptadores: `CodeRunner`, `AIProvider`, fuentes del catálogo y configuración de terceros.

Spring Boot usa Java 21+; ello es independiente del JDK que compila los ejercicios. No imponer JPA ni añadir ORM por reflejo. Validar entradas en frontera y reglas semánticas en dominio; no confiar en validación frontend. No devolver trazas internas ni entidades sin contrato. No mantener transacciones abiertas durante descarga, inferencia o ejecución externa si puede evitarse.

### 6.2 Contrato de API

El prefijo documentado es `/api/v1`. Los nombres y payloads concretos requieren inspeccionar controladores, clientes y pruebas. Inventariar operaciones antes de cambiarlas. La siguiente tabla describe operaciones lógicas, no endpoints existentes.

| Familia | Operaciones | Condiciones críticas |
|---|---|---|
| Catálogo | Buscar/paginar/filtrar, consultar ficha y cobertura | ID estable, filtros y orden reproducibles, campos desconocidos explícitos. |
| Importación | Iniciar, consultar estado, reintentar cuando proceda | Idempotencia, progreso real, conservación de datos válidos. |
| Borradores | Leer/guardar por reto y lenguaje | Versión esperada, generación vigente, no sobreescritura silenciosa. |
| Revisiones | Crear, listar, comparar, restaurar | Código/lenguaje exactos, restauración no destructiva. |
| Pruebas | Consultar/crear/editar y seleccionar | Origen, validación, versión, salida opcional. |
| Ejecuciones | Crear trabajo, consultar, cancelar, resultados | Correlación con revisión y pruebas; estados explícitos. |
| Veredictos | Registrar/consultar manualmente | Revisión enviada, referencia, fecha, carácter declarado. |
| Tutor | Modelos/capacidades, consulta, cancelar, historial | Consentimiento por consulta, contexto limitado, revisión exacta. |
| Aprendizaje | Plan, sesión, cierre, repaso, progreso, observaciones | Eventos no duplicados, reglas versionadas y trazabilidad. |
| Datos | Exportar, validar/restaurar, borrar | Formato, relaciones, generación, exclusión de secretos. |
| Operación | Estado de ejecutor, perfiles, preferencias | Disponibilidad basada en probes; límites controlados por servidor. |

### 6.3 Política HTTP propuesta

Conservar convenciones reales si son coherentes. Documentar códigos y errores; usar 4xx para entradas inválidas o conflictos según contrato, 5xx para fallos del servicio, no para WA de una ejecución. Propuesta de error estructurado: `code`, `message`, `requestId`, detalles de campos permitidos y `retryable`; no incluir stack trace. Para conflictos, una respuesta útil puede incluir versión actual y acción de recuperación sin filtrar información ajena.

Trabajos largos: iniciar y devolver identificador, consultar estados y cancelar mediante contrato explícito. No bloquear una petición web indefinidamente. Los estados de trabajo, resultado de prueba y resultado de transporte no deben confundirse. Si se introduce idempotency key, ligarla a intención, payload y ámbito; reutilizarla con distinto código debe rechazarse o definirse claramente.

Los cambios incompatibles requieren migración, actualización coordinada de frontend y tests. Mantener formato de exportación y protocolo API como versiones independientes. No cambiar cabeceras internas heredadas de `RetoLab` sin auditar clientes y copias.

## 7. Persistencia, relaciones e integridad

### 7.1 Modelo lógico

Este diagrama describe relaciones de dominio; no es el esquema SQL efectivo. Consultar migraciones Flyway antes de fijar nombres, tipos, cardinalidades físicas y restricciones.

```mermaid
erDiagram
    PROBLEM ||--o{ DRAFT : has
    PROBLEM ||--o{ REVISION : has
    PROBLEM ||--o{ TEST_VERSION : defines
    PROBLEM ||--o{ CLASSIFICATION : classified
    PROBLEM ||--o{ SESSION : practiced
    REVISION ||--o{ RUN : executed
    REVISION ||--o{ OFFICIAL_VERDICT : declared_for
    REVISION ||--o{ TUTOR_QUERY : analyzed
    RUN ||--o{ TEST_RESULT : contains
    TEST_VERSION ||--o{ TEST_RESULT : evaluated
    SESSION ||--o{ EVIDENCE : produces
    PROBLEM ||--o{ REVIEW_ATTEMPT : reviewed
```

### 7.2 Datos y restricciones que preservar

| Concepto lógico | Datos relevantes e invariantes |
|---|---|
| Problema/fuente | Identidad estable oficial o personal, origen, metadatos, cobertura y procedencia. |
| Clasificación | Conceptos, dificultad, confianza, motivos y estado revisado/provisional. |
| Borrador | Reto, lenguaje, código, versión y contexto de cuaderno. Un vigente por par. |
| Revisión | Reto, lenguaje, código exacto, nombre/fecha si existen y referencia histórica. |
| Prueba/versiones | Entrada, esperado nullable, origen, estado de validación y comparador aplicable. |
| Ejecución | Revisión, perfil, pruebas exactas, estado, tiempos y diagnóstico acotado. |
| Resultado de prueba | Referencia a prueba/versiones, salida/esperado o referencia, discrepancia, estado y límites. |
| Veredicto | Revisión, valor declarado, fecha, referencia y procedencia manual. |
| Consulta | Revisión, contexto permitido, nivel, modelo, instrucciones, estado y respuesta. |
| Sesión/repaso | Problema, oportunidad de aprendizaje, fechas, reflexión, autonomía y código/lenguaje del intento cuando corresponda. |
| Evidencia | Hecho reproducible y referencias a origen, elegibilidad, periodo y reglas. |
| Observación/recomendación | Razones, referencias y estado; descartar no borra evidencia. |
| Generación de cuaderno | Mecanismo que permite detectar clientes previos a restauración/borrado. |

Aplicar restricciones de unicidad y referencias donde correspondan. Una relación histórica no debe depender únicamente de valores mutables de una ficha. Al editar pruebas o clasificaciones, preservar el significado de resultados/evaluaciones anteriores o invalidar explícitamente su elegibilidad futura. La elección entre versionar filas, instantáneas y referencias inmutables debe basarse en el esquema existente y costes reales.

### 7.3 Transacciones y concurrencia

- Guardado: comparación atómica de versión esperada y generación; no usar secuencia lectura-escritura sin protección frente a concurrencia.
- Restaurar revisión: crear nueva revisión y actualizar borrador coherentemente en transacción.
- Ejecución: capturar código/perfil/pruebas de forma consistente antes de delegar; no dejar un trabajo ejecutado sin identidad histórica.
- Importación: confirmar unidades de datos válidas sin destruir la última versión correcta; publicar cambios por etapas cuando convenga.
- Cierre de sesión: evitar doble contabilización mediante identificador estable y operación idempotente.
- Restauración de copia: validar estructura y relaciones antes de mutar; transacción o mecanismo equivalente con garantía de no dejar estado parcial silencioso.

No efectuar llamadas HTTP largas dentro de transacciones. Si un trabajo se persiste y luego se delega fuera de PostgreSQL, documentar recuperación ante caída entre ambas operaciones. No asumir entrega exactamente una vez; diseñar transiciones idempotentes o reconciliación.

### 7.4 Migraciones Flyway e índices

No editar migraciones aplicadas en entornos existentes. Usar migraciones nuevas y comprobar tanto base limpia como actualización con datos históricos. Cambios de columna/constraints requieren analizar valores nulos, duplicados, tiempos de bloqueo y compatibilidad. Ante migración potencialmente destructiva: copia comprobada y plan de recuperación; no usar `clean` para resolver fallos del desarrollo en un cuaderno real.

Inventariar índices y consultas reales. Candidatos a evaluar: identidad de problema, reto/lenguaje, filtros de catálogo, fechas de ejecuciones/sesiones y referencias frecuentes. No crear todos sin medir. Usar `EXPLAIN`/`EXPLAIN ANALYZE` sobre datos de prueba representativos; este último ejecuta la consulta, evitar operaciones de escritura sobre datos personales. Asegurar orden y paginación deterministas.

## 8. Flujos críticos

### 8.1 Guardado y recuperación

```mermaid
sequenceDiagram
    participant U as Editor
    participant L as Respaldo local
    participant A as API
    participant D as PostgreSQL
    U->>L: Conservar cambio pendiente con identidad y version
    U->>A: Guardar codigo con version esperada
    A->>D: Actualizacion condicionada por version y generacion
    alt Guardado confirmado
        D-->>A: Nueva version
        A-->>U: Confirmacion correlacionada
        U->>L: Marcar pendiente confirmado si coincide
    else Conflicto o fallo
        A-->>U: Error o conflicto
        U->>L: Conservar codigo recuperable
    end
```

Flujo de referencia, no protocolo literal. Una confirmación tardía de A no puede marcar como guardado el contenido B. Tras reconectar, consultar versión y contexto; no reproducir operaciones obsoletas de forma ciega. Si no se conoce resultado de una petición, resolver incertidumbre antes de sobrescribir. Ofrecer recuperación/descarga en UI.

### 8.2 Ejecución

```mermaid
sequenceDiagram
    participant U as Frontend
    participant A as Backend
    participant D as PostgreSQL
    participant R as CodeRunner / runner
    U->>A: Solicitar ejecucion del codigo y pruebas elegidas
    A->>D: Registrar revision y trabajo con contexto exacto
    A->>R: Delegar trabajo acotado
    R->>R: Compilar aislado y ejecutar cada entrada por separado
    R-->>A: Resultados, diagnosticos y estado
    A->>D: Persistir resultado asociado a la revision original
    U->>A: Consultar resultado / cancelar
    A-->>U: Estado y resultados de esa revision
```

La ubicación efectiva del comparador (runner/backend) se confirma en código. Puede compilarse una vez y reutilizar el artefacto entre muestras si cada ejecución mantiene estado de proceso independiente y aislamiento apropiado. No concatenar entradas, ni reutilizar un proceso del programa entre muestras sin justificación explícita. Fallos de compilación deben permitir distinguir pruebas no ejecutadas; cancelar no equivale a todas fallidas.

### 8.3 Importación

Descubrir fuentes permitidas → recuperar metadatos y archivos → validar identidad/procedencia y parseo → almacenar cambios válidos → informar cobertura e incidencias. Mantener registros de trabajos, errores y reintentos según implementación. Un HTTP exitoso no garantiza que el contenido sea completo o correcto; verificar estructura, tamaños y correspondencia entrada/salida. Conservar versión previa ante datos vacíos o truncados. No realizar inferencia de IA o ejecución de código importado sin autorización y frontera apropiadas.

## 9. Runner de código: frontera de seguridad

### 9.1 Perfiles conocidos

| Perfil local documentado | Herramientas y convención |
|---|---|
| Java | OpenJDK 17; `javac --release 7`; `solution.java`, clase `solution`, sin paquete. |
| C | GCC, modo C17, `solution.c`, `main`. |
| C++ | G++, modo C++11, `solution.cpp`, `main`. |

No afirmar equivalencia con compiladores o máquinas del juez. Consultar versiones efectivas en el host, probes y documentación oficial cuando se requiera compatibilidad. El backend usa Java 21+ sin alterar el perfil de ejercicios. Cambios de versión de JDK o flags se verifican con compilación y ejecución reales; el perfil conserva identidad/versionado.

### 9.2 Fronteras y contrato `CodeRunner`

Contrato lógico: recibir identidad de trabajo, código, perfil permitido, entradas separadas y límites aceptados por servidor; devolver estados, diagnósticos, resultados por prueba y datos necesarios para atribución reproducible. No permitir que el usuario especifique ejecutable arbitrario, flags sin validar, rutas del host, mounts, entorno de procesos o configuración de aislamiento. No enviar secretos ni conexión a PostgreSQL al sandbox.

El runner es el responsable de ejecutar compilación y programa bajo las políticas de aislamiento. El backend controla autorización local, límites de petición, selección de perfil y persistencia. El frontend no accede al runner directamente ni decide límites máximos de seguridad. Verificar transporte, timeouts, identidad de trabajos y protección del servicio interno en configuración real.

### 9.3 Aislamiento

**Base documentada:** Bubblewrap y cgroups v2, compilación y ejecución aisladas, sin red del anfitrión, límites de tiempo, memoria, procesos y salida. Esto describe la arquitectura, no certifica que el host actual resista todos los escenarios.

Requisitos de verificación:
- Disponibilidad efectiva de namespaces, mecanismos de aislamiento y delegación de cgroups en el entorno real.
- Directorios temporales por trabajo con permisos y montajes mínimos; fuentes, binarios y dependencias estrictamente necesarios, no directorio personal ni secretos.
- Ausencia de acceso a red del host y servicios internos; no resolver el fallo habilitando red o montando directorios sensibles.
- Control de CPU/tiempo real, memoria, procesos y salida de compilador y programa; validar límites máximos y comportamiento de terminación.
- Cancelación, timeout y limpieza en éxito, error y reinicio; controlar descendientes y artefactos temporales.
- Probes que prueben compilación y ejecución y no solo presencia del binario; no ofrecer un perfil si el entorno seguro no está disponible.

No deshabilitar medidas de seguridad para que un test pase. Los límites exactos dependen del host y perfiles; medir JVM y compiladores antes de imponer cifras copiadas del juez. Cgroups y Bubblewrap requieren configuración correcta y no equivalen automáticamente a aislamiento multiusuario hostil. No exponer este runner local a Internet sin nuevo análisis y aislamiento reforzado.

La terminación debe abarcar la unidad y sus descendientes, no solo el proceso lanzador; vincular el trabajo con sus artefactos temporales permite comprobar cancelación, plazo, fallo y reinicio sin afectar procesos ajenos. Separar las pruebas del contrato `CodeRunner` de las comprobaciones en el kernel y servicio de usuario reales. Revisar cambios de montajes, entorno, flags, límites y limpieza contra el contrato concreto de [docs/arquitectura.md](docs/arquitectura.md#perfiles-y-frontera-de-ejecución). Un probe real acredita el perfil probado; el análisis estático aporta evidencia sobre controles, no una certificación del aislamiento.

### 9.4 Estados, resultados y atribución

Modelo lógico: cola → compilación → ejecución → finalización. Ramas de cancelación y fallo; distinguir estados terminales e intermedios según contrato existente. Clasificación de resultados por prueba: coincide, discrepancia, observación sin esperado, error de ejecución, límite confirmado, no ejecutada, cancelada o infraestructura; nombres reales se obtienen del código.

El diagnóstico conserva información original de compilador/programa, con tamaños acotados y marcado de truncamiento. No mostrar un límite como causa cierta si la evidencia no permite distinguirlo de otra señal. Tiempo y memoria pertenecen al entorno local, no son benchmark comparativo del juez ni prueba de complejidad.

### 9.5 Comparación

Comparador actual documentado: normalizar `\r\n` a `\n` y conservar todo lo demás. Versionar política y pruebas. No cambiar normalización de espacios o salto final sin decisión explícita. Resultados parciales/truncados no acreditan coincidencia. Las extensiones de tolerancia numérica o comprobadores de soluciones múltiples deben identificar el problema, reglas y versión; nunca ejecutar comprobadores externos no confiables sin aislamiento y revisión.

## 10. Tutor IA y privacidad

### 10.1 Adaptador e integración

**Base:** interfaz `AIProvider`; proveedor configurable compatible con `/v1/models` y `/v1/chat/completions`, con salida estructurada. Primeras pistas y recomendaciones funcionan sin IA. Una integración local está documentada. No asumir streaming, function calling, un modelo concreto o soporte uniforme de todos los proveedores. Verificar catálogo, esquema, límites y condiciones actuales antes de incorporar uno.

Contrato lógico del tutor:
1. Resolver acción y nivel pedagógico; la solución completa requiere confirmación adicional.
2. Capturar revisión exacta y preferencias escritas para la consulta.
3. Preparar el extracto de la ficha pública cuando coincida la versión de fuente de la consulta. Si se adjunta ejecución, usar su versión de fuente e incluir como máximo dos entradas y extractos de sus diagnósticos.
4. Mostrar destino y exigir consentimiento para cada consulta remota; renovar la confirmación si se cambia la revisión, el adjunto o las preferencias de la consulta.
5. Delegar en `AIProvider`, acotar tiempo, tamaño y consumo, validar respuesta estructurada.
6. Persistir estado, revisión, modelo, versión de instrucciones y respuesta autorizada.
7. Presentar observación, hipótesis cuando proceda, siguiente paso y diff opcional. Aplicar cambio solo con confirmación y código/lenguaje coincidentes.

El proveedor no decide si una prueba pasó ni altera progreso. No usar fallback a proveedor remoto distinto ni de pago sin autorización. Ante error de salida, cuotas o timeout, permitir continuar la práctica y reintentar explícitamente cuando proceda.

### 10.2 Control de secretos y contenido

Credenciales en contexto de servidor adecuado, fuera de frontend, repositorio, exportaciones y logs. No copiar API keys al prompt. Tratar ficha, código, comentarios, diagnósticos y respuesta de IA como datos potencialmente no confiables; no permitir que cambien las instrucciones privilegiadas o habiliten herramientas. Renderizar Markdown/HTML con seguridad y escapar contenido de código. Excluir las notas, el enunciado privado y el objetivo del plan del contexto automático. La configuración de un proveedor no sustituye consentimiento de cada envío.

La configuración de arranque se carga desde el entorno. Una clave añadida en Ajustes sustituye esa configuración en memoria del backend hasta que se retire o reinicie el proceso. Se eligió memoria en lugar de guardar secretos del tutor en el cuaderno: no requiere copiar, migrar ni cifrar credenciales dentro de PostgreSQL, a cambio de volver a introducirlas tras reiniciar. Desde el navegador solo se puede seleccionar el endpoint fijo de NVIDIA o el configurado al arrancar. Una versión opaca vincula la confirmación y el trabajo en cola a una instantánea del proveedor. La migración V6 admite filas antiguas y las copias v1/v2 excluyen la versión efímera. Para volver a un binario anterior, usa una copia compatible en una base nueva según la [guía de distribución](docs/distribucion.md).

Para URLs configurables, distinguir proveedor local permitido de remoto autorizado; evaluar SSRF, redirecciones, resolución DNS y accesos a servicios internos. No aplicar una prohibición genérica de loopback que rompa deliberadamente un proveedor local autorizado. Restringir por caso de uso y configuración confiable. Evitar que mensajes del tutor construyan destinos o comandos.

### 10.3 Calidad pedagógica y coste

Versionar instrucciones junto con el contexto permitido y el esquema esperado cuando cambien; conservar la versión en el historial. Distinguir pruebas deterministas del servicio y del adaptador `AIProvider` (incluidos consentimiento, minimización, cancelación, validación y recuperación), disponibilidad real del proveedor y evaluación de respuestas con un corpus autorizado. La [rúbrica del tutor](docs/verificacion.md#evaluación-del-tutor) define cómo comparar versiones y modelos. No fijar proveedor «gratis para siempre». La evaluación del aprendizaje debe funcionar con todos los proveedores apagados.

## 11. Motor de aprendizaje y recomendaciones

### 11.1 Base determinista documentada

- Habilidades: ventana móvil de 60 días, solo clasificación revisada. Aplicación autónoma requiere dos retos distintos con muestra pública o prueba adicional validada superada durante sesión, reflexión y autonomía declarada. Consolidación añade evidencia de un repaso posterior de uno de esos retos.
- Observaciones: dos revisiones distintas en 30 días con indicios de formato, compilación, ejecución o límites; referencias accesibles y descarte sin borrar historia.
- Plan: objetivo, tiempo, conceptos, repasos y evidencia; «datos insuficientes» si no se puede recomendar.
- Repasos: intervalos en días configurables y ocultación inicial del código anterior.

No reimplementar reglas desde memoria: contrastar elegibilidad exacta, cómo se aplican fechas, clasificación, deduplicación, zonas horarias, estados y declaración de autonomía. Centralizar cálculo en backend o módulo responsable existente; frontend presenta resultado. No usar inferencias del LLM como hechos del motor.

### 11.2 Evolución propuesta: eventos y cálculo reproducible

Mantener hechos identificables: revisión ejecutada, prueba y resultado, cierre de sesión, reflexión, tipo de ayuda, revisión de clasificación y repaso. No es requisito implementar event sourcing completo; puede bastar una tabla o una consulta sobre datos ya existentes, si conserva procedencia. Versionar reglas y almacenar identificadores de evidencia usados en una valoración o permitir recalcularla reproduciblemente. Separar corrección de datos de alteración arbitraria del indicador.

### 11.3 Grafo y recomendador (propuesta)

Representar habilidades y aristas de prerrequisito revisadas. Verificar aciclicidad, ordenación topológica, caminos y manejo de nodos sin relaciones. Un prerrequisito orienta, no bloquea la elección libre. El recomendador genera candidatos elegibles y razones por refuerzo, consolidación y desafío. Una puntuación ponderada puede combinar necesidad, adecuación, vencimiento, novedad y objetivo (normalizados, con tratamiento de ausencias y desempate). Los pesos son hipótesis ajustables, no datos científicos. Registrar versión y evitar recomendar continuamente lo mismo.

### 11.4 BKT y FSRS (experimentos futuros)

BKT requiere oportunidades de aprendizaje diferenciadas y evidencia razonable de habilidad. Usar parámetros versionados y probabilidades iniciales explícitas. Para una observación binaria fiable con probabilidad de dominio p, error pese a saber s y acierto sin saber g:

- Correcto: posterior = p(1-s) / [p(1-s) + (1-p)g].
- Incorrecto: posterior = ps / [ps + (1-p)(1-g)].
- Transición de aprendizaje: p' = posterior + (1-posterior)t, con t probabilidad de aprendizaje.

Validar rangos y denominadores, ordenar eventos de forma determinista y evitar contar compilaciones repetidas. No transformar errores sintácticos o peticiones de ayuda en observaciones binarias automáticamente. Probar en modo sombra contra reglas actuales y datos suficientes; incertidumbre y ausencia de calibración deben ser visibles. No prometer estimación exacta.

FSRS u otro planificador adaptativo debe compararse con intervalos actuales. Resolver un problema no equivale a recordar una tarjeta: definir qué es una unidad de repaso, qué valoración registra el estudiante, cómo gestionar transferencia a problemas equivalentes y cambios de habilidad. No migrar automáticamente calendarios ni inferir ratings por tiempo de resolución. Conservar fallback simple, parámetros versionados y pruebas con reloj controlado.

## 12. Importación y ciclo de vida de contenido

El importador es una frontera de datos externos, no un acceso privilegiado al juez. Obtener URL, procedencia, autoría disponible, metadatos y muestras permitidas. No acceder a casos privados ni asumir licencia de redistribución. Registrar fuente, fecha, resultado y alcance de cada trabajo.

Criterios técnicos: validar dominios/destinos y redirecciones; limitar descarga, parseo, tamaño y concurrencia; usar reintentos y backoff proporcionados; cachear cuando esté permitido; conservar última versión válida; distinguir falta real de muestra de error de extracción; sanear contenido antes de presentación; no eliminar datos personales con actualización de catálogo. Los formatos de muestra deben preservarse salvo transformación documentada del comparador.

Cuando cambie una ficha, analizar impacto en pruebas y clasificación; no reescribir resultados pasados como si se hubiesen evaluado en la nueva versión. El esquema concreto de versionado se obtiene de migraciones. Proteger importación de URLs personales con reglas explícitas de acceso y tratar texto autorizado como contenido privado.

## 13. Copias privadas y compatibilidad

### 13.1 Formato y garantía de restauración

**Base:** exportación JSON de catálogo, muestras almacenadas, borradores, revisiones, pruebas, ejecuciones, veredictos, consultas, sesiones y relaciones. Excluye credenciales, caché y trabajos de importación. Restauración solo en espacio sin datos personales; no fusiona cuadernos. Formato 2 y lectura de formato 1 (código antiguo recuperado como Java). Tras restaurar, permiso de envío al tutor deshabilitado. Detecta pestañas antiguas al reiniciar o restaurar.

Arquitectura de referencia: parser con límites → identificación de formato → adaptación compatible → validación de relaciones y restricciones → comprobación de destino vacío → escritura atómica o mecanismo de recuperación verificado → actualización de generación → estado confirmado. No mezclar versión de API, migraciones SQL y formato JSON. No declarar que una copia es válida solo porque parsea JSON. Probar con datos reales de prueba, no sobre único cuaderno personal.

### 13.2 Identidad interna y marca

Algora es la marca visible. `RETOLAB_*`, cabeceras de API e identificadores heredados de copias aparecen en la descripción. No hacer reemplazo global de `RetoLab`; puede romper configuración, automatizaciones y restauración. Si se decide renombrar, inventariar todas las claves y consumidores, mantener aliases/transición cuando proceda y probar formatos históricos. No cambiar secreto, ruta, formato ni identificador silenciosamente por coherencia estética.

### 13.3 Estrategia de respaldo

Distinguir copia de producto (JSON portable) de copia operacional de PostgreSQL y configuración del host. Documentar qué se recupera en cada una. Probar restauración y relaciones antes de confiar en una copia. No guardar datos personales en Git, logs o artefactos de CI. Para una migración con riesgo, solicitar copia reciente validada y usar entorno de pruebas; nunca borrar volúmenes para reparar un problema sin autorización explícita.

## 14. Modelo de amenazas y controles

| Frontera / amenaza | Control y comprobación requerida |
|---|---|
| Código compilado o ejecutado no confiable | Sandbox, cgroups, sin red, mounts mínimos, perfiles permitidos, límites y fallo cerrado. |
| Compilador o procesos agotando recursos | Límites también durante compilación, concurrencia acotada, limpieza y cancelación. |
| Navegador/pestañas obsoletas | Control de versión, generación, validación backend, preservación de pendientes. |
| Acceso desde sitios web a servicios locales | Verificar binding, orígenes permitidos, protección de solicitudes mutantes y configuración CORS/CSRF según mecanismo real; loopback no es autenticación. |
| Datos externos maliciosos (HTML/URL) | Restricciones de destinos, validación de tamaños, saneado, renderizado seguro. |
| Inyección en SQL | JDBC parametrizado y validación de parámetros de orden/filtros; no interpolar entrada. |
| Copias malformadas o excesivas | Límites, validación relacional, atomicidad, no credenciales y confirmación de borrado. |
| Prompt injection y fuga a terceros | Contexto acotado, consentimiento, separación de instrucciones/datos, salida validada, sin permisos de ejecución para el LLM. |
| Secretos en repositorio o logs | Configuración local segura, redacción, revisión de cambios y exportaciones sin credenciales. |
| Datos personales en artefactos de pruebas | Fixtures sintéticas o autorizadas; no subir código/consultas personales a terceros sin permiso. |
| Dependencias de terceros | Revisar procedencia, revisiones fijadas cuando corresponda, cambios y scripts; no confundir integridad con auditoría de seguridad. |

El modelo actual es de uso local individual; ello no elimina ataques vía navegador, importación o programas no confiables. No dar por resuelto un control sin inspección. Para acceso remoto se necesita una revisión separada: autenticación, autorización, propiedad por recurso, sesiones, TLS, límites por usuario, aislamiento del runner en entorno adecuado, auditoría, copias, protección operativa y pruebas específicas. No basta cambiar la dirección a `0.0.0.0`.

## 15. Despliegue local y operación

**Base:** `./scripts/dev`, URL por defecto `http://127.0.0.1:5173`, PostgreSQL 17 iniciado con Docker Compose, backend Java 21+, runner Python y herramientas locales. No consta aquí el nombre de servicios, puertos internos, versiones de Node/Python o variables exactas; obtenerlos del repositorio.

Antes de arrancar: comprobar README, script, configuración, migraciones, compiladores, Bubblewrap y cgroups. Validar si el host ofrece capacidades necesarias. Documentar prerequisitos y acciones de recuperación; no habilitar privilegios amplios para resolver un fallo sin análisis. Mantener base de datos y servicios internos sin exposición innecesaria a red externa.

### 15.1 Disponibilidad degradada

| Componente caído | Comportamiento esperado |
|---|---|
| Proveedor IA | Tutor avanzado no disponible; pistas locales, catálogo, ejecución y guardado siguen operativos. |
| Runner | No iniciar ejecución insegura; editor y guardado disponibles si API funciona. |
| API / PostgreSQL | Mostrar pérdida de conectividad; conservar pendientes localmente si se puede; no inventar guardado ni progreso. |
| Fuente externa | Mostrar incidencia y usar catálogo válido almacenado. |
| Almacenamiento del navegador | Informar que el respaldo local no está garantizado; facilitar recuperación/descarga del contenido activo. |

### 15.2 Observabilidad y recuperación

Usar identificadores correlacionables de importación, ejecución y consulta. Registrar estado, duración, clase de fallo y versión de perfil/modelo cuando sea útil, evitando código completo, entradas privadas y secretos en logs. Exponer disponibilidad real y fecha de probe. Definir recuperación tras reiniciar procesos: trabajos en curso no deben permanecer eternamente aparentando actividad; reconciliar y distinguir cancelado, indeterminado o fallo técnico. No reiniciar trabajos con efectos remotos sin respetar consentimiento y cuotas.

La reconciliación se realiza tras Flyway y antes de iniciar los trabajadores del
backend. El runner retira artefactos de su puerto antes de anunciar sus perfiles.
Consulta [la política de reinicio y registros](docs/arquitectura.md#reinicio-de-trabajos-y-registros-operativos).

## 16. Rendimiento y escalabilidad proporcional

Medir antes de introducir caché, colas persistentes o virtualización. Línea base: tiempos de arranque y apertura de reto, búsqueda, guardado, ejecución por perfil, importación y tutor. Registrar equipo, versiones, número de fichas, estado de caché y concurrencia. Priorizar el camino del editor y persistencia frente a tareas de fondo. Limitar tamaño de diagnósticos, entradas y respuestas; conservar información suficiente para depurar y marcar truncamiento.

La [depuración interactiva](docs/depurador.md) tiene un cupo propio en el runner.
Cada motor se ejecuta en la caja de su sesión, con control de recursos verificado
antes de compilar. El navegador recibe valores copiados y una capacidad efímera;
la aplicación no ofrece consola nativa ni conexión a un proceso existente.

Paginación con orden determinista; evitar consultas por fila si generan cuellos de botella. Cargar detalles cuando sean necesarios. Las métricas de runner se interpretan con sus límites y no se usan como medición automática de dificultad. No usar rendimiento como excusa para omitir validación, aislamiento o copias.

## 17. Estrategia de pruebas

| Nivel | Objetivo |
|---|---|
| Unitarias backend | Reglas de evidencias, comparador, estados, validación, conflictos y adaptación de formatos. |
| Unitarias frontend | Identidad reto/lenguaje, respuestas tardías, estado de guardado, filtros, lógica de diff y estados accesibles. |
| Integración DB real | Migraciones, restricciones, transacciones, concurrencia, exportación/restauración y consultas. |
| Contratos | Cliente API, `CodeRunner`, `AIProvider`, estados, errores y versionado. |
| Runner real aislado | Compilar/ejecutar Java, C y C++, timeouts, salida, límites, cancelación, limpieza y probes. |
| E2E navegador | Recorridos de `SPEC.md`, CodeMirror, autoguardado, cambios de lenguaje, temas, tutor y recuperación. |
| Seguridad | Pruebas controladas de fronteras, límites y validación en entorno autorizado de desarrollo. |
| Pedagogía | Casos revisados de niveles de ayuda, evidencias, recomendaciones y ausencia de IA. |

Obtener comandos reales del repo; no asumir gestor JS o wrapper Maven concreto. La verificación documentada previa incluye navegador y PostgreSQL reales, importación, compilación/ejecución en tres lenguajes y restauración de copias; consultar `docs/verificacion.md` para detalle. Registrar lo probado de nuevo y lo no comprobado. Mocks prueban contratos y ramas, no equivalen a ejecución aislada real ni integración externa real.

Conservar puntos de prueba pequeños: reglas deterministas verificables sin IO cuando el diseño lo permita; puertos `CodeRunner` y `AIProvider` sustituibles en pruebas del coordinador; migraciones, bloqueos y restauración verificados con PostgreSQL 17 y datos desechables. Mantener el mecanismo de reloj y orden explícito en las pruebas que dependen de fechas o estados asíncronos. Elegir casos y tipo de evidencia mediante la [estrategia de pruebas](docs/verificacion.md#estrategia-de-pruebas); no reorganizar módulos ni instalar herramientas solo para adaptar un ejemplo de una skill.

## 18. Evolución y decisiones arquitectónicas (ADR)

Las siguientes son decisiones a preservar según la base, no ADR históricos inspeccionados:

| Tema | Decisión de referencia | Alternativa que no se adopta sin justificación |
|---|---|---|
| Editor | CodeMirror 6 | Sustituir por Monaco para cumplir documentación antigua. |
| Ejecución | Runner Python aislado | Ejecutar en Spring, fallback inseguro o migrar a Judge0 por defecto. |
| Datos | PostgreSQL/JDBC/Flyway | ORM o base diferente sin necesidad demostrada. |
| Tutor | Adaptador opcional | Proveedor obligatorio o LLM como evaluador único. |
| Aprendizaje | Evidencias explicables | Puntuaciones opacas, BKT sin calibración o ranking por velocidad. |
| Corrección | Comparador actual, procedencia | `trim()` indiscriminado o AC oficial inferido. |
| Marca | Algora visible, compatibilidad heredada | Renombrado masivo de RETOLAB_* y copias. |
| Despliegue | Local monousuario | Publicar servicios sin autenticación ni nuevo modelo de amenazas. |

Para cambios relevantes crear ADR en la ubicación acordada por el repo (propuesta `docs/adr/`): ID, fecha, estado, contexto, decisión, alternativas, consecuencias, migración/rollback, evidencias y enlaces a requisitos y tareas. No inventar fecha de decisiones antiguas. Mantener documentación raíz y `docs/arquitectura.md` alineadas.

## 19. Mantenimiento de contratos

El [flujo de contribución](docs/development-workflow.md) explica cómo verificar cambios. Identifica los invariantes y consumidores afectados; en cambios de seguridad, revisa qué control varía, a qué frontera afecta y cómo comprobarlo.

Cada cambio debe incluir objetivo, dependencias, contrato, migración si procede, riesgos, pruebas realizadas y limitaciones. Priorizar estabilidad y compatibilidad; no «modernizar» un módulo operativo por estética de arquitectura. No inventar endpoints, clases, resultados ni estadísticas. El revisor comprueba diffs, invariantes y evidencia real.

## 20. Inventario pendiente de contrastar con el repositorio

- Rutas exactas, DTO y códigos de error de `/api/v1`; protocolo backend-runner, timeouts y estados terminales.
- Tablas, constraints, índices, migraciones y política real de versiones/generaciones.
- Ubicación de comparador, estrategia de snapshot de pruebas y persistencia de resultados parciales.
- Perfiles efectivos, flags, límites, namespaces y cgroups; evidencia de pruebas de aislamiento.
- Configuración y almacenamiento de secretos, orígenes CORS, binding de servicios y URLs autorizadas.
- Estrategia de caché y respaldo frontend, conflictos y recuperación de sesiones.
- Implementación exacta del consentimiento, cancelación, historial, validación de respuesta y contexto del tutor.
- Reglas de ventanas de aprendizaje, relaciones y deduplicación; zona horaria y versiones de reglas.
- Formatos compatibles de copias, atomicidad efectiva, invalidación de pestañas y borrado.
- Comandos, versiones y artefactos de pruebas de `docs/verificacion.md`; correspondencia entre CodeMirror, los tokens efectivos y `DESIGN.md`.

**Regla de cierre:** ningún cambio arquitectónico debe comprometer la separación entre código, evidencias, servicios externos y seguridad del anfitrión. La arquitectura debe servir al flujo de aprendizaje, no convertirlo en una colección de tecnologías.
