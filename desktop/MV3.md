# Juez en Desktop · validación sin conexión

**Decisión: D+ local.** No habilitar el puente, instalar extensiones en la UAT,
importar sesiones, vincular cuentas ni contactar con el juez. El plazo
experimental G1 documentado hasta `2027-03-27T23:00:00Z` no acredita por
sí solo esta instalación. La versión V23 de la base tampoco otorga permisos.

| Distribución | Perfil / origen | ZIP | Resultado |
|---|---|---|---|
| Desarrollo nativo | perfil propio, `127.0.0.1:8741` | `native` | incompatible con Desktop |
| Portátil | navegador del anfitrión, `127.0.0.1:18741` | `portable` | comparte puerto, no identidad |
| Desktop | directorio de datos privado `profile`, perfil `Algora`, `127.0.0.1:18741` | `portable` | coincide el origen; sin autorización y sin configuración del puente |
| UAT `.207` | `AlgoraUAT206`, `127.0.0.1:29641` | ninguno | extensiones desactivadas |

No ejecutar portátil y Desktop simultáneamente en 18741. No cambiar el
manifiesto para añadir otro puerto. Ambos ZIP usan `storage`, un solo permiso
de host HTTP de loopback y scripts aislados para el origen local (el nativo
también contempla el frontend de desarrollo en `127.0.0.1:5173`) y las páginas
HTTPS `send.php` y `submission.php`. No hay `key` fijada. Tratar un cambio de
ruta de carga, navegador, perfil, distribución o ID como una nueva revisión.

| Navegador nativo / perfil Algora | JAVA | C | CPP | ID esperado |
|---|---|---|---|---|
| Chrome | bloqueado | bloqueado | bloqueado | `chrome://extensions`, comprobar en ese perfil |
| Chromium | bloqueado | bloqueado | bloqueado | `chrome://extensions`, comprobar en ese perfil |
| Brave | bloqueado | bloqueado | bloqueado | `brave://extensions`, comprobar en ese perfil |

`scripts/g2.py` valida subconjuntos de navegadores e idiomas. No demuestra qué
perfil o binario hizo la petición. El ID `[a-p]{32}` forma parte de la lista
permitida del backend; por sí solo tampoco prueba la titularidad. Antes de
cambiar una celda exigir procedencia autenticada, plazo vigente, titular,
distribución privada, hash del ZIP, navegador y versión, perfil, ID observado,
puerto, idioma y capacidades expresamente cubiertos. Si hay dudas, mantener
el bloqueo. `public_distribution` está excluido de G1.

| Capacidad | Condición adicional | Hoy |
|---|---|---|
| G2-A | `form_autofill`, `passive_submission_id`, `local_private_storage`, `direct_ce_only` | `assist=false` |
| G2-A+ | anterior y `passive_submission_verdict` | `verdictObserve=false` |
| G2-A++ | anterior y ambos `user_initiated_auto_submit`, `background_submission_tab` | `autoSubmit=false`, `backgroundTab=false` |
| G2-B y comprobantes | fuera del alcance | `lookup=false`, `receipt=false` |

Ensayo offline: `node --test extension/tests/*.test.mjs` y validación de los
dos ZIP en `release.yml`. En la base sintética, `migration.py` envía un ID
ficticio **solo al backend local desactivado** y exige `403 puente_desactivado`,
sin reto ni sesión. No es una prueba de vinculación positiva.

Solo después de autorización específica y de revisar el soporte del lanzador:
comprobar la instancia local y la lista de ID, iniciar en Ajustes del origen
18741, cotejar el ID del mismo perfil, pasar el código de un uso (90 s) al
popup, confirmar ambos estados, desvincular y comprobar invalidación. No
registrar código, token ni cookies. Vincular no concede permiso de envío.
Véase [guía del puente](../docs/guia-extension-juez-bridge.md).
