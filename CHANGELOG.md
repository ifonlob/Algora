# Registro de cambios

Formato basado en [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/)
y [Versionado Semántico](https://semver.org/lang/es/). Las versiones internas
de políticas del recomendador, algoritmos de aprendizaje y esquemas de datos
siguen su propia numeración y no coinciden con la versión del producto.

## [1.1.1] - 2026-12-23

- Los reintentos simultáneos de una declaración oficial ya no duplican el
  cierre. V19 conserva la huella de las operaciones nuevas, incluso en copias.
  Los binarios anteriores la pierden al reexportar: conserva la copia original.
  Consulta [actualización y retorno](docs/distribucion.md).
- Un AC declarado durante una pausa no cierra la sesión al reanudarla.
- La API limita los orígenes locales a los puertos configurados. Restaurar o
  borrar el cuaderno invalida el proveedor temporal del tutor y mantiene la
  configuración fija del servidor.
- El instalador portable migra una copia verificada de la base y, si falla la
  activación, recupera conjuntamente el binario y la base anteriores; nunca
  arranca la versión anterior sobre un esquema nuevo.
- Se mantienen Ubuntu 24.04 LTS x86-64 con KVM y Ubuntu 25.10 x86-64 nativo.

## [1.1.0] - 2026-12-22

- Editor Java, C y C++: autocompletado, Signature Help, Hover, diagnósticos,
  Quick Fixes, navegación, renombrado con vista previa, restricciones del juez
  y depurador con JDI y GDB. Incluye navegación por teclado y anuncios accesibles.
- Cola por pestaña, cancelación de solicitudes obsoletas, análisis aislado
  y comprobación de perfiles antes de ofrecer ejecución.
- Ubuntu x86-64: ZIP para 24.04 LTS con KVM y Debian 13 en Lima, y tarball
  nativo para 25.10. Consulta los requisitos en `docs/distribucion.md`.
- Confirmar un AC vinculado cierra la sesión y registra una sola observación
  de aprendizaje cuando corresponde, incluso al repetir la petición.
- Migración desde 1.0.0 comprobada con datos sintéticos, sin cambios de esquema.
  Las credenciales y los ajustes externos se configuran aparte.

## [1.0.0] - 2026-12-16

Primera versión estable de Algora: cuaderno personal de práctica para
problemas de ¡Acepta el reto! en Java, C y C++, con ejecución aislada local,
sesiones suspendibles, borradores por reto y lenguaje, tutor opcional y
seguimiento del aprendizaje basado en evidencias.

### Funcionalidades

- Catálogo de problemas con importación y muestras públicas de Acepta el
  Reto; editor CodeMirror 6 con plantillas por lenguaje.
- Ejecución aislada con Bubblewrap y cgroups v2 (Java 7 real o un perfil aproximado con
  `--release 7`, GCC C17, G++ C++11), con límites de tiempo, memoria y salida.
- Sesiones de práctica y repaso: una sola activa, suspensión y reanudación
  desde Inicio, Plan, Progreso y Catálogo conservando borrador y contexto;
  el cambio de reto es atómico (si la apertura falla, la sesión anterior no
  se pierde).
- Resultados locales con comparación exacta de salida, declaración manual
  del veredicto oficial (AC) vinculada a la revisión exacta, e historial.
- Seguimiento determinista en ventanas de 60/30 días: observaciones
  recurrentes, niveles por habilidad y repasos FSRS en sombra.
- Recomendador híbrido `hibrido-v2` por defecto (BKT + Elo + urgencia de
  repaso + grafo de prerrequisitos), con motor convencional como referencia
  y fallback visibles; comparativa experimental y evaluación temporal en
  sombra. R-607 (eficacia pedagógica del recomendador) sigue pendiente de
  validación empírica: las estimaciones son hipótesis sin calibrar.
- Copias privadas del cuaderno con restauración validada y lectura de formatos anteriores.
- Tutor IA opcional con consentimiento por consulta; la práctica, el
  guardado y la ejecución funcionan sin proveedor de IA.

### Correcciones incluidas en 1.0.0

- Cambio entre recomendaciones de una misma comparativa sin bloqueos 409:
  nueva identidad de decisión tras elegir y cambio de sesión transaccional.
- Las pausas se descuentan al deduplicar evidencias (BKT, Elo, grafo y
  evaluación temporal), para que un repaso dentro de una pausa no oculte
  una práctica independiente.
- Las observaciones recurrentes ya no desaparecen tras 400 ejecuciones.

### Limitaciones conocidas

- Superar las muestras locales no equivale a la aceptación del juez oficial;
  el AC se registra manualmente.
- Sin JDK 7 real, el perfil Java usa `--release 7` sobre JVM moderna: el
  bytecode es de nivel 7, pero el compilador y la JVM difieren del juez.
- El juez publica plataforma de 32 bits; las mediciones locales (x86-64) no
  son las suyas.
- Las estimaciones BKT/Elo/FSRS/híbrido son experimentales y no están
  calibradas empíricamente (R-607).
- Alcance exclusivamente local, privado y monousuario (loopback).
- El código propio se publica bajo licencia MIT (`LICENSE`); véase
  `docs/THIRD-PARTY-NOTICES.md` para los componentes de terceros y contenidos
  del catálogo.

### Requisitos

- Linux x86-64, JDK 21+ para el servidor, Python 3.10+, Docker con Compose
  (PostgreSQL 17), Bubblewrap y cgroups v2 para ejecutar soluciones.
- El paquete compilado no requiere Node ni Maven para arrancar; el desarrollo
  desde fuentes usa además Node 22.12+/24+.

### Instalación

Véase la [guía de distribución](docs/distribucion.md). Antes de actualizar,
exporta la copia privada del cuaderno desde Ajustes y guárdala fuera del paquete.
