# Diseño de Algora

> Contrato de diseño y experiencia de usuario. Define la intención del producto, las reglas visuales y los patrones de interacción que deben respetar todas las funcionalidades.

## 1. Alcance y fuentes de verdad

Algora es un entorno de aprendizaje de programación competitiva centrado en practicar, comprender, corregir y consolidar conocimientos. No es únicamente un juez de código ni un dashboard de actividad.

Este documento distingue tres tipos de decisiones:

- **Base existente:** decisiones conservadas del DESIGN.md original.
- **Norma:** comportamiento de diseño que debe respetar cualquier implementación nueva.
- **Propuesta:** valor o funcionalidad que debe contrastarse con el repositorio y validarse antes de incorporarse.

La fuente de tokens implementados es [`frontend/src/styles.css`](frontend/src/styles.css). Los valores nuevos de este documento son propuestas hasta que se incorporen y comprueben en dicha fuente. La [especificación](SPEC.md) determina el alcance funcional; la [guía de contribución](docs/development-workflow.md) describe cómo probar y presentar los cambios. No simular funcionalidades ausentes para satisfacer una propuesta visual.

## 2. Visión y usuarios

La experiencia debe permitir comenzar un reto en pocos pasos, dedicar la atención al razonamiento y regresar a una solución sin perder trabajo ni contexto.

Usuarios principales: estudiantes de programación y personas que entrenan algoritmia, desde fundamentos hasta técnicas avanzadas. La interfaz debe servir tanto para sesiones cortas como para lecturas y sesiones de concentración prolongadas.

Principios de producto:

1. La tarea principal tiene prioridad sobre la decoración.
2. La comprensión tiene prioridad sobre la velocidad y la gamificación.
3. La autonomía tiene prioridad sobre revelar soluciones.
4. La evidencia tiene prioridad sobre las métricas llamativas.
5. La continuidad del trabajo tiene prioridad sobre cualquier transición visual.
6. La consistencia tiene prioridad sobre la novedad de un componente aislado.
7. Los errores deben orientar hacia la siguiente acción, no castigar al usuario.

## 3. Dirección artística

Personalidad: técnica, serena, precisa, cercana y educativa. Algora debe parecer una herramienta profesional de estudio, no una landing page comercial trasladada al editor.

Referencias conceptuales: la claridad de un cuaderno de trabajo, la eficiencia de un IDE, la organización de una biblioteca de problemas y la legibilidad de documentación técnica. No copiar interfaces de otros productos.

La marca utiliza el símbolo de programación, progresión y logro de Algora. Usar el recurso SVG oficial del proyecto cuando esté disponible; no reconstruirlo mediante emojis o iconos genéricos. Mantener proporciones, espacio libre y contraste. El símbolo puede sustituir al nombre en navegación compacta; proporcionar nombre accesible cuando actúe como enlace.

## 4. Modos de diseño

### Operate

Modo predominante para navegación, catálogo, editor, pruebas, tutor y controles. Prioriza densidad funcional, alineación, feedback inmediato, estados claros y uso por teclado. Evitar cabeceras gigantes, espacios muertos y elementos ornamentales.

### Read

Modo del enunciado, explicaciones y material didáctico. Prioriza longitud de línea, interlineado, jerarquía editorial, separación entre conceptos y ejemplos. No convertir cada párrafo en una tarjeta.

### Convivencia

El espacio de resolución combina ambos modos. Los controles no deben competir con la lectura. El contenido largo no debe desplazar las acciones principales ni provocar desplazamientos inesperados del editor.

## 5. Sistema cromático

### 5.1 Base existente

| Rol semántico | Claro | Oscuro |
|---|---|---|
| Fondo y superficie | `#ffffff` | `#141a23` |
| Navegación | `#f6f8fb` | `#0e141d` |
| Destino seleccionado | `#dfeaff` | `#213554` |
| Texto principal | `#172236` | `#eff3ff` |
| Texto secundario | `#506078` | `#b0bfdb` |
| Acción principal | `#2059c9` | `#a9bdff` |
| Línea activa del editor | `#f0f5ff` | `#0e141d` |
| Foco | `#426ff1` | `#adc1ff` |

### 5.2 Extensiones propuestas

Valores iniciales a comprobar en contexto, no sustituciones automáticas de tokens existentes.

| Rol | Claro | Oscuro |
|---|---|---|
| Superficie secundaria | `#edf1f8` | `#202c43` |
| Superficie hover | `#e8eef9` | `#293650` |
| Borde decorativo | `#dce3ef` | `#34435d` |
| Borde de control | `#73839d` | `#8191ad` |
| Texto sobre acción principal | `#ffffff` | `#11182a` |
| Éxito texto | `#176744` | `#86e0b0` |
| Éxito fondo | `#e4f6eb` | `#19382c` |
| Advertencia texto | `#855400` | `#ffcf80` |
| Advertencia fondo | `#fff2d6` | `#41321c` |
| Error texto | `#a52a3a` | `#ffadb5` |
| Error fondo | `#fdebef` | `#482631` |
| Información texto | `#2852bd` | `#a9bdff` |
| Información fondo | `#e9efff` | `#25365a` |
| Tutor/acento secundario | `#6650b5` | `#c6b6ff` |

Usar tokens semánticos, no colores literales dispersos en componentes. Mapearlos a los nombres existentes antes de crear otros nuevos. Como convención orientativa: `--color-bg`, `--color-surface`, `--color-text`, `--color-text-muted`, `--color-action`, `--color-on-action`, `--color-focus`, `--color-border`, `--color-success`, `--color-warning`, `--color-danger`.

El azul identifica acciones primarias; verde, advertencia y error representan estados y no decoración. El color del tutor puede diferenciar su área sin teñir toda la interfaz. Nunca utilizar el color como único indicador. Validar contraste en cada combinación real, incluidos hover, selección, gráficos y foco. No asumir que cualquier combinación de la tabla cumple accesibilidad.

## 6. Tipografía

Base existente: Manrope Variable para navegación y lectura; JetBrains Mono Variable para código, IDs y medidas. Servir fuentes localmente. Mantener fallbacks adecuados y permitir zoom del navegador.

Escala propuesta (expresar en rem cuando corresponda):

| Uso | Tamaño | Interlineado | Peso orientativo |
|---|---|---|---|
| Título de página | 28–32 px | 1.2 | 700 |
| Título de sección | 20–24 px | 1.3 | 650–700 |
| Título de panel | 16–18 px | 1.4 | 600–700 |
| Lectura de enunciado | 16 px | 1.65 | 400–500 |
| Interfaz general | 14–15 px | 1.5 | 400–600 |
| Etiqueta secundaria | 12–13 px | 1.45 | 500 |
| Código | 14 px configurable | 1.6 | 400 |

Procurar líneas de lectura de 55–80 caracteres cuando el ancho lo permita. Evitar texto excesivamente pequeño, mayúsculas prolongadas y pesos fuertes en todos los elementos. Usar cifras tabulares o monoespaciadas para magnitudes comparables; mantener unidades y significado visibles. Los encabezados deben seguir una jerarquía semántica real.

## 7. Espaciado, geometría y profundidad

Los tokens `--space-1` a `--space-6` equivalen a 4, 8, 12, 16, 24 y 32 px con raíz de 16 px. Usar 4–8 px para relaciones estrechas; 12–16 px dentro de grupos; 24–32 px entre secciones.

Controles de 5 px (`--control-radius`) y superficies de 8 px (`--radius`). En Plan, Progreso y Ajustes, preferir renglones con título al margen a tarjetas de igual altura que dejan huecos. `learning.css` coloca los títulos encima cuando el contenedor mide menos de 50 rem. La sombra `--dialog-shadow` se reserva para el diálogo.

Diferenciar superficies mediante fondo, borde y espacio antes de usar sombras. Reservar elevación para elementos flotantes como menús, popovers y diálogos. Mantener una jerarquía de capas documentada: contenido, elementos sticky, menús, diálogos y notificaciones. Comprobar que los paneles de CodeMirror, incluida la búsqueda, siguen accesibles.

## 8. Layout y responsive design

Diseño fluido basado en grid y flex, con `min-width: 0` en paneles que contienen código o texto largo. Evitar desbordamientos horizontales de página; permitir desplazamiento localizado de código, tablas o salidas cuando sea necesario.

Por encima de 850 px la navegación lateral usa el tema completo, incluido el pie privado. En práctica se estrecha a 90 px, con icono y texto, para dar espacio al código sin esconder destinos. Hasta 850 px se convierte en una fila de cinco accesos bajo la marca. Hasta 680 px el cuaderno alterna paneles y cada fila del catálogo distribuye sus datos bajo el título, sin perder campos. El ancho disponible de escritura determina si las salidas caben en paralelo.

- Escritorio: navegación estable, enunciado a la izquierda; editor, pruebas y tutor en columna de trabajo. Mantener la distribución existente y sus dos separadores.
- Ancho intermedio: compactar navegación y permitir alternar paneles secundarios; no comprimir el editor hasta hacerlo inútil.
- Móvil: pestañas para recorrer paneles; conservar acciones esenciales, borrador, resultados y contexto al alternarlas. No prometer equivalencia completa con un IDE de escritorio.

Los separadores admiten arrastre y flechas, nombres accesibles, límites razonables y foco visible. Guardar dimensiones por contexto y reajustarlas cuando cambie el viewport; incluir restablecimiento. No impedir que una persona use el espacio de trabajo mediante teclado.

## 9. Navegación y arquitectura de información

Agrupar destinos por tarea: Inicio, Problemas, Aprendizaje/Progreso, Repasos, Historial y Ajustes, según funcionalidades reales. El Visual Lab será un destino únicamente cuando esté implementado.

Mantener activo el destino actual. Mostrar etiquetas además de iconos en navegación expandida. Evitar más de un menú principal compitiendo por la atención. Preservar búsqueda, filtros y posición del catálogo al volver desde un reto cuando resulte viable. Las rutas directas deben recuperar el contexto correcto sin depender de haber visitado Inicio.

## 10. Sistema de componentes

Reutilizar componentes existentes antes de crear variantes. Cada componente interactivo debe contemplar reposo, hover, focus-visible, activo, seleccionado, deshabilitado y carga cuando proceda.

| Componente | Contrato |
|---|---|
| Botón primario | Una acción dominante por grupo funcional; etiqueta verbal clara. |
| Botón secundario | Acciones complementarias sin competir con la principal. |
| Botón de icono | Nombre accesible; tooltip complementario, no único nombre. |
| Campo de texto | Etiqueta persistente, ayuda y error asociado. |
| Select | Valor actual visible, navegación por teclado. |
| Pestañas | Selección visible, semántica y control de teclado correctos. |
| Badge | Estado o categoría breve; no simular un botón. |
| Tabla/lista | Filas legibles, encabezados, orden y filtros comprensibles. |
| Tooltip | Información breve no esencial para completar una tarea. |
| Diálogo | Foco gestionado, cierre previsible, acción y consecuencias claras. |
| Toast | Confirmaciones breves; errores persistentes también junto al origen. |
| Skeleton | Mantener dimensiones previsibles sin simular datos reales. |
| Separador | Ajuste por puntero y teclado; límites y valor accesible. |

Alturas orientativas: 36–40 px para controles compactos de escritorio y 44 px cuando sea práctico para interacción táctil. Evitar acciones pequeñas y próximas sin espacio suficiente. No ocultar operaciones críticas únicamente tras hover.

## 11. Iconografía e ilustraciones

Utilizar la biblioteca de iconos ya presente; mantener tamaño, grosor y alineación consistentes. Tamaños orientativos: 16 px en controles densos, 20 px en navegación y 24 px en acciones destacadas. No combinar bibliotecas sin necesidad.

Los iconos decorativos se ocultan a tecnologías de asistencia. Los iconos de estado se acompañan de texto o etiqueta. El identificador monoespaciado del reto une Inicio, Catálogo y editor; en Inicio sustituye a la ilustración genérica del editor.

## 12. Inicio

Objetivo: volver a practicar con la menor fricción.

Si existe una sesión abierta, el acceso principal recupera esa sesión y su modalidad. Un borrador distinto o el borrador normal de un repaso tienen un enlace secundario. Así la edición más reciente no se confunde con la sesión activa.

Conservar una acción principal para empezar o continuar y hasta tres sugerencias en una lista. Mostrar motivo breve de cada sugerencia, estado de la sesión y acceso a repasos pendientes si existen. Las cifras semanales provienen de actividad almacenada. No asumir que una muestra está disponible por conocer el título del reto.

No introducir gráficos sin una decisión que faciliten. Si no existen datos, mostrar una invitación a resolver el primer reto; no inventar rachas ni porcentajes. No repetir el mismo botón de empezar en múltiples tarjetas. Evitar mensajes de culpa por ausencia de actividad.

## 13. Catálogo de problemas

Priorizar búsqueda por ID o título, navegación por volúmenes y filtros pertinentes. Diferenciar volumen, dificultad estimada, categorías y estado personal. Mantener resultados sin clasificar identificados como tales.

La dificultad combina el nombre y una escala de una a cinco barras: Iniciación (verde), Básico (azul), Intermedio (ámbar), Intermedio alto (naranja) y Avanzado (violeta). «Sin clasificar» va en gris sin barras. El catálogo y la ficha comparten la escala; los selectores conservan los nombres y los colores cuando el sistema los admite. La escala describe dificultad, no dominio ni resultado. «Provisional» se indica aparte.

La columna Trabajo combina texto e icono: círculo gris para Sin empezar, lápiz azul para En curso, pausa gris para Aparcado, calendario ámbar para Pendiente de repaso y reloj rojizo para Repaso vencido. El volumen conserva su número junto a un color fijo: azul, turquesa, violeta, naranja, rosa, oliva, índigo y ocre para los volúmenes del 1 al 8. El filtro muestra el color del volumen seleccionado.

En listas densas, mostrar ID, título, estado y metadatos esenciales; el detalle adicional puede aparecer en la ficha. Permitir limpiar filtros y explicar resultados vacíos. Conservar selección y navegación al volver del cuaderno.

Los conceptos y niveles se pueden ocultar. Las rutas temáticas informan de que el tema orienta el enfoque. No revelar involuntariamente la técnica necesaria mediante etiquetas, recomendaciones, tooltips o mensajes del tutor cuando se haya elegido un modo sin pistas.

## 14. Cuaderno de resolución

La asistencia del editor usa el menú de CodeMirror con texto, tipo y
documentación; se activa desde Ajustes. Básico ofrece fragmentos, Estándar
añade completado semántico y diagnósticos, y Completo incorpora firmas,
documentación y ubicaciones. `Ctrl+Espacio` abre las propuestas; en Completo,
`Ctrl+Mayús+Espacio` consulta la firma. Las
ediciones que afectan otras partes del borrador se pueden revisar, aplicar
o descartar desde el editor. Los mensajes de análisis se identifican
aparte de Resultados.

Es la pantalla central del producto. Debe minimizar el tiempo entre abrir un problema y escribir código.

### Enunciado (Read)

Mostrar ID, título, procedencia y enlace oficial cuando corresponda. Organizar entrada, salida, restricciones y ejemplos con encabezados legibles. Las muestras deben conservar formato monoespaciado, espacios relevantes y posibilidad de copia. Evitar alterar contenido importado para adaptarlo visualmente.

### Editor (Operate)

El editor integrado es CodeMirror 6. Mantener un área útil amplia, numeración de líneas, resaltado de sintaxis y acciones de ejecución visibles. No recrear una barra de herramientas de IDE completa sin necesidad.

El selector de lenguaje y el nombre del archivo se muestran junto al estado de guardado. Cambiar de lenguaje cambia el borrador y el resaltado. Los resultados mantienen visible el lenguaje de la revisión ejecutada. No sobrescribir código al cambiar de reto, lenguaje o pestaña.

Conservar tema y tamaño de fuente del editor en el navegador. El tema de CodeMirror debe ser coherente con la aplicación. Evitar reinicializar el editor en cada render. Mantener posición del cursor y selección cuando sea viable. Los cambios sugeridos por IA requieren aplicación explícita y posibilidad de revisar diferencias.

### Acciones

Junto a «Ejecutar muestras» («Ejecutar» en móvil), mostrar «Enviar al juez» y «Confirmar AC». La declaración manual permite inspeccionar la revisión antes de aceptar. En escritorio amplio la cabecera permanece visible mientras no supere 132 px, para no tapar el foco al crecer el título. CodeMirror ajusta visualmente las líneas largas sin modificar el código. En Plantillas, indicar que elegir aplica; en Notas, que la preferencia no sustituye el código. Ante otra sesión activa, explicar en el diálogo qué se conserva al suspenderla. El repaso sin sesión identificada es una vista previa de solo lectura.

Distinguir ejecutar muestras, ejecutar entrada personalizada, cancelar y exportar según lo que exista. No etiquetar una ejecución local como envío oficial. Documentar atajos reales y no interceptar los del navegador o tecnologías de asistencia sin una razón clara.

**Depurar** abre un panel bajo el código y lleva el foco a su título. La línea
de pausa se anuncia con motivo y función; la selección de pila permite consultar
el llamador. El formulario de línea ofrece la misma acción que el margen.
Expansores nativos, cambios con texto, controles con foco estable, pestañas
móviles sin desmontar la sesión y Esc para volver al editor. Mostrar la entrada
usada junto a los resultados aunque cambie la prueba del próximo inicio.

### Pruebas y resultados

Mostrar qué revisión se ejecutó y su lenguaje. Separar entrada, salida esperada, salida obtenida, stderr y diagnóstico del compilador. Permitir copiar sin alterar datos. Mostrar primera discrepancia y caracteres invisibles si la comparación los necesita.

Los estados de guardado y ejecución incluyen texto; las muestras que coinciden y los errores se distinguen también por icono o etiqueta. Una salida antigua debe permanecer vinculada a su revisión y señalarse como tal si el editor cambió.

### Modo concentración (propuesta)

Permitir reducir navegación y plegar paneles secundarios sin perder acceso al enunciado, ejecución, guardado ni salida del modo. Conservar la configuración anterior al salir. No introducirlo si la funcionalidad existente ya resuelve la misma necesidad.

## 15. Estados semánticos y feedback

| Dimensión | Estados de referencia |
|---|---|
| Guardado | Cambios pendientes, guardando, guardado, conflicto, error recuperable |
| Ejecución | En cola, compilando, ejecutando, cancelado, finalizado, fallo de servicio |
| Pruebas | Sin ejecutar, coincidencia, salida distinta, error de compilación/ejecución, límite excedido |
| Resultado oficial | No registrado, declarado por usuario, verificado si hay integración autorizada |
| Aprendizaje | Sin evidencia, en práctica, aplicación autónoma, consolidación observada |

No colapsar las dimensiones en un único indicador verde. Superar muestras públicas no significa aceptación oficial. Un error del compilador no significa falta de dominio algorítmico. Un fallo del servicio no equivale a fallo del estudiante.

Mantener los mensajes cerca del área afectada. Explicar qué ocurrió, si se conserva el trabajo y qué acción puede realizarse. No mostrar códigos internos sin interpretación; conservar diagnósticos originales en detalles técnicos. Las regiones de estado accesibles deben anunciar cambios relevantes sin leer cada actualización del editor.

## 16. Tutor inteligente

El tutor es un compañero de razonamiento, no un sustituto del estudiante. Su panel debe permanecer subordinado al enunciado y al código. Permitir plegarlo y recuperar conversaciones por reto cuando la implementación lo soporte.

Acciones recomendadas: pedir pista, explicar error, revisar enfoque, analizar complejidad, buscar caso límite y comparar alternativas. Ofrecerlas según contexto, no como una cuadrícula permanente de tarjetas.

Jerarquía de ayuda: pregunta orientadora, ejemplo pequeño, explicación conceptual, pseudocódigo o modificación localizada, solución completa solo bajo petición explícita. Evitar spoilers incluso en títulos y avances de respuesta. Respetar restricciones del estudiante y su estructura de solución cuando sea posible.

Mostrar a qué revisión se refiere el análisis, distinguir hechos de hipótesis y no inventar resultados de ejecución. Las referencias a líneas deben corresponder al código analizado. Indicar generación, cancelación, error y reintento sin bloquear la práctica. Si hay streaming, no forzar scroll cuando el usuario está leyendo contenido anterior.

Usar bloques de código legibles, fórmulas accesibles y explicaciones progresivas. Las sugerencias de modificación deben ser revisables y voluntarias. La disponibilidad del tutor, el proveedor y el envío de código deben ser transparentes. No presentar afirmaciones de la IA como mediciones objetivas del progreso.

En Ajustes → Tutor y privacidad, mostrar destino y duración antes de guardar una clave en un campo enmascarado. Distinguir el proveedor temporal del de arranque, separar el guardado del permiso de envío y mostrar el resultado de cada acción. En el cuaderno, un cambio de proveedor requiere confirmar el nuevo destino.

**G0 ratificada el 26-12-2026.** En Ajustes → Juez oficial, distinguir el modo manual `D+` independiente y permanente, el estado del puente MV3 (código de 90 s, guía Chrome/Brave y desvinculación) y el WS de lectura para envíos propios (bloqueado hasta acreditar G1). Mostrar las paradas `403`/`429` y su motivo sin controles de evasión. El popup prepara código y lenguaje solo tras acción expresa; el usuario envía en el sitio oficial. Separar resultado local, resultado consultado («código sin confirmar») y confirmación humana (`attested: true`, `binding=DECLARADO`). Advertir si cambió el formulario. Para CE privado, ofrecer solo el enlace oficial. La valoración FSRS corresponde al usuario.

## 17. Progreso y aprendizaje

Priorizar respuestas accionables: qué he practicado, qué evidencia tengo de dominio, qué debo reforzar y qué reto conviene hacer después.

Si se implementan BKT, repetición espaciada o recomendaciones, presentar sus resultados como estimaciones y explicar su procedencia. No convertir valores sin calibrar en notas exactas. Distinguir actividad, resolución asistida, resolución autónoma y consolidación. No penalizar automáticamente el tiempo, las pistas o los intentos.

Visualizaciones recomendadas según datos reales:

- Lista de habilidades con estado y evidencia reciente.
- Evolución temporal con ejes, unidades y periodo explícitos.
- Mapa de prerrequisitos con alternativa navegable en lista.
- Repasos pendientes con fecha y motivo.
- Recomendaciones con justificación breve y acceso directo al reto.

No usar gráficos radar, anillos o porcentajes por estética. Las gráficas deben disponer de etiquetas y alternativa textual o tabular. No utilizar rojo y verde como única diferencia. En ausencia de evidencia mostrar «Datos insuficientes» y una acción útil.

## 18. Visual Lab (propuesta futura)

Entorno didáctico para visualizar algoritmos, únicamente cuando se implemente. Mantener un layout con visualización, código/pseudocódigo y explicación del paso actual. Controles: anterior, siguiente, reproducir/pausar, velocidad, reiniciar y datos personalizados cuando el algoritmo los admita.

Representar comparaciones, intercambios, índices, valores activos y estados descartados mediante color y etiquetas. El paso actual debe corresponder al estado del algoritmo y a la línea destacada. Permitir avanzar manualmente sin depender de animaciones. Explicar complejidad temporal y espacial y sus hipótesis. No confundir una animación ilustrativa con una medición de rendimiento.

Priorizar búsqueda, ordenación, frecuencias, dos punteros, prefijos, ventanas y recursividad; ampliar el catálogo según el alcance funcional. Enlazar retos relacionados sin revelar técnicas en modo sin pistas.

## 19. Historial, ajustes y recuperación

Historial: identificar reto, lenguaje, revisión, fecha y resultado por separado. Mostrar diferencias y consecuencias antes de restaurar; restaurar mediante nueva revisión cuando el backend lo permita. No utilizar confirmaciones intrusivas para acciones reversibles.

Ajustes: agrupar apariencia, editor, preferencias de aprendizaje, privacidad y proveedores. Mostrar estado real de integraciones sin exponer claves. Separar preferencias locales de información persistida en servidor. Las acciones destructivas deben indicar alcance y requerir confirmación proporcionada al riesgo.

## 20. Movimiento y microinteracciones

Propuesta: 100–180 ms para feedback de controles; 180–240 ms para transiciones de paneles no críticas. Evitar animar dimensiones del editor durante escritura o ejecución. No aplicar animaciones de entrada a cada tarjeta ni transiciones globales con `transition: all`.

Respetar `prefers-reduced-motion`. Permitir pausar visualizaciones didácticas. El movimiento nunca será necesario para comprender un resultado. Evitar confeti, rebotes y pulsaciones permanentes. Mostrar progreso indeterminado cuando no exista una medida real; no inventar porcentajes de ejecución.

## 21. Accesibilidad

Objetivo de diseño: WCAG 2.2 AA, sujeto a verificación real. No declarar conformidad sin auditoría.

- Contraste mínimo de 4.5:1 para texto normal y 3:1 para texto grande; comprobar contraste no textual de controles y estados cuando corresponda.
- Foco visible y no oculto por barras sticky o diálogos. No eliminar outline sin alternativa equivalente.
- Operación mediante teclado, incluidos separadores, pestañas, menús y acciones principales.
- Etiquetas accesibles, encabezados semánticos y landmarks; no reemplazar controles nativos sin necesidad.
- Objetivo táctil de 44 px cuando sea viable; verificar el mínimo aplicable de WCAG 2.2 y sus excepciones.
- Reflow a 320 CSS px y zoom de texto al 200 %, considerando las excepciones aplicables a contenido que requiere dos dimensiones, como determinados editores o tablas.
- Errores asociados a controles, estados anunciados con moderación y alternativas a señales exclusivamente visuales.
- Gestionar foco al abrir/cerrar diálogos y evitar trampas de teclado.
- Comprobar en CodeMirror el nombre accesible, el foco, la búsqueda y la salida del editor mediante teclado.

Referencias de verificación: https://www.w3.org/TR/WCAG22/ y https://www.w3.org/WAI/ARIA/apg/.

## 22. Lenguaje y microcopy

Interfaz en español. Tono directo, técnico cuando sea necesario y pedagógico sin infantilizar. Usar términos coherentes: reto/problema según contexto, enunciado, solución, revisión, muestra, ejecutar y repasar.

Ejemplos:

| Evitar | Preferir |
|---|---|
| Algo salió mal | No se pudo guardar. Tu borrador local se conserva. (solo si se comprobó) |
| ¡Aceptado! | Muestras disponibles superadas |
| Eres malo en recursividad | Conviene reforzar el caso base: se observó en estos intentos |
| Error 500 | El servicio no pudo completar la petición. Reintentar |
| 100 % dominado | Consolidación observada en los repasos registrados |

No prometer recuperación, privacidad, ausencia de costes o resultados que la implementación no garantice.

## 23. Rendimiento percibido y resiliencia

Priorizar acceso al catálogo y editor. Cargar módulos pesados de forma diferida cuando aporte valor y evitar montar editores ocultos innecesariamente. No ejecutar peticiones de IA en cada compilación o pulsación. Mantener tamaños previsibles durante carga y evitar saltos de layout.

La interfaz debe seguir permitiendo leer, editar y guardar según capacidades reales cuando fallen servicios externos. Preservar borradores ante errores, indicar estado offline si se detecta y no mostrar éxito de guardado hasta confirmación. Medir antes de optimizar. Como objetivos orientativos de experiencia web, evaluar LCP <= 2.5 s, INP <= 200 ms y CLS <= 0.1 cuando sean pertinentes, distinguiendo métricas de laboratorio de campo.

## 24. Antipatrones de diseño

Evitar:

- Gradientes decorativos generalizados, glassmorphism y brillos sin propósito.
- Tarjetas dentro de tarjetas y bordes para cada grupo de texto.
- Hero sections enormes en pantallas operativas.
- Exceso de badges, iconos, sombras y esquinas redondeadas.
- Tipografía monoespaciada para párrafos de lectura.
- Texto secundario demasiado tenue y controles sin foco.
- Métricas ficticias, gráficos decorativos y gamificación punitiva.
- Uso de IA como respuesta automática a cualquier error.
- Rediseños que eliminan funcionalidades o cambian contratos sin justificación.
- Componentes duplicados y valores de CSS aislados que rompen el sistema.

Estas restricciones no prohíben una solución visual justificada; exigen que contribuya a la tarea y respete la identidad.

## 25. Evolución del sistema visual

Antes de cambiar una pantalla, identifica la tarea y su fricción. Conserva la
prioridad del cuaderno: modo Operate para escribir y ejecutar, Read para el
enunciado y las explicaciones. Reutiliza componentes y tokens de la aplicación.

Comprueba la interfaz con estados, temas y anchos equivalentes antes y después.
Revisa manualmente teclado, foco, contraste y recuperación: una captura no
sustituye la interacción. Para reproducir las comprobaciones, consulta la
[guía de verificación](docs/verificacion.md).

## 26. Verificación visual y Definition of Done

Probar temas claro y oscuro y anchos representativos de 360, 768, 1024, 1440 y 1920 px, además del reflow y zoom cuando corresponda. Los anchos son ejemplos de prueba, no breakpoints obligatorios.

Antes de dar por terminado un cambio:

- [ ] Respeta la tarea dominante y el modo Operate/Read.
- [ ] Reutiliza tokens y componentes o justifica nuevas variantes.
- [ ] Contempla carga, vacío, error y recuperación pertinentes.
- [ ] Conserva borradores, contexto y resultados vinculados a su revisión.
- [ ] Funciona con teclado y mantiene foco visible.
- [ ] Se ha comprobado contraste y legibilidad en ambos temas.
- [ ] Se ha probado responsive sin pérdida de acciones esenciales.
- [ ] No revela pistas ni confunde pruebas locales con aceptación oficial.
- [ ] Los datos visualizados proceden de fuentes reales.
- [ ] Se han ejecutado pruebas pertinentes y revisado capturas reales cuando el entorno lo permite.
- [ ] Se documentan limitaciones y no se inventan resultados de auditoría.

Para cambios visuales significativos, guardar capturas antes/después en la ubicación de evidencias que determine el proyecto. Usar datos de prueba identificados, sin secretos ni información personal. Las pruebas automáticas de accesibilidad complementan, no sustituyen, la revisión manual.

## 27. Gobierno del sistema de diseño

Mantener DESIGN.md vivo. Las decisiones nuevas deben incluir problema que resuelven, alternativa considerada y efecto sobre componentes existentes. Actualizar tokens en styles.css y documentación de forma coordinada; evitar dos fuentes contradictorias de valores implementados.

Prioridad ante conflictos: preservar seguridad y datos, respetar requisitos funcionales, garantizar accesibilidad, mantener coherencia visual y finalmente optimizar preferencias estéticas. No introducir una funcionalidad futura solamente porque figure como propuesta en este documento.
