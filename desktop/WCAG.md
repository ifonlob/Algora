# Mantenimiento GTK · revisión WCAG 2.2 A y AA

Ámbito: ventana de mantenimiento, avisos y errores de Desktop. Se aplican
los criterios de WCAG 2.2 al software de escritorio con el enfoque WCAG2ICT.
La evaluación no incluye la web, el tema de terceros, el dock ni la extensión.
Resultado: evidencias parciales de conformidad, sin certificación AA.

## Ensayo reproducible

`python3 desktop/accessibility.py` inicia Xvfb, D-Bus, AT-SPI y Orca privados.
La entrada sintética solo se envía al servidor X autenticado del ensayo. La
ventana real se reduce a 320 × 256 con texto a 192 dpi. Se recorren los diez
botones, se comprueban tamaño, foco y límites de la ventana, se vuelve al
botón anterior, se activa y cancela la retirada y se provoca un error de
estado en un HOME vacío. Se verifica la salida de voz generada por Orca en su
registro, sin reproducir audio personal. Se exige el nombre de cada botón,
«cancelada» y «Error.». Se observó también «En curso: Versión y estado».
La prueba inicial falló sin el registro AT-SPI en el bus privado; ahora se
inicia explícitamente. La prueba posterior pasó. No se usó `orca --replace`.

## Matriz de criterios

| WCAG 2.2 | Evidencia y resultado |
|---|---|
| 1.1.1 | Todas las acciones llevan texto. El icono de ventana acompaña al título; no transmite una instrucción exclusiva. |
| 1.2.1–1.2.5 | Sin audio, vídeo ni contenido temporal. |
| 1.3.1–1.3.3 | Caja vertical, texto de estado, botones GTK con nombre explícito. Orden visual y de Tab coincidentes. Las instrucciones no se basan en posición o color. |
| 1.3.4–1.3.5 | Sin orientación fijada ni campos de datos personales. |
| 1.4.1–1.4.3 | Errores, actividad y confirmaciones con texto. Sin reproducción automática. Contraste del texto normal 15,53:1, botones 14,16:1 y hover 12,35:1. |
| 1.4.4–1.4.5 | 200 % de texto, etiquetas multilínea sin elipsis. Sin imágenes de texto. |
| 1.4.10–1.4.11 | Reflow a 320 px, desplazamiento vertical hasta el último botón. Borde de botón 6,49:1 sobre blanco y 5,16:1 sobre hover. Contorno de foco 9,72:1 sobre blanco. |
| 1.4.12 | Las etiquetas admiten crecimiento vertical y salto de línea. Pendiente comprobar espaciado personalizado de texto con temas de usuario. |
| 1.4.13 | No aparecen paneles emergentes al pasar el puntero o al enfocar. |
| 2.1.1–2.1.2, 2.1.4 | Tab, Mayús+Tab, Espacio, Intro, Escape y F6. Sin atajos de carácter. Escape durante una operación solicita cancelar en un punto seguro; una fase crítica puede requerir espera. |
| 2.2.1–2.2.2, 2.3.1 | Sin plazos para introducir datos, animaciones de contenido o destellos. Los timeouts operativos no requieren respuesta del usuario. |
| 2.4.1–2.4.4 | Una ventana sin bloques repetidos ni enlaces. Título específico, orden secuencial y retorno al mensaje mediante F6. |
| 2.4.5–2.4.7 | No existe conjunto de páginas. Etiquetas descriptivas y contorno de foco de 3 px. |
| 2.4.11 | El viewport sigue el foco. Se comprueba que cada botón enfocado esté dentro del área visible. Revisar visualmente contornos y barra de desplazamiento superpuesta en el tema definitivo. |
| 2.5.1–2.5.4 | Acciones mediante clic convencional o teclado, sin gestos ni movimientos. Activación por `clicked`; el nombre accesible coincide con el texto. |
| 2.5.7–2.5.8 | No hay arrastre obligatorio. Los diez controles superan o igualan 24 × 24 px en el ensayo. |
| 3.1.1–3.1.2 | Mensajes en español. La pronunciación y nombres de rol dependen de la configuración de GTK/Orca; en el entorno C.UTF-8 Orca anunció el rol en inglés. Verificar voz española y mensajes de dependencias en sesión localizada. |
| 3.2.1–3.2.4, 3.2.6 | El foco no activa acciones. Se anuncia la apertura de registros mediante la etiqueta del botón. Una sola vista, orden estable, sin ayuda repetida. |
| 3.3.1–3.3.4 | No hay formulario. Error con texto y sugerencia para archivo ausente o dañado, dependencia, firma y bloqueo. Segunda activación explícita para actualizar, reparar, revertir o retirar; Escape cancela. La retirada retiene datos. |
| 3.3.7–3.3.8 | Sin captura redundante ni autenticación interactiva en mantenimiento. |
| 4.1.2–4.1.3 | Nombres y roles GTK accesibles por AT-SPI. Estado, resultado y error se presentan en texto y con `announce`. Orca verbalizó los botones y cambios. Puede repetir una frase cuando coinciden cambio de foco y anuncio. |

El contraste se calculó desde los colores CSS sRGB de `dialog()`, con
`(L clara + 0,05) / (L oscura + 0,05)`. Texto `#17243b`, fondos `#ffffff`,
`#eff5fc` y `#d7e7fa`, borde `#456080`, foco `#003d9e`. No se han certificado
las sustituciones de color del compositor o temas externos.

Antes del uso estable: lectura humana con voz española y teclado bajo Wayland
nativo, revisión de mensajes largos y repetidos, alto contraste del sistema,
ampliación, espaciado, foco en los extremos y cancelación durante una operación
real. No extrapolar el resultado de Xvfb a todas las tecnologías de apoyo.
