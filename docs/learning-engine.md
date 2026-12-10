# Motor de aprendizaje adaptativo

Diseño de experimentos locales para F-013–015. Los incrementos, estados y
dependencias están en el [roadmap](../ROADMAP.md#secuencia-de-pr-del-motor-adaptativo).

## Evidencias y reconstrucción

`Learning` combina sesiones con ejecuciones `DONE` sobre el mismo código y
lenguaje. El acierto actual exige al menos un `MATCH` público o validado; el
resultado oficial declarado, el tutor y las observaciones de formato siguen
siendo señales separadas. Las clasificaciones vigentes se obtienen de `Catalog`
y pueden cambiar. El progreso actual usa 60 días; las observaciones, 30.
`/dashboard`, `/sessions` y `/workspace/preferences` alimentan Inicio, Progreso
y Plan. Las fechas vigentes de repaso se guardan en `study.review_at` en lugar
de inferirse del calendario. La copia v2 ya conserva sesiones, revisiones,
ejecuciones, casos y declaraciones, pero no la asociación sesión–ejecución ni
la versión histórica de la clasificación que se utilizó al evaluar un intento.

R-107 es la puerta de integridad del plan y R-503 la de cronología. En una
base sintética PostgreSQL 17 con Flyway V1–V6, dos retos revisados con práctica
autónoma elegible hace 5 y 4 días y un repaso elegible del primero hace 10 días
produjeron `Consolidación observada` en `GET /api/v1/dashboard`. F-014 exige
`Aplicación autónoma` en esa secuencia. El resultado reproduce el defecto
descrito en el [contrato actual](arquitectura.md#seguimiento-y-datos).

Para R-601, la sesión cerrada es la unidad de captura. Conservar su UUID,
inicio y cierre, revisión exacta y lenguaje, referencias de ejecuciones/casos,
clasificación revisada congelada con fuente, versión y concepto evaluado,
reflexión y autonomía declarada por referencia a la sesión. Registrar ayuda
conocida sin inferir autonomía por ausencia de consultas. Separar hechos de
decisiones de inclusión; versionar la política y usar orden de cierre UTC con
desempate por UUID. Para consolidación, un repaso requiere inicio posterior al
cierre de una práctica elegible del mismo reto; un empate no prueba
posterioridad.

R-505 expone las pruebas que sustentan el cálculo vigente con
`GET /api/v1/dashboard/evidence/{problemId}` y la versión `pedagogia-v1`.
La proyección vincula una sesión a una ejecución y caso que cumplen
la política actual, y muestra la clasificación revisada **vigente** con
una huella de su contenido. `evaluatedAt` fecha el cálculo. Una asociación
reproducida en lectura no es una captura histórica y no alimenta los
experimentos. La futura captura de R-601 guardará lo que se conocía al
cerrar una sesión, sin rellenar a posteriori esa información.

No usar intentos antiguos como observaciones si falta esa atribución. No
convertir compilación, ejecución fallida, infraestructura, pruebas sin oráculo,
veredicto manual aislado ni una clasificación provisional en observaciones
binarias. Diferenciar resolución autónoma, asistida, solución revelada,
repaso y evidencia insuficiente. No acreditar etiquetas secundarias ni
atribuir automáticamente una discrepancia a un algoritmo. Exigir un concepto
primario revisado y evidencia suficiente de aplicación antes de aceptar un
positivo; un negativo requiere evidencia explícita del planteamiento
incorrecto para ese concepto. La ausencia de señales atribuibles puede dejar
el modelo sin observaciones. No duplicar compilaciones ni reintentos de una
misma oportunidad.

Conservar los hechos capturados en PostgreSQL bajo el bloqueo de generación
vigente, preferiblemente junto con el cierre; las proyecciones son
reconstruibles y se versionan por política y modelo. Si se añaden hechos que
no se recuperan desde las tablas existentes, hacer una migración aditiva y
evolucionar conjuntamente el formato de copia, validación, restauración,
borrado y comprobación de destino vacío; v1/v2 siguen siendo legibles.
La adquisición de evidencia nueva no modifica fechas ni estados anteriores.
No se necesita un servicio adicional ni se transmite código a un proveedor.

## Referencias y decisiones por experimento

- **BKT clásico:** [Corbett y Anderson](https://doi.org/10.1007/BF01099821)
  rastrean reglas específicas de un tutor de programación; no validan
  inferencia a partir de entregas de juez. [pyBKT, artículo v2](https://arxiv.org/abs/2105.00385v2)
  y [licencia MIT](https://github.com/CAHLR/pyBKT/blob/master/LICENSE) son referencias,
  sin dependencia de Python. Con `p` previo, `a=P(resultado|sabe)` y
  `b=P(resultado|no sabe)`, actualizar con `q=pa/(pa+(1−p)b)`, seguido de
  `q+(1−q)T`. Para acierto, `(a,b)=(1−S,G)`; para fallo, `(S,1−G)`.
  La predicción previa al siguiente intento es `p(1−S)+(1−p)G`.
  Usar parámetros finitos y rechazar un resultado de probabilidad cero;
  no actualizar ante una observación no evaluable. Vector sintético
  `(L0,T,G,S)=(0,30;0,15;0,20;0,10)`: predicción `0,41`, siguiente estado
  `0,709756` con acierto y `0,193220` con fallo. Son valores de prueba,
  no parámetros calibrados.
- **Elo personal:** [Klinkenberg y cols.](https://doi.org/10.1016/j.compedu.2011.02.003)
  y [Pelánek](https://doi.org/10.1016/j.compedu.2016.03.017) describen
  adaptaciones educativas. Empezar con `E=1/(1+10^((D−R)/400))` y
  `R'=R+K(S−E)`, usando dificultades `D` fijas y calibrables por categorías
  revisadas. Actualizar solo la primera oportunidad elegible por reto; el
  repaso sirve para memoria. Sin observaciones cruzadas no se identifica
  dificultad poblacional. El volumen no es un ancla. La banda de éxito
  `0,60–0,80` es una hipótesis; mostrar soporte y declarar estimación
  insuficiente para retos sin clasificar.
- **FSRS:** candidato fijado para el ensayo: [FSRS-7 de `fsrs-rs` v7.0.0](https://github.com/open-spaced-repetition/fsrs-rs/releases/tag/v7.0.0),
  [BSD-3-Clause](https://github.com/open-spaced-repetition/fsrs-rs/blob/v7.0.0/LICENSE).
  Utiliza dos estabilidades (rápida y lenta), dificultad de memoria y
  [34 parámetros versionados](https://github.com/open-spaced-repetition/fsrs-rs/blob/v7.0.0/src/inference_v7.rs).
  Una implementación Java deberá contrastar recuperación, actualización e
  intervalo con resultados de esa etiqueta y conservar los avisos si adapta
  código. Cada elemento recuerda el planteamiento de un reto; la transferencia
  se observa en otro reto. Guardar calificación explícita Again/Hard/Good/Easy,
  fecha y zona aplicable; no derivarla de tiempo ni de muestras. Comparar carga
  y retención con el plan fijo, con `0,90` como objetivo provisional y sin
  deducir repasos pasados. Véase el [trabajo de origen](https://doi.org/10.1145/3534678.3539081).
- **Grafo:** [Kahn](https://doi.org/10.1145/368996.369025) para ordenación
  topológica en `O(V+E)` sin contar el orden de desempate. El marco de
  [Doignon y Falmagne](https://doi.org/10.1016/S0020-7373(85)80031-6)
  distingue relaciones de conocimiento de la estimación de un estudiante.
  `A → B` expresa que A prepara para B. Versionar aristas revisadas, distinguir
  requisito técnico y sugerencia pedagógica, probar ciclos y nodos aislados;
  lo desconocido no bloquea la elección.
- **Ranking híbrido:** priorizar repasos vencidos por categoría. Dentro de
  cada categoría calcular una media ponderada de factores conocidos,
  renormalizando por los pesos disponibles. Si no hay ninguno, usar la ruta
  base y declarar falta de personalización; distinguir factor ausente de
  cero observado. Justificar cada factor con datos, evitar doble cómputo y
  diversificar por concepto con desempate estable por ID. El
  [replay de Li y cols.](https://arxiv.org/abs/1003.0146v2) depende de
  decisiones registradas con selección aleatoria; el historial libre de
  Algora no permite ese contrafactual.

## Evaluación y activación

Ejecutar inicialmente en modo sombra, sin escribir en los indicadores de
aplicación autónoma, consolidación observada ni en las fechas actuales.
Guardar versión, parámetros y momento de corte; reconstruir por orden
cronológico desde datos sintéticos o evidencias elegibles. Las pruebas
generadas deben comprobar rangos, repetición, extremos y estabilidad, con
semilla fija; el simulador utiliza una base separada del cuaderno.

Medir Brier y log loss de predicciones emitidas antes de observar su
resultado; comparar contra tasas históricas estimadas solo en el tramo
anterior. Agrupar calibración solo si hay soporte y publicar recuentos.
Medir retención y carga de repaso frente al plan existente; para ranking,
diversidad, cobertura y aceptación. La mejora pedagógica requiere observar
recuperación o transferencia posterior; si no hay datos, el experimento es
no concluyente. La presentación sigue el [contrato visual](../DESIGN.md#17-progreso-y-aprendizaje):
estimaciones separadas del progreso observado, opción de desactivación,
alternativa textual para el grafo y respeto del modo sin pistas.
