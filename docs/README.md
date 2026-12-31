# Documentación de Algora

Índice general de la memoria académica del proyecto. Cada documento incluye navegación **anterior / índice / siguiente** y enlaces relativos entre todos los documentos de la carpeta.

Esta memoria documenta la versión publicada **v1.0.0** de Algora y, cuando se indica expresamente, el desarrollo vigente en la rama `develop`. Cada afirmación se contrasta con el código, las migraciones, los contratos técnicos y las evidencias de prueba del repositorio. No se presentan como implementadas funcionalidades pendientes, ni se inventan pruebas, métricas ni experiencias personales.

## Documentos principales

| # | Documento | Contenido |
|---|---|---|
| 01 | [Introducción, objetivos y alcance](01-introduccion.md) | Motivación, problemática, justificación, objetivos, público, alcance y metodología |
| 02 | [Descripción funcional](02-descripcion.md) | Funcionalidades, requisitos funcionales y no funcionales, historias de usuario, reglas de negocio, casos de uso y criterios de aceptación |
| 03 | [Instalación y configuración](03-instalacion.md) | Requisitos, instalación desde release y código fuente, dependencias, configuración, primer arranque y resolución de problemas |
| 04 | [Guía de estilos e identidad visual](04-guia-estilos.md) | Identidad, logo, colores reales, tipografía, componentes, tokens, responsive, temas y accesibilidad |
| 05 | [Diseño](05-diseno.md) | Arquitectura, modelo de datos, relaciones, clases, navegación, componentes, secuencias y decisiones justificadas |
| 06 | [Desarrollo](06-desarrollo.md) | Stack tecnológico, estructura, implementación frontend/backend/runner, algoritmos, integración y dificultades resueltas |
| 07 | [Pruebas](07-pruebas.md) | Estrategia, matriz de trazabilidad, unitarias, integración, E2E, concurrencia, seguridad y resultados reproducibles |
| 08 | [Despliegue y distribución](08-despliegue.md) | Docker, servicios, Flyway, CI/CD, distribución, releases, actualización, recuperación y verificaciones |
| 09 | [Manual de usuario](09-manual-usuario.md) | Guía paso a paso de todas las funcionalidades disponibles con capturas reales |
| 10 | [Conclusiones](10-conclusiones.md) | Objetivos alcanzados, resultados, limitaciones y mejoras futuras |

## Anexos

| Anexo | Contenido |
|---|---|
| [A. Arquitectura](anexos/arquitectura.md) | Arquitectura de referencia, invariantes, módulos y fronteras |
| [B. Modelo entidad-relación](anexos/modelo-entidad-relacion.md) | Esquema de datos, entidades, relaciones e índices |
| [C. API REST](anexos/api-rest.md) | Endpoints de `/api/v1`, cabeceras, operaciones y contratos |
| [D. Seguridad del sandbox](anexos/seguridad-sandbox.md) | Aislamiento de ejecución, Bubblewrap, cgroups v2, límites y recuperación |
| [E. Copias privadas](anexos/copias.md) | Exportación, restauración, borrado, versiones de copia y validación |
| [F. CI/CD](anexos/cicd.md) | Pipeline de Algora CI, CI Gate, Preparar distribución, releases y verificaciones |
| [G. Bibliografía](anexos/bibliografia.md) | Referencias primarias citadas en el proyecto |
| [H. Motor adaptativo](anexos/motor-adaptativo.md) | BKT, Elo, FSRS-7, grafo e híbrido: fundamentos, fórmulas, parámetros, ejemplos, pseudocódigo y limitaciones R-607 |

## Navegación rápida

[Inicio: README.md](README.md) | [01: Introducción](01-introduccion.md) | [02: Descripción](02-descripcion.md) | [03: Instalación](03-instalacion.md) | [04: Estilos](04-guia-estilos.md) | [05: Diseño](05-diseno.md) | [06: Desarrollo](06-desarrollo.md) | [07: Pruebas](07-pruebas.md) | [08: Despliegue](08-despliegue.md) | [09: Manual de usuario](09-manual-usuario.md) | [10: Conclusiones](10-conclusiones.md)

## Documentos relacionados del repositorio

| Documento | Ruta | Contenido |
|---|---|---|
| README del producto | [`../README.md`](../README.md) | Presentación del producto, funcionalidades, motor adaptativo, instalación, seguridad, testing, limitaciones |
| Especificación | [`../SPEC.md`](../SPEC.md) | Requisitos funcionales y no funcionales (F-xxx / NF-xxx) y aceptación |
| Arquitectura técnica | [`../ARCHITECTURE.md`](../ARCHITECTURE.md) | Decisiones de ingeniería, invariantes y fronteras |
| Diseño UX | [`../DESIGN.md`](../DESIGN.md) | Contrato de diseño y experiencia de usuario |
| Roadmap | [`../ROADMAP.md`](../ROADMAP.md) | Prioridades, hito del motor adaptativo y decisiones pendientes |
| Contratos técnicos | [`docs/arquitectura.md`](arquitectura.md) | Contratos detallados del API y decisiones existentes |
| Verificación | [`docs/verificacion.md`](verificacion.md) | Estrategia, ejecuciones y evidencias de prueba |
| Distribución | [`docs/distribucion.md`](distribucion.md) | Preparación, instalación y recuperación de la distribución |
| Guía Judge Bridge (Chrome/Brave) | [`docs/guia-extension-juez-bridge.md`](guia-extension-juez-bridge.md) | Instalación, emparejamiento, uso diario, errores y vuelta a D+ |
| Autorización y operación del juez | [`docs/juez-oficial-autorizacion-y-operacion.md`](juez-oficial-autorizacion-y-operacion.md) | G0 ratificada, contraste G1, bloqueos 403/429 y protocolo G2 |
| Recuperación v1.2.0 | [`docs/recuperacion-g2.md`](recuperacion-g2.md) | Laboratorio, evidencias, S8 y emparejamiento |
| Certificación v1.2.0 | [`docs/certificacion-v1.2.0.md`](certificacion-v1.2.0.md) | Preparación reproducible, navegadores, empaquetado y evidencias |
| Actualización y rollback v1.2.0 | [`docs/procedimientos-actualizacion-v1.2.0.md`](procedimientos-actualizacion-v1.2.0.md) | Backup v5/v6, migración V18/V19→V23 y rollback |
| Protocolo G2 interactivo | [`docs/protocolo-g2-interactivo-v1.2.0.md`](protocolo-g2-interactivo-v1.2.0.md) | Ensayo humano Java/C/C++ y verificación BKT/Elo/FSRS |
| Titularidad y autorización G1 | [`docs/titularidad-y-autorizacion-g1.md`](titularidad-y-autorizacion-g1.md) | Análisis `JudgeOwnership` y adenda G1 |
| Dossier 2.ª auditoría v1.2.0 | [`docs/dossier-auditoria-2-v1.2.0.md`](dossier-auditoria-2-v1.2.0.md) | Matriz de cierre P0–P3, pila PR `#156`–`#162`, evidencias y plataformas |
| Contraste Judge Bridge vs Sync v2.0 | [`docs/contraste-tecnico-juez-bridge-sync.md`](contraste-tecnico-juez-bridge-sync.md) | Contraste clean-room, matriz de compatibilidad y casos TDD S1–S10 |
| Motor de aprendizaje | [`docs/learning-engine.md`](learning-engine.md) | Diseño del motor de aprendizaje adaptativo |
| Flujo de contribución | [`docs/development-workflow.md`](development-workflow.md) | Ramas, PR, CI y desarrollo |
| Arquitectura Desktop autónoma | [`docs/arquitectura-desktop-autonoma.md`](arquitectura-desktop-autonoma.md) | Arquitectura AS-IS/TO-BE, dependencias, invariantes y rollback |
| ADR motor de escritorio | [`docs/adr-motor-escritorio.md`](adr-motor-escritorio.md) | Comparativa Tauri 2, Electron, WebViews nativos y Chromium `--app` |
| ADR Native Messaging | [`docs/adr-comunicacion-extension-native-messaging.md`](adr-comunicacion-extension-native-messaging.md) | Protocolo v1, tres capas de autorización y borrador §4 operador |
| Modelo de amenazas Desktop | [`docs/modelo-amenazas-desktop-autonoma.md`](modelo-amenazas-desktop-autonoma.md) | Análisis STRIDE sobre fronteras B1–B6 y riesgos residuales |
| Matriz de trazabilidad Desktop | [`docs/matriz-trazabilidad-desktop-autonoma.md`](matriz-trazabilidad-desktop-autonoma.md) | Trazabilidad por fases, pruebas, mutantes y estado |
| Rendimiento Desktop autónoma | [`docs/rendimiento-desktop-autonoma.md`](rendimiento-desktop-autonoma.md) | Comparativa AS-IS Brave vs Electron PoC vs Tauri 2 producción e IPC Native Messaging |
| Accesibilidad Desktop autónoma | [`docs/accesibilidad-desktop-autonoma.md`](accesibilidad-desktop-autonoma.md) | Evaluación WCAG 2.2 AA automatizada y estado pendiente de Orca manual |
| Matriz de compatibilidad Desktop | [`docs/matriz-compatibilidad-desktop.md`](matriz-compatibilidad-desktop.md) | Versiones verificadas SO × navegador y límites de certificación |
| Informe de pruebas y mutación Desktop | [`docs/informe-pruebas-mutacion-desktop.md`](informe-pruebas-mutacion-desktop.md) | Regresión integral, pruebas adversariales B1–B6 y matriz M1–M126 |
| Instalación de Algora Desktop | [`docs/instalacion-desktop.md`](instalacion-desktop.md) | `.deb`, `AppDir`, verificación `SHA256SUMS`, SBOM CycloneDX y límites Windows/macOS |
| Navegadores externos y extensión | [`docs/navegadores-y-extension.md`](navegadores-y-extension.md) | Privacidad, niveles de navegador, Native Messaging y los 12 estados |
| Actualización y rollback Desktop | [`docs/actualizacion-y-rollback-desktop.md`](actualizacion-y-rollback-desktop.md) | Backup cifrado, transición `--app` → Tauri 2 y rollback seguro |
| Riesgos residuales y hoja de ruta pública | [`docs/riesgos-residuales-y-hoja-ruta-publica.md`](riesgos-residuales-y-hoja-ruta-publica.md) | Riesgos abiertos (`R-DIST-01`–`08`) y plan hacia distribución pública |

## Calidad editorial

Español de España, tono académico natural, explicaciones detalladas, terminología consistente y sin relleno. Cada documento responde a qué se hace, cómo funciona y por qué se eligió.

Los diagramas se generan con Mermaid y las capturas con Playwright sobre datos sintéticos propios, en WebP, con texto alternativo.
