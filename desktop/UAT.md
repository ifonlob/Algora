# Aceptación de Algora Desktop · #205 / #206

Sesión COSMIC/Wayland, 29-12-2026. Inicio `84de2b1` (8/8 checks).
La autorización cubre una instalación sintética aislada; se conserva el origen.
La ventana de prueba usa el núcleo `1.2.0-desktop.206` con el digest fijado en
`uat.py`. El adaptador de prueba usa JDK 17 y clangd 20.1.8 privados, Chrome
sin extensiones, puertos 29641/29642/59641 y proyecto Compose propio. Comparte
el bus y systemd de usuario; el runner separa trabajos y bloqueos por puerto.
El menú UAT limita operaciones a estado, copias, reparación y registros.
La instalación de prueba no recibe las actualizaciones del repositorio.

| Prueba | Evidencia | Resultado |
|---|---|---|
| 1–3. Aplicaciones, nombre, icono, clic | Confirmación del usuario en la sesión real | Aceptado |
| 4–5. Favorito e identidad | Agrupación y reapertura confirmadas; `chrome-127.0.0.1__-AlgoraUAT206` observado con Wayland Debug en perfil temporal | Aceptado |
| 6. Nueva sesión | Cerrar UAT, guardar el trabajo y volver a entrar cuando el titular lo decida. Verificar favorito, un solo icono y borrador 116 | Pendiente |
| 7–8. Servicios | API y tres perfiles; al salir, tres puertos libres, PostgreSQL `Exited (0)`, sin unidades de prueba ni trabajos del runner activos | Correcto en el ciclo observado |
| 9. Ficha | Usuario confirmó 595 | Aceptado |
| 10. Ejecución | Caso personal sintético de 116 en C con salida `MATCH` en base desechable | Parcial: falta resolución completa desde la interfaz |
| 11. Persistencia | Usuario confirmó borrador tras reabrir; comparación de restauración sintética | Aceptado para el ensayo |
| 12. Editor y depuración | `verify_editor.py --port 29641`: 18 Java, 9 C, 16 C++; caso Java de `eval_debug.py` con parada en línea 5 y fin | Parcial: sin `/usr/bin/gdb` para C/C++ |
| 13–14. Teclado, Orca y mantenimiento | Usuario confirmó teclado y mantenimiento. Orca en Xvfb documentado en WCAG.md | Pendiente voz en sesión real |

## Retirada y recuperación

1. Cerrar solo la práctica UAT. Ejecutar `python3 -I ~/.local/share/algora-uat-206/uat.py inspect`.
   Si hay un cierre pendiente, reabrir y esperar; no forzar procesos. Para una
   copia, usar **Mantenimiento de Algora UAT → Crear copias de seguridad**.
2. Desanclar el favorito UAT desde COSMIC. Con la práctica cerrada,
   `python3 -I ~/.local/share/algora-uat-206/uat.py retire` retira ambos accesos
   si coinciden. Conserva el directorio, el contenedor detenido y el volumen.
   No usar `docker prune`. La purga de recursos requiere confirmación separada.
3. Para recuperar accesos con las dependencias intactas ejecutar desde el
   checkout revisado `python3 -I desktop/uat.py setup RUTA_AL_TARBALL_UAT`.
   Conservar `~/.local/share/algora-uat-206/config/algora-desktop` privado:
   identifica el proyecto original. No copiarlo a la futura instalación diaria.

## Red y autorización

El [gestor de resolución de Chromium](https://chromium.googlesource.com/chromium/src/+/main/net/dns/host_resolver_manager.cc)
usa `kIPv6ProbeAddress` en `StartIPv6ReachabilityCheck`. En Chrome aislado
sin Algora también se reprodujo el sondeo. En `smoke.py` con `strace -f -qq
-s 0 -e trace=socket,connect,sendto,sendmsg,sendmmsg`, los tres intentos a
`[2001:4860:4860::8888]:443` fueron `SOCK_DGRAM`, `ENETUNREACH`. Un `connect`
UDP selecciona ruta y destino; por sí solo no envía una consulta DNS.
Sin otros destinos IP externos observados. No cubre el daemon Docker,
procesos independientes de systemd, tráfico futuro o un anfitrión con IPv6
operativo. La restricción de nombres no garantiza aislamiento de red.

La API UAT comunicó `lookup=false`, `receipt=false`, `assist=false`,
`autoSubmit=false`, `backgroundTab=false` y `verdictObserve=false`.
En base desechable, petición local de emparejamiento con ID ficticio:
403 `puente_desactivado`, sin reto ni sesión. 51 pruebas MV3. Sin permisos
nuevos ni envíos. No se ensayó un emparejamiento positivo con el juez.

## Migración personal propuesta · bloqueada hasta aprobación

1. Inventariar versiones, esquema, idiomas, extensiones y rutas con el titular.
   Detener escrituras y terminar trabajos. Identificar las preferencias de la
   web y de la máquina que estén fuera de PostgreSQL. No copiar perfiles,
   cookies, credenciales, retos de autenticación ni emparejamientos.
2. Exportar JSON y volcado PostgreSQL `pg_dump -Fc` del origen en reposo.
   Guardar además preferencias externas permitidas y copias históricas en
   almacenamiento privado cifrado. Registrar SHA-256, fecha, versión y
   generación, verificar `pg_restore --list` y mantener otra copia desconectada.
3. Crear una instalación diaria nueva con secreto, volumen y selector propios,
   distinta de UAT. Restaurar en una base de preparación vacía con
   `pg_restore --single-transaction --no-owner` bajo el rol de destino.
   Revisar antes cualquier vínculo con juez o credencial del volcado: si se
   detecta alguno, detener el traslado y acordar exclusión y revocación.
4. Antes de migrar comparar tablas, recuentos, contenido, historial y generación.
   Ejecutar Flyway solo en la copia. Comparar después borradores y soluciones
   por lenguaje, ejecuciones, sesiones, revisiones, progreso, etiquetas, ajustes
   y modelos BKT, Elo y FSRS omitiendo solo el instante de cálculo. Revisar
   cambios previstos de esquema o algoritmo. Reconstruir rutas locales de
   herramientas y preferencias permitidas, manteniendo el puente apagado.
5. Validar apertura, ejecución, guardado y reinicio; solicitar conformidad antes
   de cambiar el selector. Ante diferencias conservar ambas instalaciones y
   regresar al origen sin sobrescribirlo. Tras nuevas escrituras, exportar el
   progreso nuevo antes de cualquier reversión. No degradar un esquema.

Ensayo: `python3 desktop/migration.py RUTA_AL_TARBALL_UAT RUTA_JDK17` en
29651/29652/59651. Proyecto efímero, tres borradores, revisiones, sesiones,
declaración manual ficticia local, repaso GOOD, preferencias y ejecución C.
Comparación V23→V23 en otra base con volcado y JSON, modelos y preferencias
iguales. No valida configuraciones externas ni un origen personal desconocido.
Para V19→V23 y retorno entre dos JAR V23 ver `integration.py` y `signed.py`.
Este último comprueba diez rechazos con claves efímeras y GitHub simulado.
La distribución real requiere firma externa, CI del tag, revisión del informe
y verificación independiente del kit según README.md. Sin publicación estable.

La auditoría independiente de UAT señaló dos riesgos altos: procedencia del kit
y divergencia del runtime de systemd en los ensayos. La segunda lectura confirmó
su corrección estática. Se completó la guía de firma y se vinculó la pausa de
actualización al selector de rollback para cubrir una interrupción antes de
retirar el indicador de actualización automática.
