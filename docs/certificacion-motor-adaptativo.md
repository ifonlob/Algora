# Certificación del motor adaptativo — paridad Brave → Tauri

> Alcance: equivalencia del motor adaptativo (BKT, Elo, FSRS e híbrido) y de la
> captura de oportunidades entre la instalación Brave anterior
> (`f791a5ae3ee61c97aa860207ee3cdce290b09e07`) y el candidato autónomo
> (`dc8d4018027de6e616a9652ef4f60dc7fac4f523`, PR #224). Evidencia privada
> reproducida en `~/.local/state/algora-cert-dc8d401/adaptive/` (fuera del repo:
> contiene trazas sintéticas, no datos personales). Verificación de IA, no
> auditoría humana externa ni certificación de eficacia pedagógica.

## Método

- PostgreSQL 17 real con Flyway V1–V23 (clústeres temporales aislados).
- Suite completa por SHA: **349 superadas + 1 omitida**
  (`HybridShadowTest.readOnlyModelBenchmark`, condicionada a
  `algora.benchmark=true`); cero fallos en ambos SHA.
- Dos ejecuciones diferenciales independientes de 22 etapas
  (emparejamiento, ID, IQ, AC observado, repetición, notificaciones de Native
  Messaging, aprendizaje asociado al juez, deduplicación, pausa, cancelación y
  rollback): las cuatro trazas coinciden byte a byte.
  SHA-256 de cada traza:
  `8900efb7e0e60b25c8809420a3f1e3af2af303cb2110038333b6f3019333c40a`.
- Las 11 tablas comprobadas de aprendizaje, sesiones y resultados se preservan;
  dos `WAKE_PENDING` por preparación repetida producen un único intento
  reclamable; confirmaciones simultáneas y replay generan un solo resultado
  oficial, vínculo, cierre y observación.
- Valores observados en el escenario: BKT 0,30 → 0,709756; Elo 1200 → 1202,909091.
  FSRS solo se actualiza con valoración explícita.
- Reproducción: `python3 -B run.py suite|diff|cold` y
  `python3 -B verify.py <dirs>` en el directorio privado citado.

## Hallazgo P2 preexistente (ambos SHA)

Tras un AC confirmado sin ejecución local, BKT y Elo registran una aplicación
(seguimiento `POSITIVE`, repaso a +2 días), pero el dashboard vuelve a recomendar
el mismo reto con el mensaje «Exploración inicial: aún no hay evidencias para
personalizar» (`Learning.java`, `HybridShadow.java`,
`AdaptiveDecisionApi.java`; reproducción `F8ColdTest`, `cold.json`).

- Es un defecto heredado, idéntico en la versión Brave y en la Tauri: no es una
  regresión de la migración.
- **Decisión conservadora:** no se modifica el algoritmo en esta migración. El
  P2 queda abierto y bloquea la certificación integral de la recomendación en
  ese caso concreto; la paridad de migración no lo declara correcto.

## Dictamen

- **GO local de paridad de migración** (mismo comportamiento antes y después,
  incluida la deduplicación y el aprendizaje asociado al juez).
- **NO-GO para certificar el caso «AC sin ejecución local»** hasta corregir el
  P2 o registrar una aceptación expresa del riesgo por la titular del proyecto.
- La candidata integrada posterior no toca `Learning`, `Bkt`, `Elo`, `Fsrs7`,
  `Hybrid` ni `LearningScreens.tsx` (diff vacío), por lo que esta evidencia de
  paridad sigue aplicando sin reejecución; la suite completa de la candidata
  se ejecuta en la certificación final.
