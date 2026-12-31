# Algora Desktop · expediente de aceptación y lanzamiento

## Candidato integrado · PR #206

Base `f1c29293c70c4981aec8c21bf8d0e1c92b9e5393` (RES-01 a RES-06,
[CI 7/7](https://github.com/ifonlob/Algora/actions/runs/52725881477)) integrada
en `50c18a2`. El commit `2f07699` de [#215](https://github.com/ifonlob/Algora/pull/215)
se incorporó en `6acb87d` sin fusionar ninguna PR desde Desktop. La versión
de ensayo `1.2.0` no implica reserva ni publicación. El acta con el SHA
completo, ID del ZIP, hashes y resultados se adjunta a
[#205](https://github.com/ifonlob/Algora/issues/205) y
[#206](https://github.com/ifonlob/Algora/pull/206) para mantener intactos
el commit y los bytes evaluados. Una reconstrucción tras la fusión requiere
su propia aceptación y auditoría.

### Decisiones separadas del titular

Cada paso exige una autorización explícita nueva. Parar ante discrepancias.

1. Acordar custodios y generar la raíz oficial fuera de línea según el
   procedimiento de firma. Conservar la privada y su respaldo cifrado fuera
   de Git, CI, chats y expedientes públicos.
2. Autorizar el registro de la huella pública corroborada por dos medios.
   El `trust pin` de cada instalación espera el digest certificado.
3. Aprobar la fusión de #206 tras revisar el estado de #215 y la CI.
4. Aprobar referencia y tag protegido. Contrastar el árbol integrado, CI
   de push, KVM, corpus congelado manual en el mismo SHA, segunda máquina
   y aceptación de los archivos del ZIP del tag. Archivar el original.
5. Aprobar por separado la firma del manifiesto del acta GO y la publicación.
   Verificar de nuevo las descargas, firma y procedencia desde un cliente limpio.
6. Aprobar instalación estable en perfil nuevo sin tocar instalaciones previas.
7. Autorizar lectura del origen y copia cifrada verificable; confirmar el
   destino y realizar un ensayo de restauración independiente.
8. Autorizar migración de la copia sin escrituras en el origen.
9. Autorizar verificación y, después de reconciliar el inventario completo,
   conmutación al destino. No habilitar el puente ni migrar autorizaciones.
10. Ante fallo, pedir aprobación para volver al entorno anterior tras preservar
    los cambios posteriores. No borrar instalaciones, volúmenes ni copias.

## Continuidad de #205 · 30 de diciembre de 2026

**NO-GO estable.** La UAT `.207` sigue separada. No actualizar su lanzador,
perfil ni volumen. Los números `1.2.0` de los ensayos manuales son entradas
del workflow sin publicación, tag ni aprobación de versión.

| Prueba | Evidencia y límite |
|---|---|
| Portátil `0833335` | [KVM congelado](https://github.com/ifonlob/Algora/actions/runs/52719821403): éxito, reinicio, V18/V19, recuperación y corpus `18228474393` (juez local 64/64, refactorización 78/78). |
| Desktop `ce5b5ef` | [Primer arranque](https://github.com/ifonlob/Algora/actions/runs/52720493688): faltaba `docker-cli` en Debian 13. El invitado portátil sí pasó. |
| Desktop `78c6f6b` | [VM limpia y segunda máquina](https://github.com/ifonlob/Algora/actions/runs/52721673254): éxito. Núcleo `becf30015ef0af3a6a775dc44da9c8fc06e3ec489d5ee5f5ae7b4c495b17c47d`, kit de `.207`. Chromium/Xvfb y GTK; sin validación visual COSMIC. |
| Desktop `07b3879` | [Distribución manual](https://github.com/ifonlob/Algora/actions/runs/52722826644): ZIP `18229098579`, SHA-256 `760598886dd185247ea0ac17ebacf0ea6fea695d8e5737e16067828903ad8fc6`. Dos máquinas coinciden: núcleo `d3036806fb2bbf60004dceb32d2248d67e24a742942a8ed7eb751fd53dbc0f32`, kit `b010cfeae635f09d5a8eeafe06b54f23d641dd23699f4d1e9b316d30e688fd0a`. Ensayo inicial con firma de laboratorio, respuesta truncada y revocación correctos. |
| Identidad entre entornos | Para `ce5b5ef`, núcleo local `37c2bdbaa78daa22b932644496cda8be8e13c82a9405e6eaaddae5bd377be6c3`, Actions `153f3eb84b6b519038af58129612d5949a7a68e0a7ec297b260d9ff9b3237900`. No sustituir el ZIP de Actions por una recompilación local. |
| Actualizador y migración | 13 rechazos de laboratorio. Prueba `.208` → núcleo de CI `ce5b5ef` → `.208`, escritura posterior, tres borradores, preferencias, sesiones, BKT, Elo y FSRS. Fallos de espacio y permisos inyectados. Se conservan bases de preparación para inspección; prever espacio adicional por reintento. |
| Juez | [Matriz MV3](MV3.md), sin emparejamiento, permisos nuevos ni envío. |

Para repetir con el checkout revisado del mismo SHA: `python3 desktop/rehearse.py
ORIGINAL.zip RUN SHA_COMPLETO VERSION`. Comprueba ZIP y archivos contra la API
real de Actions. Simula el tag y la publicación dentro de un HOME temporal;
la firma efímera se desecha. La VM prueba el arranque con un selector de
laboratorio. Ninguno de estos ensayos autoriza una raíz oficial.

Histórico previo a la integración: RES-01/02 en `96f8579` (#210) y RES-03/04/05 en `a19c684` (#212) no se
solapan con las rutas Desktop; `git merge-tree` sobre `07b3879` y `a19c684`
sin conflictos. RES-06 (#213) afecta a diálogos de práctica. Tras recibir
el SHA certificado: revisar diff, repetir controles, incluir teclado/foco
y cancelación de restauración y plantilla, reconstruir y aceptar ambos
archivos exactos. Reabrir auditoría con la base y binarios definitivos.
Mantener bloqueados firma oficial, fusión, publicación, sustitución de la
instalación anterior, migración personal y juez hasta sus aprobaciones.

## Identidad de la entrega de ensayo

Fuente congelada: `a2f157ea895c70b941760a0828013c82794bdc2d`. La combinación
de prueba es el kit del [run 52613223676](https://github.com/ifonlob/Algora/actions/runs/52613223676)
y un núcleo de laboratorio construido dos veces desde esa fuente. El árbol
Git `f02cff687cb4bce8bb2b97af52fd483297ac769d` coincide con el merge de prueba
`c7f5ae7b80e12555fdfcd64393544b9764b24a44` de Actions.

| Objeto | SHA-256 |
|---|---|
| ZIP de Actions 18183738144 | `eb9b6c830788a9f5339b0f69571fbcb9aaf7aa633cc3e16ae12ece29dfe9594c` |
| `desktop-kit.tgz` | `f5f87aaa6e97d095025bb33a95d66f50c3f02f32f6bdee8d355efb56bc72d823` |
| `algora-1.2.0-desktop.207.tar.gz` | `388e5cb2a13680766260426694cad18ce187cb278890bfd1941302426fc655bb` |
| `algora-0.0.0-ci.150.tar.gz` | `7e10384d4058c777291e1c8f021284f723a55bf75db34c333d772dcc516ba33e` |

El núcleo `0.0.0-ci.150` del workflow no cumple el formato de instalación local
`-desktop.N`. La comparación de archivos con `.207` dio tres diferencias:
CHANGELOG, SHA256SUMS y el contenedor JAR. Las 539 entradas descomprimidas del
JAR coinciden; frontend, runner y Compose coinciden byte a byte. Los dos
tarballs `.207` locales son idénticos. El lanzador instalado, activate.py,
plantilla e iconos coinciden con el kit. El adaptador externo `uat.py` conserva
el perfil, puertos y menú restringido, sin extensión ni canal automático.
Estos datos no acreditan identidad binaria con una futura versión estable.
Una nueva compilación, nuevo tag o cambio de adaptador exige revalidación.

`acceptance_upgrade.py ZIP TAR_207` fue una operación de una sola vez sobre
la instalación sintética autorizada `.206`. Rechaza una segunda aplicación.
Se mantuvieron el selector anterior y el lanzador en `pre-207`, la base
original, el perfil y las copias JSON/PG. Se compararon las tablas originales
con las restauradas. No usar `uat.py setup` de `.206` para actualizar `.207`.
Para retirar accesos usar `uat.py retire` según [UAT.md](UAT.md).

Si se interrumpe el registro, cerrar UAT y confirmar que no quedan
`services.json`, `database.json` ni `SingletonLock`. Nunca borrarlos a mano.
El directorio privado `~/.local/share/algora-uat-206/recovery-207` conserva
el kit aislado del ZIP original, el tarball local y los scripts. Desde el
checkout revisado, con el selector confirmado intacto:

```bash
r="$HOME/.local/share/algora-uat-206/recovery-207"
python3 -B desktop/acceptance_upgrade.py --recover "$r/kit-only.zip" \
  "$r/algora-1.2.0-desktop.207.tar.gz"
```

La recuperación reconstruye el registro y la réplica según el selector
confirmado, sin regresar automáticamente a la base previa. Se probó la ausencia
simultánea de réplica, lanzador, JAR y accesos en un HOME temporal. Ante pérdida
del selector o secreto detenerse y recuperar la copia privada correspondiente:
`pre-207` contiene la selección anterior, no el trabajo posterior.
Si aún está seleccionada `.206` y `pre-207` existe, no se reanuda la
transición automáticamente. Conservar ese respaldo y revisar manualmente el
origen antes de repetir. La reparación del núcleo `.206` requiere su tarball.

La segunda lectura independiente avaló UAT sintética tras revisar recuperación,
verificación del kit, progreso posterior al cambio y control de captura IPv6.
Dictamen estable negativo. La comprobación previa a la extracción exige ahora
commit, run, hash de informe y hash de artefacto. El actualizador del kit
congelado comprueba firma, hashes de assets y run, pero no exige por sí mismo
el hash del ZIP de CI. Mantener el canal automático desactivado durante la UAT.

## Matriz UAT consolidada

| Nº | Alcance | Resultado y evidencia |
|---|---|---|
| 1–3 | Nombre, icono, gestor, un clic | Aceptados en `.206`; reapertura fluida confirmada en `.207`. |
| 4–5 | Favorito y agrupación | Un icono, una ventana y reapertura desde el favorito confirmados en `.207`. |
| 6 | Cierre de sesión completo | Ver última constancia en #205. El reinicio de un panel anidado por sí solo no basta. |
| 7–8 | Servicios | Cierre limpio observado en `.206`, reapertura y tres perfiles en `.207`. Tras el corpus de depuración no quedaban unidades de trabajos del puerto 29642. |
| 9–11 | Fichas, ejecución y persistencia | 595 y ejecución C de 116 confirmadas en `.206`, borrador 116 conservado en `.207`. |
| 12 | Editor y depurador | 43 consultas reales (Java 18, C 9, C++ 16). GDB Ubuntu 17.1 con Python y JDI: `eval_debug.py --port 29641`, 22/22 (C 7, C++ 7, Java 8). El usuario confirmó en C++ pausa, pila `doble/main`, n=4, paso, r=8 y salida 8. |
| 13–14 | Mantenimiento y accesibilidad | Teclado, estado y F6; usuario confirmó lectura clara de acción y resultado con Orca en COSMIC. Alcance limitado a ese recorrido; véase [WCAG.md](WCAG.md). |

Casos del corpus: `sum` comprueba condición, variables y avance; `stack` y
`factorial`, recursión y pila; `pointer` y `vector`, inspección; `matrix` y
`call`, registros Java; `spin` y `flood`, terminación. Usar solo la API de
la UAT activa cuando el usuario no esté depurando. No lanzar pruebas en el
origen personal.

CI de partida: 13 éxitos y un trabajo omitido. `release.yml:vm` exige
`workflow_dispatch`; la PR no ejecuta el invitado KVM. Reservar un despacho
manual de la referencia aprobada con `frozen=true` antes de publicación.
No usar `CI Gate` como sustituto del ensayo de instalación en VM. La
protección de `develop` exige `CI Gate`; el workflow del tag exige además los
tests Desktop, comparación del kit, comprobaciones del paquete y rollback.

## Red y MV3

`python3 desktop/ipv6_probe.py` crea un espacio de red sin salida, una pareja
veth y una ruta IPv6 hacia el extremo aislado. Un datagrama de control a un
prefijo de documentación verifica la captura. Chrome con perfil temporal,
sandbox activo y página de prueba local, sin Algora, obtuvo tres `connect`
UDP correctos a `[2001:4860:4860::8888]:443`. Cero paquetes capturados con
ese destino. Solo aparecieron grupos multicast locales de IPv6. Concuerda
con `StartIPv6ReachabilityCheck` de Chromium y con el fallo `ENETUNREACH`
anterior. En la repetición final se registraron 13 paquetes incluido el control,
cero descartes. El ensayo acredita selección de ruta sin envío en ese escenario;
no representa Internet abierta ni toda la actividad del equipo.

El [contrato G1](../docs/titularidad-y-autorizacion-g1.md) documenta un
piloto con vencimiento 2027-03-27T23:00:00Z. La vigencia temporal sola no
demuestra aplicabilidad al nuevo perfil. El ZIP portátil declara `storage`
y `http://127.0.0.1:18741/*`; el nativo, puerto 8741. Ninguno autoriza
29641. Los ZIP no fijan `key`; falta acreditar el ID del navegador y ruta
definitivos. La UAT excluye extensiones y el lanzador no propaga credenciales
ni flags del puente. `lookup`, `receipt`, `assist`, `verdictObserve`,
`autoSubmit` y `backgroundTab` se observaron en falso.

Para un piloto futuro exigir, por separado:

1. Cotejar original verificable del operador, distribución, perfil, caducidad,
   límites, revocación y alcance mínimo. Si hay ambigüedad, pedir autorización
   escrita nueva. Conservar evidencia privada fuera de Git.
2. Solo con aprobación específica, instalar la extensión portátil verificada
   en la ruta y navegador definitivos. Contrastar ID `[a-p]{32}`, origen
   exacto y puerto 18741. No ampliar permisos para UAT ni importar sesiones.
3. Revisar la configuración explícita del lanzador y la lista autorizada
   antes de habilitar asistencia. Ensayar con juez simulado la negativa a ID,
   puerto, origen y generación ajenos, expiración y revocación. Exigir
   `lookup=false`, `receipt=false` y G2-B apagada en cada paso.
4. Solo entonces emparejar mediante código nuevo con intervención humana,
   comprobar la identidad de ambos extremos y revocar al finalizar el piloto.
   No se autoriza ningún envío real por el mero emparejamiento.

## Procedimiento de firma, instalación y recuperación

**Bloqueado hasta autorización expresa.** Distinguir aprobación de creación
de clave, uso de clave y publicación. Registrar custodios, versión, commit
y alcance de cada decisión. No generar la raíz dentro de Actions.

1. Tras aprobación de creación, usar dispositivo Ed25519 con PIN y presencia
   física en estación desconectada. Si se autoriza custodia por fichero, en
   volumen privado cifrado fuera del checkout, sin trazas de shell ni
   redirecciones de secretos, `umask 077` y `openssl genpkey -algorithm
   ED25519 -aes-256-cbc -out release.key` con frase solicitada por terminal.
   Exportar solo `openssl pkey -in release.key -pubout -out release.pub`.
   Obtener huella con `openssl pkey -pubin -in release.pub -outform DER |
   openssl dgst -sha256`. Guardar respaldo cifrado bajo control separado,
   probar recuperación sin publicar y registrar solo huella y fecha.
2. Comprobar la huella pública por dos canales independientes, por ejemplo
   entrega presencial y registro de confianza ya autenticado. Cada cliente
   fija la clave propia en configuración 0700, fichero 0600. Rechazar una
   clave recibida solo en el mismo medio que el software.
3. Con la referencia aprobada, comprobar árbol limpio, CI del SHA, VM y
   corpus, informe firmado por responsables, versión y tag protegido. Para el
   tag autorizado exigir `release.yml` por push satisfactorio. Obtener el
   ZIP original sin recomprimir del run antes de caducar y conservarlo fuera
   de Git. Repetir compilaciones con las mismas versiones y comparar SHA-256.
   Enviar a aceptación exactamente esos archivos antes de hacerlos públicos;
   cualquier cambio reabre el control de identidad.
4. Preparar `desktop.json` según [README.md](README.md) con `--ci-zip` y el
   informe final. Cotejar versión, repositorio, SHA del tag, run, protocolo,
   plataforma, hashes del ZIP, núcleo, kit e informe. Solo tras aprobación de
   uso firmar los bytes exactos sin reformatear. Para clave en fichero:
   `openssl pkeyutl -sign -rawin -inkey release.key -in desktop.json -out desktop.sig`
   en la estación aislada. Transportar hacia fuera únicamente la firma y
   material público revisado. Prohibido incluir la clave privada en copias
   de la aplicación, registros, argumentos de contraseñas o artefactos.
5. Antes de extraer, ejecutar desde una copia independiente revisada
   `python3 -I desktop/verify_kit.py DIRECTORIO CLAVE_PUBLICA VERSION HUELLA`.
   Con aprobación de publicación, adjuntar núcleo, `desktop-kit.tgz`,
   `desktop.json` y `desktop.sig`, contrastar los hashes publicados y repetir
   verificación desde un cliente limpio. Extraer
   el kit en directorio privado, fijar la raíz, versión y digest con
   `trust pin` según [README.md](README.md) y ejecutar
   `algora-desktop/install`. Comprobar servicios, editor y selector antes
   de importar datos. Activar actualización automática solo por elección.
6. La actualización comprueba firma y CI, restaura en otra base, compara
   tablas y conmuta el selector. El rollback explícito requiere esquema
   compatible, conserva el máximo de versión y pausa actualizaciones. Si el
   esquema difiere, restaurar la copia con su versión en un destino separado
   y reconciliar cambios posteriores antes de volver. No forzar downgrade.
7. Rotación programada: verificar nueva huella por los canales iniciales,
   detener actualizaciones y ejecutar `trust rotate` en cada
   perfil después de probar la transición. Mantener inventario de clientes.
   No hay revocación remota automática. Ante sospecha de compromiso bloquear
   publicaciones y actualizaciones, ejecutar `trust revoke`, avisar por canal
   independiente y considerar sospechoso todo artefacto desde la última
   custodia verificada. Reinstalar desde fuente limpia y auditar copias.
   Nunca confiar solo en una transición firmada por la clave comprometida.
   Ante pérdida sin compromiso, recuperar bajo doble control y contrastar la
   huella; si no es posible, repetir establecimiento de confianza con raíz nueva.

## Plan de migración · ejecutar solo tras autorización independiente

**Ensayo ya ejecutado con datos generados:** desde la raíz, en Linux con
Docker, JDK 17 y bus de usuario, usando exclusivamente los tarballs indicados:

```bash
python3 desktop/migration.py "$TAR_206" "$JDK17" "$TAR_207"
python3 desktop/integration.py "$TAR_207" "$TAR_1_1_1" "$JDK17"
python3 desktop/signed.py "$TAR_207" "$TAR_1_2_1_LAB" "$JDK17"
```

El primero crea su propio proyecto y verifica G1 negativa (403), ejecución
local, borradores de tres lenguajes, revisiones, sesiones, preferencias,
JSON y modelos BKT, Elo y FSRS tras restaurar `.206 → .207 → .206`.
Incluye una revisión nueva escrita en `.207` antes de volver. El segundo
comprueba V19→V23, SIGKILL tras Flyway, persistencia, rechazo de downgrade
y reinstalación. El tercero verifica trece rechazos, firma efímera, simulación
de GitHub, actualización y rollback con pausa automática. Los tres eliminan
solo sus proyectos de ensayo. No reciben un volumen personal.

**Tras aprobación**, ejecutar con el propietario presente. El inventario real
aún no se ha consultado. El procedimiento siguiente presupone PostgreSQL
compatible; ante origen desconocido o divergencias, detenerse sin reconectar
la aplicación a otra base.

1. Identificar con el titular versión del origen, esquema Flyway, generación,
   rol, puerto y volumen, herramientas, preferencias de navegador e historial
   de copias. Elegir destino diario nuevo, separado de UAT. Inventariar el
   número de borradores por idioma, revisiones, sesiones activas y cerradas,
   ejecuciones y casos, resultados, observaciones y decisiones. Exportar
   desde la aplicación el JSON, los modelos y las preferencias permitidas.
   Bloquear nuevas escrituras, cerrar la aplicación y confirmar que no hay
   trabajos activos. Conservar el PostgreSQL de origen disponible solo para
   lectura. Usar servicios libpq locales revisados y distintos para origen,
   administración de destino y destino vacío, credenciales privadas fuera
   de la consola. No usar credenciales en las URL.
2. Definir `COPIA` en volumen cifrado privado nuevo, copiar ahí `workspace.json`
   y configuración saneada y revisar permisos. Confirmar con el titular los
   valores de los servicios antes de ejecutar cada bloque:

```bash
set -euo pipefail
umask 077
cd "$COPIA"
test -s workspace.json
test ! -e origen.dump
PGSERVICE=algora_origen pg_dump -Fc --no-owner --no-acl -f origen.dump
pg_restore --list origen.dump > inventario.txt
sha256sum origen.dump workspace.json inventario.txt > SHA256SUMS
sha256sum --strict -c SHA256SUMS
```

3. Duplicar el conjunto cifrado en otro soporte, comprobar su integridad,
   archivar el digest por canal independiente y preservar copias históricas.
   Revisar contenido del volcado y titularidad antes de restaurar: no
   trasladar tokens, perfiles, secretos ni autorizaciones. Si existen
   `judge_profile`, `judge_link` o `judge_intent` con registros identificables,
   detenerse para acordar saneamiento y reconciliación. No descartar evidencia
   de progreso sin aprobación. No ejecutar SQL de procedencia incierta.
4. Crear en el proyecto diario **otra base vacía** `stage_` con 16 dígitos
   hexadecimales aleatorios bajo el rol de la aplicación. Confirmar que
   `algora_destino_vacio` apunta exclusivamente ahí. Con el servidor de
   aplicación detenido:

```bash
sha256sum --strict -c SHA256SUMS
db=$(PGSERVICE=algora_destino_vacio psql -XAt -v ON_ERROR_STOP=1 -c 'select current_database()')
[[ "$db" =~ ^stage_[a-f0-9]{16}$ ]]
test "$(PGSERVICE=algora_destino_vacio psql -XAt -v ON_ERROR_STOP=1 \
  -c "select count(*) from pg_tables where schemaname='public'")" = 0
pg_restore --no-owner --no-acl --single-transaction --exit-on-error \
  -d 'service=algora_destino_vacio' origen.dump
```

5. Antes de ejecutar la aplicación comparar todas las tablas públicas entre
   origen y copia por contenido y recuento, con la consulta de `Installer.contents`
   en `scripts/portable/activate.py`. Validar también secuencias e identidad.
   Solo en la copia, iniciar el núcleo con destino explícito y puente desactivado,
   aplicar Flyway y cotejar la generación y versión. Comparar ambos JSON por
   filas normalizadas y ajustes (`scripts/ci/upgrade.py:compare` para versiones
   iguales). Conciliar borradores, soluciones e historial, sesiones, casos,
   progreso y preferencias, BKT, Elo y FSRS para **todos** los ejercicios.
   Excluir solo `computedAt`; documentar cualquier cambio deliberado de
   formato o modelo. El ensayo de FSRS sintético usa exclusivamente la ficha 116.
6. Probar apertura, lectura, ejecución y reapertura sobre la copia. Conformidad
   humana y backup del destino antes de conmutar. Con todos los servicios
   detenidos, utilizar el bloqueo y `Desktop.commit_release` del destino
   con el selector validado y la base de preparación comprobada. No sustituir
   `installation` ni editar manualmente el JSON. Volver a verificar los modelos.
7. Si algo falla, detener el destino, exportar por separado posibles cambios
   nuevos y reabrir el origen intacto. Si hay escrituras en ambos lados,
   conciliar por identificador y generación en otra copia. No mezclar volcados
   ni eliminar ninguno de los dos volúmenes sin autorización.
