# Diseño de Algora

El cuaderno se usa en sesiones cortas y en lecturas prolongadas. La navegación
y las acciones usan el modo **Operate**; el enunciado usa **Read**. En escritorio,
el enunciado queda a la izquierda; el editor, las pruebas y el tutor van en una
columna de trabajo. Ambos separadores admiten arrastre y flechas. En móvil se
mantienen las acciones principales y se recorren los paneles con pestañas.

## Sistema visual

| Rol | Claro | Oscuro |
|---|---|---|
| Fondo | `#f3f5fa` | `#11182a` |
| Superficie | `#ffffff` | `#192338` |
| Texto principal | `#172343` | `#eff3ff` |
| Texto secundario | `#52617b` | `#b0bfdb` |
| Acción principal | `#2852bd` | `#a9bdff` |
| Foco | `#426ff1` | `#adc1ff` |

Manrope Variable es la tipografía de lectura y navegación. JetBrains Mono
Variable se reserva para código, IDs y medidas. Las fuentes se sirven
localmente. Los estados de guardado y ejecución incluyen texto; las muestras
que coinciden y los errores se distinguen también por icono o etiqueta. El
tamaño del editor y el tema se conservan en el navegador.

El selector de lenguaje y el nombre del archivo se muestran junto al estado
de guardado. Cambiar de lenguaje cambia el borrador y el resaltado. Los
resultados mantienen visible el lenguaje de la revisión ejecutada.

Inicio ofrece una acción principal para empezar o continuar y tres sugerencias
en una lista. La ilustración SVG del espacio de trabajo es decorativa. Las
cifras semanales provienen de actividad almacenada. Los conceptos y niveles se
pueden ocultar; las rutas temáticas informan de que el tema orienta el enfoque.

La fuente de tokens es [`frontend/src/styles.css`](frontend/src/styles.css).
