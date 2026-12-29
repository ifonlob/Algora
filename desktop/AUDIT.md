# Algora Desktop · continuidad y evaluación de #205

**29 de diciembre de 2026 · NO-GO estable.** Base remota verificada:
`b17869576cc244959106ff09bee41a7c1423ca59`. Worktree `Algora-desktop`,
rama `feat/algora-desktop`. Sin `AGENTS.md` versionado en la base. El alcance
del cambio es `desktop/`. La inspección inicial localizó la PR #204 y las
tareas #198, #199 y #200 en curso. Registrada la observación del 403 en
[#125](https://github.com/ifonlob/Algora/issues/125#issuecomment-8196427159).

## Evidencia reproducible

Comandos de reproducción y prerrequisitos en [README.md](README.md).
Anfitrión: Pop!_OS 26.04, COSMIC/Wayland, Docker Compose 2.40.3,
Java 21.0.13.1, OpenJDK 17.0.21.1 extraído en un directorio temporal,
PostgreSQL 17.12. La máquina no tenía OpenJDK 17 instalado globalmente.
No se instalaron paquetes del sistema, no se reinició la sesión personal
ni se utilizaron sus soluciones. Las pruebas Docker eliminan únicamente
el proyecto con secreto recién generado en su HOME temporal.

| Comprobación | Evidencia y límites |
|---|---|
| TDD | Primera ejecución de `test_desktop.py`: módulo ausente. Segunda: faltaba `latest`. Resultado posterior: 15 pruebas superadas. |
| Construcción local | `algora-1.2.0-desktop.205.tar.gz`, SHA-256 `8ce1c68b822f85de3bdf19a56bf7a195b75f6afca1fd0cf68873931b7f925393`. No es una release. |
| Instalación | Kit extraído fuera del checkout, alta y baja GTK, reinstalación, protección de entradas ajenas y `desktop-file-validate`. SVG original y ocho tamaños PNG. |
| Sesión | `smoke.py`: Chrome en modo aplicación con URL real, perfil temporal, exclusión mutua, API y los tres perfiles del runner. El test termina su propio navegador. |
| Wayland | `wayland.py` con Chrome, Brave y Chromium de Playwright 1260. `xdg_toplevel.set_app_id`: `chrome-127.0.0.1__-Algora`, `brave-127.0.0.1__-Algora`, `algora`. La prueba anterior con `about:blank` daba un falso positivo y se sustituyó por HTTP. |
| Restauración | `integration.py`: tarball oficial 1.1.1 validado con SHA-256 publicado, revisión MANUAL sintética, JSON y volcado, restauración y comparación de tablas, V19→V23, persistencia tras reiniciar servicios. |
| Interrupción | Excepción inducida antes de migrar: selector intacto. Se rechazó el retorno incompatible a V19. Se ejercitó una reversión V23 con copia de la base actual y el mismo paquete; falta otro binario V23 certificado. |
| Seguridad local | Ficha cargada por mismo origen; `same-site` devolvió 403 `solo_local`. La causa de la incidencia inicial a través del entorno de desarrollo sigue abierta. |
| Actualizador | Firma Ed25519 real con par efímero; CI, metadatos de release y descarga simulados. Fallos de firma, CI, digest, conectividad y apertura de puerto cubiertos. Sin publicación ni sustitución de claves. |
| Puente | 50 pruebas Node superadas. No se modificaron manifiestos, scripts de emparejamiento, permisos ni backend. Sin cuenta, envíos ni consultas WS. |
| Accesibilidad | Nueve botones GTK con etiqueta y foco comprobados en mantenimiento. Falta evaluación WCAG 2.2 AA completa, lector de pantalla y ampliación. |

Durante el primer ensayo prolongado se cambió la plantilla del acceso de
escritorio y el desinstalador se negó a retirarla. Se añadió inventario
de hashes propios y se repitió la prueba. El ensayo inicial de Brave
retenía una tubería de diagnóstico; ahora el test usa un archivo temporal.

Al probar una actualización antes de abrir por primera vez, el guardia de
operaciones pendientes abortó la actualización: el importador nativo había
iniciado `STARTER` automáticamente. Los ensayos iniciales heredaban ese valor
por defecto y hubo descargas de fichas públicas (el registro de 1.1.1 confirmó
22 fichas). Se fijó `RETOLAB_LOAD_SAMPLES=false`, como en `scripts/ci/upgrade.py`,
y se añadió la aserción de cero trabajos de importación. Se conserva el catálogo
incluido en el JAR y la importación explícita de la aplicación.

## Informe de revisión independiente

Dos pasadas de revisión estática por un segundo agente en modo lectura.
No ejecutó la batería ni certificó el candidato. Los resultados de ejecución
anteriores corresponden al agente implementador. Resumen de los dictámenes:

1. **Primera pasada.** Riesgos altos: Bash podía dejar hijos, se reutilizaban
   extracciones sin nueva validación y faltaba el procedimiento de firma.
   Riesgos medios: espera indefinida, gestión doble de Compose, acumulación de
   copias y promoción bloqueada de una candidata a su misma versión estable.
2. **Segunda pasada.** Confirmó la gestión directa de procesos, la separación
   de Compose, la comprobación de archivos y la promoción. Mantuvo el
   **NO-GO** por señales y esperas, recuperación de instalaciones dañadas,
   inicialización previa a Flyway, retención y acreditación externa pendiente.
3. **Cambios posteriores del implementador, sin tercera auditoría:** propagar
   la interrupción durante la búsqueda, drenar antes de solicitar el cierre
   del navegador, acotar la espera de los hijos propios, permitir registros y
   desinstalación con selector corrupto, comprobar la existencia de tablas
   antes de consultar trabajos. Se añadieron pruebas de interrupción,
   terminación resistente y desinstalación dañada.

### Riesgos y reanudación

- Si el estado crítico no se resuelve, la espera puede continuar tras el
  aviso. Tampoco se fuerza la salida de un navegador que aún no ha cerrado.
  Probar señales reales con operaciones en curso, pérdida de energía y
  reinicio del equipo en un anfitrión desechable. El bloqueo residual del
  perfil requiere revisión manual. No se garantiza recuperación automática
  tras SIGKILL.
- Una instalación dañada se bloquea por integridad. Se pueden abrir los
  registros y retirar el lanzador; reparar los binarios requiere intervención.
  No se purgan copias ni bases históricas o fallidas automáticamente.
- Falta comprobar anclaje persistente en el dock tras reiniciar y validar
  identidad y emparejamiento MV3 de extremo a extremo en el perfil definitivo
  bajo el protocolo autorizado. No reutilizar IDs o autorizaciones por inferencia.
- Esperar a #200 y a la certificación transversal. Volver a verificar
  `origin/develop`, integrar la base certificada únicamente en la rama
  Desktop, revisar contratos, resolver conflictos y repetir todas las pruebas.
  Acreditar dos entregas compatibles firmadas y la procedencia de la clave.
  No promover el borrador ni publicar hasta obtener el visto bueno.
