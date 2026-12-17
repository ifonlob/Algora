# 9. Manual de usuario

## Cómo usar este manual

Este manual describe las funcionalidades **disponibles y verificables** en la versión publicada v1.0.0 y en el desarrollo de la rama `develop`. Cada paso se basa en la interfaz real de Algora. Las capturas se generaron con Playwright sobre datos sintéticos propios en una instancia desechable; los títulos, el ejercicio, la prueba y el código son de demostración, y los contadores provienen de la sesión real. No se descargaron muestras del juez para las capturas.

Las capturas están en formato WebP, bajo `docs/img/`, con texto alternativo descriptivo. Si no se dispone de una instancia en ejecución, las capturas no son necesarias para operar la aplicación; cada paso está descrito por escrito.

> Las funcionalidades pendientes del roadmap (calibración del motor adaptativo, despliegue remoto, multiusuario, etc.) no se presentan como disponibles.

---

## 1. Primer arranque y pantalla de Inicio

### 1.1 Arrancar la aplicación

**Desde la release v1.0.0:**

1. Descargar `algora-1.0.0.tar.gz` y `SHA256SUMS` de la release oficial.
2. Verificar: `sha256sum -c SHA256SUMS`.
3. Extraer: `mkdir instalacion && tar -xzf algora-1.0.0.tar.gz -C instalacion`.
4. Entrar: `cd instalacion/algora-1.0.0`.
5. Volver a verificar: `sha256sum -c SHA256SUMS`.
6. Crear configuración: `install -m 600 .env.example .env`.
7. Editar `.env` y cambiar `RETOLAB_DB_PASSWORD` antes del primer arranque.
8. Arrancar: `./scripts/start-release.sh`.
9. Abrir **http://127.0.0.1:8741**.

**Desde el código fuente:**

1. `git clone --branch v1.0.0 https://github.com/ifonlob/Algora.git && cd Algora`.
2. `install -m 600 .env.example .env` y editar `.env`.
3. `./scripts/dev`.
4. Abrir **http://127.0.0.1:5173**.

### 1.2 Pantalla de Inicio

El Inicio permite continuar un reto ya abierto o empezar uno nuevo, muestra sugerencias justificadas, repasos pendientes y la actividad de siete días. La barra superior indica la disponibilidad del ejecutor y permite comprobarla de nuevo.

**Pasos:**
1. Abrir la aplicación. Aparece la pantalla de Inicio.
2. Si hay una sesión abierta, usar el botón de continuar para recuperar el borrador del reto y el lenguaje.
3. Si no hay sesión, explorar las sugerencias (con motivo breve) o ir al Catálogo para elegir un reto.
4. Consultar los repasos pendientes, si los hay.

![Pantalla de Inicio de Algora con el acceso a la práctica, los repasos pendientes y la actividad semanal](docs/img/inicio.webp)

---

## 2. Catálogo y descubrimiento de problemas

### 2.1 Buscar y filtrar retos

Desde el Catálogo se pueden buscar retos por ID o título y filtrar por concepto y dificultad. Las fichas descubiertas no necesariamente tienen una muestra disponible. Los filtros se conservan al volver del editor.

**Pasos:**
1. Ir al Catálogo desde la navegación principal.
2. Escribir un ID (con o sin `#`) o un título en el buscador.
3. Aplicar filtros de concepto y dificultad si se desea.
4. Navegar por las páginas de resultados (paginación desde 0).
5. Limpiar filtros cuando se quiera restablecer la lista completa.

### 2.2 Abrir la ficha de un reto

Al seleccionar un reto se abre su ficha con ID, título, procedencia, enlace oficial cuando corresponde, entrada, salida, restricciones y ejemplos. Las muestras conservan formato monoespaciado, espacios relevantes y posibilidad de copia.

**Pasos:**
1. Pulsar sobre una ficha del listado.
2. Revisar el enunciado, las restricciones y los ejemplos de entrada/salida.
3. Si hay un enlace oficial, abrirlo para consultar el problema original en ¡Acepta el reto!.

![Ficha de un reto con enunciado, entrada, salida y ejemplos de muestra](docs/img/ficha.webp)

---

## 3. Cuaderno de resolución (editor y pruebas)

### 3.1 Escribir código en el editor

El editor integrado es CodeMirror 6 con resaltado de sintaxis para Java, C y C++. Cada lenguaje conserva su propio borrador. Cambiar de lenguaje cambia el borrador y el resaltado, sin sobrescribir el código.

**Pasos:**
1. Abrir un reto y pasar al editor.
2. Seleccionar el lenguaje (Java por defecto).
3. Escribir el código. El borrador se guarda automáticamente por lenguaje.
4. Usar una plantilla automática por esquema de entrada (contador, centinela, EOF, caso único…) o una plantilla manual con previsualización.

![Editor Java con una prueba personal para sumar dos enteros](docs/img/editor.webp)

### 3.2 Ejecutar muestras

Junto a «Ejecutar muestras», están «Enviar al juez» y «Confirmar aceptación del juez». La ejecución local compara la salida con la esperada. Una ejecución local no es un envío al juez ni un veredicto oficial.

**Pasos:**
1. Escribir el código en el editor.
2. Pulsar «Ejecutar muestras».
3. Revisar el resultado: entrada, salida esperada, salida obtenida, stderr y diagnóstico del compilador.
4. Si hay discrepancia, identificar la primera discrepancia y los caracteres invisibles si la comparación los necesita.
5. El resultado queda vinculado a la revisión exacta ejecutada.

### 3.3 Ejecutar entrada personalizada

Permite probar con una entrada propia además de las muestras públicas.

**Pasos:**
1. En el panel de pruebas, elegir «Ejecutar entrada personalizada».
2. Escribir la entrada y, opcionalmente, la salida esperada.
3. Pulsar ejecutar y revisar el resultado.

### 3.4 Cancelar y exportar

Se puede cancelar una ejecución en curso y exportar el código exacto de una revisión.

**Pasos:**
1. Durante una ejecución, pulsar «Cancelar» si se desea detener.
2. Para conservar una solución, usar «Descargar el código exacto» desde el historial de revisiones.

---

## 4. Historial de revisiones

Cada revisión es una instantánea inmutable de código y lenguaje, conservada para reproducir resultados.

**Pasos:**
1. Ir al historial del reto abierto.
2. Nombrar alternativas, comparar revisiones y ver las diferencias.
3. Restaurar una revisión como nueva (genera una nueva revisión, no sobrescribe).
4. Descargar el código exacto de cualquier revisión.

---

## 5. Notas, favoritos y valoración

Cada reto admite notas personales, enunciado privado autorizado, favoritos y valoración propia sobre la estimación didáctica.

**Pasos:**
1. Abrir el panel de notas del reto.
2. Escribir notas personales (nunca salen del cuaderno).
3. Marcar el reto como favorito.
4. Valorar la estimación didáctica del reto.

---

## 6. Sesiones, pausa y reanudación

Solo existe una sesión activa. Al cambiar de reto, se elige entre continuar, cancelar o suspender y cambiar. El cambio es transaccional: si algo falla, no quedan sesiones huérfanas ni se pierde la anterior.

**Pasos:**
1. Abrir un reto: se inicia una sesión.
2. Para cambiar de reto sin perder el trabajo, elegir «suspender y cambiar».
3. Para reanudar, usar Inicio, Plan, Progreso o Catálogo (incluso tras recargar).
4. Suspender conserva borrador y contexto sin generar evidencia de aprendizaje.

### 6.1 Cerrar una sesión y reflexionar

Al cerrar, se puede añadir una reflexión (opcional, al menos 25 caracteres para acreditar aplicación autónoma en repasos).

**Pasos:**
1. Pulsar cerrar sesión.
2. Opcional: escribir la reflexión.
3. En repasos, declarar el código y el lenguaje del editor de repaso, y opcionalmente una valoración (`AGAIN`, `HARD`, `GOOD`, `EASY`).
4. La sesión queda cerrada con su revisión, lenguaje, fechas y motivo de inclusión/exclusión.

![Plan de práctica con el selector de recomendador y una sesión abierta](docs/img/plan.webp)

---

## 7. Seguimiento del aprendizaje (Progreso)

El progreso es determinista y auditable, sin IA: ventanas de 60/30 días, niveles por habilidad (practicado, autónomo, repasado). Pedir pistas, tardar o fallar no penaliza.

**Pasos:**
1. Ir a Progreso desde la navegación principal.
2. Distinguir lo que se ha hecho de lo que ya tiene evidencia de aprendizaje.
3. Consultar el resumen semanal y las habilidades sin evidencia suficiente.
4. Revisar la procedencia de los indicadores de cada reto (`GET /dashboard/evidence/{problemId}`).

![Progreso con el resumen semanal y las habilidades sin evidencia suficiente](docs/img/progreso.webp)

---

## 8. Plan de práctica y recomendaciones

El Plan organiza el objetivo, el tiempo y los repasos. Muestra sugerencias justificadas con motivo, familia y evidencia vinculada.

**Pasos:**
1. Ir al Plan de práctica.
2. Revisar las sugerencias por familia (repaso vencido, refuerzo, siguiente desafío).
3. Cada sugerencia incluye `reason`, `evidence` (máx. 3 ejecuciones existentes) y `family`.
4. Seleccionar un reto sugerido para practicar.
5. Si no hay datos suficientes, el panel muestra una lista vacía sin afirmar falta de personalización.

---

## 9. Repasos

Los repasos ocultan el código anterior hasta que el estudiante identifica la sesión: primero recuerda, después miran. Cerrar un repaso requiere código y lenguaje (código en blanco devuelve 400).

**Pasos:**
1. Ir a los repasos pendientes desde Inicio o Progreso.
2. Seleccionar un repaso vencido o de hoy.
3. Escribir el código desde la memoria (el código anterior está oculto).
4. Cerrar el repaso con el código y el lenguaje.
5. Opcional: declarar una valoración de recuerdo (`AGAIN`, `HARD`, `GOOD`, `EASY`) sobre cómo se recuperó el planteamiento.

---

## 10. Tutor opcional (con consentimiento)

El tutor es un compañero de razonamiento, no un sustituto. Propone cambios revisables: nunca sustituye el código en silencio. Toda consulta remota muestra destino y exige confirmación por consulta.

**Pasos:**
1. Ir a Ajustes → Tutor y privacidad.
2. Ver el destino y la duración antes de guardar una clave en un campo enmascarado.
3. Elegir un proveedor (temporal o de arranque) y confirmar el envío por consulta.
4. Desde el editor, pedir pista, explicar error, revisar enfoque, analizar complejidad, buscar caso límite o comparar alternativas.
5. Revisar los cambios propuestos y aplicarlos de forma voluntaria.
6. Desactivar el proveedor cuando se desee.

Las notas y el enunciado privado nunca salen del cuaderno; la clave, si se introduce en pantalla, vive solo en la memoria del backend.

---

## 11. Copias privadas (exportar, restaurar, borrar)

Desde Ajustes se puede exportar el JSON del cuaderno, restaurarlo en un destino vacío o borrar datos personales.

**Pasos (exportar):**
1. Ir a Ajustes → Copia privada.
2. Pulsar exportar. Se descarga un JSON que excluye secretos pero contiene el trabajo.
3. Guardar el archivo fuera del volumen de la instalación.

**Pasos (restaurar):**
1. Preparar una instalación desechable y vacía.
2. Elegir el archivo JSON de copia.
3. La restauración valida el formato y las relaciones en una transacción.
4. Verificar la restauración antes de actualizar la instalación principal.

**Pasos (borrar):**
1. Ir a Ajustes → Borrar datos personales.
2. Confirmar la eliminación. Requiere confirmación proporcionada al riesgo.

---

## 12. Ajustes

Agrupan apariencia, editor, preferencias de aprendizaje, privacidad y proveedores. Se muestra el estado real de las integraciones sin exponer claves.

**Pasos:**
1. Ir a Ajustes desde la navegación principal.
2. Cambiar tema (claro/oscuro) y tamaño de fuente; recargar para conservar preferencias.
3. Configurar compiladores locales (JDK 7 real opcional, OpenJDK 17, GCC, G++).
4. Gestionar el tutor y la privacidad (consentimiento por consulta).
5. Gestionar copias privadas y borrado de datos.

---

## Limitaciones del manual

- Todas las capturas usaron datos sintéticos propios; no hay datos personales ni del juez.
- Superar las muestras locales no es aceptación oficial del juez.
- El motor adaptativo no está calibrado empíricamente; se muestra como hipótesis.
- No hay roles de profesor ni multiusuario.

## Navegación

[Anterior: 08-despliegue.md](08-despliegue.md) | [Índice: docs/README.md](README.md) | [Siguiente: 10-conclusiones.md](10-conclusiones.md)
