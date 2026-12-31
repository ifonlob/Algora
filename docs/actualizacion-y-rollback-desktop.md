# Actualización, copia de seguridad y rollback — Algora Desktop

Esta guía describe cómo actualizar una instalación existente (incluida la transición desde el modo ventana `--app` de navegador hacia el shell autónomo Tauri 2) preservando todos los datos del usuario y con rollback probado.

## 1. Requisitos previos obligatorios antes de actualizar

1. **Cerrar cualquier sesión activa de Algora Desktop** y comprobar que no quedan procesos del backend ni de la ventana escuchando en el puerto local (`18741`).
2. **Realizar una copia de seguridad cifrada y verificada** de:
   - Base de datos PostgreSQL de la instalación (`committed.json` → release activa).
   - Configuración privada (`settings.json`, `bridge.json`, `desktop-browser.json`, `bridge-state.json`, autorización G1 vigente).
   - Launcher y metadatos de la release anterior.
3. **Verificar la restauración** de la copia en una ruta/instancia aislada antes de conmutar.
4. **Comprobar que los entornos ajenos permanecen intactos** (p. ej. `retolab-db-1`, V22, V23 y UAT).

## 2. Transición desde Brave `--app` al shell autónomo Tauri 2

Al instalar el candidato autónomo (`algora` + `algora-bridge-host`) en una instalación XDG existente:

1. `desktop/algora.py` conserva intacta la base de datos activa (`committed.json`), `bridge.json` y el archivo de autorización G1 aprobado.
2. `algora.py` registra los binarios `algora` y `algora-bridge-host` en el directorio de binarios privado de la instalación, actualiza el `.desktop` con `StartupWMClass=algora` y registra el manifiesto Native Messaging `es.algora.judge_bridge.json` para los navegadores Chromium detectados.
3. Al arrancar por primera vez:
   - La interfaz se abre en su propia ventana (`app_id="algora"`), sin barra de direcciones ni pestañas del navegador.
   - El asistente inicial permite elegir el navegador externo (sin leer datos privados) u omitirse con `Escape`.
   - `bridge-state.json` mantiene cualquier revocación manual previa (`manuallyRevoked`) tras el reinicio.

## 3. Verificaciones tras actualizar

Ejecutar las comprobaciones básicas:
1. Apertura desde el lanzador/dock con identidad e icono propios (`app_id="algora"`).
2. Instancia única (una segunda apertura enfoca la ventana existente).
3. Cero barra de navegador y bloqueo de navegación externa fuera de `http://127.0.0.1:<puerto>`.
4. Datos históricos presentes (retos, borradores, sesiones, ejecuciones, estadísticas).
5. Funcionamiento 100 % offline sin abrir ningún navegador.
6. Delegación externa de enlaces de ¡Acepta el reto! al navegador elegido.
7. Handshake del host Native Messaging `es.algora.judge_bridge` (si la extensión está instalada).
8. `lookup=false`, `receipt=false` y G2-B desactivada en `/api/v1/services`.
9. Cierre limpio con `0` procesos supervivientes.

## 4. Procedimiento de rollback

Si cualquiera de las comprobaciones falla o se detecta una regresión:

1. Detener la aplicación y verificar que no quedan procesos activos (`algora`, backend JVM ni `algora-bridge-host`).
2. Restaurar la referencia anterior en `committed.json` (o reinstalar el `.deb` previo con `sudo dpkg -i algora-desktop_<prev>_amd64.deb`).
3. Si se ejecutaron migraciones de esquema incompatibles, restaurar la copia cifrada verificada tomada en el paso 1 sobre una base limpia antes de arrancar la versión anterior.
4. Si se desea revertir también el registro Native Messaging, ejecutar `algora uninstall` (que elimina de forma verificada únicamente los manifiestos propios) o retirar manualmente `es.algora.judge_bridge.json` tras comprobar que contiene `"name": "es.algora.judge_bridge"`.
5. Arrancar la versión anterior y confirmar que los datos y servicios están operativos.
