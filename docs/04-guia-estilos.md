# 4. Guía de estilos e identidad visual

## Identidad y logo

Algora se presenta como una herramienta profesional de estudio, no como una landing page comercial. La personalidad es: **técnica, serena, precisa, cercana y educativa**.

La marca utiliza el símbolo oficial de programación, progresión y logro de Algora, disponible como recurso SVG en `frontend/public/algora.svg`. Se debe usar el recurso SVG oficial del proyecto cuando esté disponible; no reconstruirlo mediante emojis o iconos genéricos. Mantener proporciones, espacio libre y contraste. El símbolo puede sustituir al nombre en navegación compacta, proporcionando siempre un nombre accesible cuando actúe como enlace.

El logotipo se muestra en la cabecera de la aplicación y en el README principal (`frontend/public/algora.svg`, ancho 112 px en la cabecera del README).

## Direcciones artísticas (modos de diseño)

| Modo | Uso predominante | Prioridad |
|---|---|---|
| Operate | Navegación, catálogo, editor, pruebas, tutor y controles | Densidad funcional, alineación, feedback inmediato, estados claros, uso por teclado |
| Read | Enunciado, explicaciones y material didáctico | Longitud de línea, interlineado, jerarquía editorial, separación entre conceptos y ejemplos |
| Convivencia | Espacio de resolución que combina ambos | Los controles no compiten con la lectura; el contenido largo no desplaza las acciones principales |

## Sistema cromático (colores reales)

La fuente de tokens implementados es `frontend/src/styles.css`. Los valores de esta guía se contrastan con dicha fuente; no son sustituciones automáticas de tokens existentes.

### Colores base (claro / oscuro)

| Rol semántico | Claro | Oscuro |
|---|---|---|
| Fondo | `#f3f5fa` | `#11182a` |
| Superficie | `#ffffff` | `#192338` |
| Texto principal | `#172343` | `#eff3ff` |
| Texto secundario | `#52617b` | `#b0bfdb` |
| Acción principal | `#2852bd` | `#a9bdff` |
| Foco | `#426ff1` | `#adc1ff` |

### Extensiones propuestas (validar en contexto)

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
| Tutor / acento secundario | `#6650b5` | `#c6b6ff` |

### Reglas de uso del color

- Usar tokens semánticos, no colores literales dispersos en componentes. Mapearlos a los nombres existentes antes de crear otros nuevos.
- Convención orientativa: `--color-bg`, `--color-surface`, `--color-text`, `--color-text-muted`, `--color-action`, `--color-on-action`, `--color-focus`, `--color-border`, `--color-success`, `--color-warning`, `--color-danger`.
- El azul identifica acciones primarias; verde, advertencia y error representan estados, no decoración.
- El color del tutor puede diferenciar su área sin teñir toda la interfaz.
- **Nunca utilizar el color como único indicador.**
- Validar contraste en cada combinación real, incluidos hover, selección, gráficos y foco. No asumir que cualquier combinación de la tabla cumple accesibilidad.

## Tipografía

### Familias

| Uso | Familia |
|---|---|
| Navegación y lectura | Manrope Variable |
| Código, IDs y medidas | JetBrains Mono Variable |

Servir las fuentes localmente. Mantener fallbacks adecuados y permitir el zoom del navegador.

### Escala de tamaños

| Uso | Tamaño | Interlineado | Peso orientativo |
|---|---|---|---|
| Título de página | 28–32 px | 1.2 | 700 |
| Título de sección | 20–24 px | 1.3 | 650–700 |
| Título de panel | 16–18 px | 1.4 | 600–700 |
| Lectura de enunciado | 16 px | 1.65 | 400–500 |
| Interfaz general | 14–15 px | 1.5 | 400–600 |
| Etiqueta secundaria | 12–13 px | 1.45 | 500 |
| Código | 14 px configurable | 1.6 | 400 |

Procurar líneas de lectura de 55–80 caracteres cuando el ancho lo permita. Evitar texto excesivamente pequeño, mayúsculas prolongadas y pesos fuertes en todos los elementos. Usar cifras tabulares o monoespaciadas para magnitudes comparables; mantener unidades y significado visibles. Los encabezados deben seguir una jerarquía semántica real (`h1 → h2 → h3`).

## Tokens del sistema de diseño

### Colores (CSS custom properties orientativas)

```
--color-bg           fondo de página
--color-surface      tarjetas, paneles
--color-surface-elevated modales, desplegables
--color-text         texto principal
--color-text-muted   texto secundario
--color-text-inverted texto sobre fondos de marca
--color-action       acción primaria
--color-action-hover estado hover de acción primaria
--color-action-muted variante suave de acción
--color-on-action    texto sobre acción principal
--color-focus        anillo de foco
--color-border       borde estándar
--color-border-strong borde con más contraste
--color-success      confirmación
--color-warning      alerta
--color-danger       error, destructivo
--color-tutor        acento secundario del tutor
```

### Espaciado

Escala en píxeles: 4, 8, 12, 16, 20, 24, 32, 40 y 48 px.
- 4–8 px para relaciones estrechas.
- 12–16 px dentro de grupos.
- 24–32 px entre secciones.

### Radios

- 4 px para elementos pequeños.
- 8 px para controles y paneles compactos.
- 12 px para superficies mayores.
- Reservar píldoras para estados o etiquetas que realmente lo necesiten. No redondear indiscriminadamente todas las superficies.

### Sombras

Diferenciar superficies mediante fondo, borde y espacio antes de usar sombras. Reservar elevación para elementos flotantes (menús, popovers, diálogos). Jerarquía de capas: contenido, elementos sticky, menús, diálogos y notificaciones.

## Componentes

Reutilizar componentes existentes antes de crear variantes. Cada componente interactivo debe contemplar reposo, hover, `focus-visible`, activo, seleccionado, deshabilitado y carga cuando proceda.

| Componente | Contrato |
|---|---|
| Botón primario | Una acción dominante por grupo funcional; etiqueta verbal clara |
| Botón secundario | Acciones complementarias sin competir con la principal |
| Botón de icono | Nombre accesible; tooltip complementario, no único nombre |
| Campo de texto | Etiqueta persistente, ayuda y error asociado |
| Select | Valor actual visible, navegación por teclado |
| Pestañas | Selección visible, semántica y control de teclado correctos |
| Badge | Estado o categoría breve; no simular un botón |
| Tabla / lista | Filas legibles, encabezados, orden y filtros comprensibles |
| Tooltip | Información breve no esencial para completar una tarea |
| Diálogo | Foco gestionado, cierre previsible, acción y consecuencias claras |
| Toast | Confirmaciones breves; errores persistentes también junto al origen |
| Skeleton | Mantener dimensiones previsibles sin simular datos reales |
| Separador | Ajuste por puntero y teclado; límites y valor accesible |

Alturas orientativas: 36–40 px para controles compactos de escritorio y 44 px cuando sea práctico para interacción táctil. Evitar acciones pequeñas y próximas sin espacio suficiente. No ocultar operaciones críticas únicamente tras `hover`.

## Iconografía e ilustraciones

- Utilizar la biblioteca de iconos ya presente; mantener tamaño, grosor y alineación consistentes.
- Tamaños orientativos: 16 px en controles densos, 20 px en navegación y 24 px en acciones destacadas.
- No combinar bibliotecas sin necesidad.
- Los iconos decorativos se ocultan a tecnologías de asistencia.
- Los iconos de estado se acompañan de texto o etiqueta.
- La ilustración SVG del espacio de trabajo en Inicio es decorativa; no debe transmitir información necesaria ni penalizar la carga.

## Diseño responsive

Diseño fluido basado en grid y flex, con `min-width: 0` en paneles que contienen código o texto largo. Evitar desbordamientos horizontales de página; permitir desplazamiento localizado de código, tablas o salidas cuando sea necesario.

### Puntos de adaptación propuestos

| Rango | Denominación | Comportamiento |
|---|---|---|
| Menos de 768 px | Compacto (móvil) | Pestañas para recorrer paneles; acciones esenciales, borrador, resultados y contexto al alternarlas |
| 768–1199 px | Intermedio (tablet) | Compactar navegación y permitir alternar paneles secundarios; no comprimir el editor hasta hacerlo inútil |
| Desde 1200 px | Escritorio | Navegación estable, enunciado a la izquierda; editor, pruebas y tutor en columna de trabajo |

Los separadores admiten arrastre y flechas, nombres accesibles, límites razonables y foco visible. Guardar dimensiones por contexto y reajustarlas cuando cambie el viewport; incluir restablecimiento. No impedir que se use el espacio de trabajo mediante teclado.

## Temas

Tema claro y oscuro, accesibles desde los ajustes. Cambiar tema y tamaño de fuente, recargar y conservar las preferencias. El tema de CodeMirror debe ser coherente con la aplicación.

## Accesibilidad

Objetivo de diseño: **WCAG 2.2 AA**, sujeto a verificación real. No declarar conformidad sin auditoría.

- Contraste mínimo de 4,5:1 para texto normal y 3:1 para texto grande; comprobar contraste no textual de controles y estados cuando corresponda.
- Foco visible y no oculto por barras sticky o diálogos. No eliminar `outline` sin alternativa equivalente.
- Operación mediante teclado, incluidos separadores, pestañas, menús y acciones principales.
- Etiquetas accesibles, encabezados semánticos y landmarks; no reemplazar controles nativos sin necesidad.
- Objetivo táctil de 44 px cuando sea viable; verificar el mínimo aplicable de WCAG 2.2 y sus excepciones.
- Reflow a 320 CSS px y zoom de texto al 200 %, considerando las excepciones aplicables a contenido que requiere dos dimensiones (como ciertos editores o tablas).
- Errores asociados a controles, estados anunciados con moderación y alternativas a señales exclusivamente visuales.
- Gestionar foco al abrir/cerrar diálogos y evitar trampas de teclado.
- Comprobar en CodeMirror el nombre accesible, el foco, la búsqueda y la salida del editor mediante teclado.

Referencias de verificación: https://www.w3.org/TR/WCAG22/ y https://www.w3.org/WAI/ARIA/apg/.

## Antipatrones de diseño

Evitar:

- Gradientes decorativos generalizados, glassmorphism y brillos sin propósito.
- Tarjetas dentro de tarjetas y bordes para cada grupo de texto.
- Hero sections enormes en pantallas operativas.
- Exceso de badges, iconos, sombras y esquinas redondeadas.
- Tipografía monoespaciada para párrafos de lectura.
- Texto secundario demasiado tenue y controles sin foco.
- Métricas ficticias, gráficos decorativos y gamificación punitiva.
- Uso de IA como respuesta automática a cualquier error.
- Rediseños que eliminen funcionalidades o cambien contratos sin justificación.
- Componentes duplicados y valores de CSS aislados que rompan el sistema.

## Navegación

[Anterior: 03-instalacion.md](03-instalacion.md) | [Índice: docs/README.md](README.md) | [Siguiente: 05-diseno.md](05-diseno.md)
