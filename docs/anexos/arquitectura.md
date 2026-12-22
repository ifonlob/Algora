# Anexo A — Arquitectura de referencia

## Modelo de despliegue

Algora es una aplicación local, privada y monousuario, ligada a `127.0.0.1`, sin autenticación ni separación multiusuario en el estado actual.

```mermaid
flowchart LR
    U((Estudiante en su equipo)) <--> UI[React 19 · TypeScript · Vite 8 · CodeMirror 6]
    UI -->|API local /api/v1 · mismo origen| API[Spring Boot 3.5 · Java 21 · JDBC · Flyway]
    UI --> LOCAL[Preferencias y respaldo local del navegador]
    API -->|JDBC / migraciones versionadas| DB[(PostgreSQL 17 · Docker Compose)]
    API -->|CodeRunner · loopback · token efímero| RUN[Runner Python 3 separado]
    RUN -->|Bubblewrap + cgroups v2 · sin red| ISO[Caja de ejecución aislada]
    ISO --> CC[JDK 7 o 17 · GCC C17 · G++ C++11]
    API -->|AIProvider, consentimiento por consulta| IA[Proveedor IA opcional]
    API -->|Importación acotada, solo lectura| AER[¡Acepta el reto! (fuente oficial)]
    API <-->|Exportación / restauración JSON privada| BK[Copia privada del cuaderno]
```

Diagrama lógico de componentes; los puertos y protocolos efectivos se detallan en la documentación de instalación y en los contratos técnicos.

## Módulos lógicos del backend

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

## Decisiones de arquitectura

| Decisión | Criterio |
|---|---|
| Backend | Spring Boot, Java 21+, JDBC y Flyway; conservar stack actual |
| Frontend | React, TypeScript, Vite, CodeMirror 6; no sustituir por Monaco o Next.js por defecto |
| Datos | PostgreSQL 17 mediante Docker Compose; migraciones y compatibilidad por delante de cambios destructivos |
| Runner | Servicio Python separado, Bubblewrap y cgroups v2 mediante systemd de usuario en Linux; backend accede localmente a través de `CodeRunner`; no asumir Judge0 ni ejecutar código dentro de Spring |
| IA | `AIProvider` opcional y configurable; no acoplar producto a proveedor concreto |
| Importación | Fuentes públicas permitidas, cobertura explícita y escrituras conservadoras |
| Aprendizaje | Reglas basadas en evidencias; LLM no modifica indicadores; algoritmos probabilísticos son evolución |
| Despliegue | Local, ligado a `127.0.0.1`, una sola persona; no declarar autenticación o separación multiusuario existentes |

## Invariantas

- Un backend por base del cuaderno.
- Loopback por diseño: base, web y ejecutor ligados a `127.0.0.1`, sin socket de Docker dentro de la caja de ejecución.
- Aislamiento o nada: si Bubblewrap/cgroups no están disponibles, la ejecución se rechaza con diagnóstico de infraestructura.
- Nunca hay ejecución directa insegura.
- El tutor es opcional y no es autoridad de la corrección ni del progreso.
- Una ejecución local no es un envío ni un veredicto oficial.

## Navegación

[Anterior: docs/README.md](../README.md) | [Índice: docs/README.md](../README.md) | [Siguiente: Anexo B — Modelo entidad-relación](modelo-entidad-relacion.md)
