package es.retolab;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Núcleo puro del ranking híbrido en sombra (R-609, política {@code hibrido-v2}).
 * Sin base de datos, sin reloj y sin aleatoriedad: recibe candidatos ya
 * elegibles (el mismo universo que {@code recomendaciones-v2} de R-507) con
 * sus factores ya calculados por el servicio sombra y devuelve, por familia,
 * el orden híbrido con el desglose de cada factor. No decide qué se sugiere
 * en el dashboard: es una comparación en sombra contra v2.
 *
 * <p><b>Pesos (hipótesis versionada, sin calibrar).</b> Los de la propuesta
 * experimental de ROADMAP §8.2: necesidad 0.35, adecuación 0.25, repaso 0.20,
 * novedad 0.10 y objetivo 0.10. No están calibrados con datos; cambiarlos
 * exige una política nueva. El score renormaliza solo sobre los factores
 * presentes: {@code score = Σ(w·f) / Σ(w)} sobre los presentes. Un factor
 * ausente (valor {@code null}) no cuenta ni aporta numerador ni denominador;
 * un cero observado sí cuenta con su peso. Son estados distintos en el
 * cálculo y en el payload ({@code present} y {@code value: null}).
 *
 * <p><b>Semántica exacta de cada factor y cuándo es AUSENTE</b> (el cálculo
 * desde las señales vive en {@code HybridShadow}; aquí quedan los mapeos
 * puros reutilizables y la regla de presencia):
 * <ul>
 *   <li>{@code necesidad} = 1 − maestría BKT ({@code bkt-v1}) del concepto
 *       primario. AUSENTE si ese concepto no tiene observaciones elegibles
 *       BKT (solo {@code INCLUDED} resueltas): jamás un 0 maquillado.</li>
 *   <li>{@code adecuacion} = cercanía de la esperanza Elo ({@code elo-v1})
 *       frente a la dificultad anclada por nivel revisado del reto a la
 *       banda hipótesis 0.60–0.80 ({@link #bandCloseness}). AUSENTE sin
 *       ancla (sin nivel revisado vigente 1–5 del que derivar D).</li>
 *   <li>{@code repaso} = urgencia ({@link #reviewUrgency}) de la fecha
 *       vigente {@code study.review_at} o, solo en su ausencia, de la
 *       propuesta FSRS en sombra. AUSENTE sin propuesta FSRS ni fecha vigente.</li>
 *   <li>{@code novedad} = {@link #novelty}: sin trabajo reciente en la
 *       ventana de actividad de 60 días de R-507 (1 sin ejecuciones en la
 *       ventana; 0 si la última es de hoy; lineal entre medias).</li>
 *   <li>{@code objetivo} = 1 si el concepto primario está entre los
 *       conceptos objetivo de preferencias; 0 en caso contrario (cero
 *       observado: hay preferencias declaradas contra las que medir).</li>
 * </ul>
 *
 * <p><b>Sin ningún factor presente</b> no hay score inventado: el candidato
 * queda en la ruta base con {@code personalizacion= AUSENTE},
 * {@code score=null} y {@code availableWeight=0}, y se ordena tras los
 * candidatos con score siguiendo el orden base (el de v2 dentro de la
 * familia, {@code baseOrder}) y, en último término, el id. En el servicio,
 * novedad y objetivo son observables directos, así que la ruta base completa
 * por candidato solo se alcanza si el llamante no aporta ningún factor.
 *
 * <p><b>Diversidad.</b> Dentro de cada familia se ordena por score
 * descendente (los sin score al final, en orden base), desempate por
 * {@code baseOrder} (orden de v2) y por id; después se difieren los retos
 * cuyo concepto primario ya apareció, conservando ese orden: no aparecen dos
 * retos del mismo concepto seguidos si hay una alternativa de otro concepto.
 * La comparación de diversidad usa la identidad canónica
 * ({@code Taxonomy.conceptIdentity}: «bucles» ≡ «Bucles»; un desconocido
 * conserva su texto normalizado como identidad propia), nunca texto crudo.
 * Las categorías (REVIEW/REINFORCE/NEXT) nunca se mezclan: {@link #rankFamily}
 * rechaza familias mezcladas y {@link #rankAll} las concatena en el orden
 * REVIEW &gt; REINFORCE &gt; NEXT de v2. El híbrido solo reordena dentro de
 * cada categoría.
 *
 * <p><b>Factor de grafo diferido.</b> {@link #DEFERRED_GRAPH_FACTOR}
 * ({@code grafo_prerrequisitos}, preparación de prerrequisitos de R-506)
 * queda fuera de {@code hibrido-v1} por decisión de alcance, aunque el
 * código del grafo ya está en esta base. No se le asigna peso ni se
 * renormaliza contra él: es un hueco declarado, no un 0.
 */
final class Hybrid {
    static final String VERSION = "hibrido-v2";
    static final String PERSONALIZACION_PRESENTE = "PRESENTE";
    static final String PERSONALIZACION_AUSENTE = "AUSENTE";
    static final String FAMILY_REVIEW = "REVIEW";
    static final String FAMILY_REINFORCE = "REINFORCE";
    static final String FAMILY_NEXT = "NEXT";
    static final List<String> FAMILY_ORDER = List.of(FAMILY_REVIEW, FAMILY_REINFORCE, FAMILY_NEXT);

    // Propuesta experimental de ROADMAP §8.2, versionada como hipótesis (sin calibrar).
    static final double WEIGHT_NECESIDAD = 0.35;
    static final double WEIGHT_ADECUACION = 0.25;
    static final double WEIGHT_REPASO = 0.20;
    static final double WEIGHT_NOVEDAD = 0.10;
    static final double WEIGHT_OBJETIVO = 0.10;

    /** Factor diferido por la base apilada (R-506 no está en esta cadena): sin peso en hibrido-v1. */
    static final String GRAPH_FACTOR = "grafo_prerrequisitos";
    static final double WEIGHT_GRAPH = 0.10;

    /** Horizonte en días del mapeo de urgencia de repaso (hipótesis hibrido-v1). */
    static final long REVIEW_URGENCY_HORIZON_DAYS = 90L;
    /** Ventana de trabajo reciente coherente con R-507 (actividad de 60 días). */
    static final long NOVELTY_WINDOW_DAYS = 60L;

    private Hybrid() {
    }

    /** Un factor ya calculado: {@code null} = AUSENTE; presente ⇒ finito en [0,1]. */
    record FactorContribution(String name, Double value, double weight, boolean present) {}

    /**
     * Candidato ya elegible con sus cinco factores (cada uno presente en
     * [0,1] o ausente como {@code null}). {@code baseOrder} es el puesto que
     * el orden de {@code recomendaciones-v2} le asigna dentro de su familia
     * (0 = el que v2 elegiría): es el desempate estable y el orden de la
     * ruta base, no un factor más.
     */
    record Candidate(int problemId, String title, String family, String primaryConcept, int baseOrder,
                     Double necesidad, Double adecuacion, Double repaso, Double novedad, Double objetivo,
                     Double graph, boolean includeGraph) {
        Candidate(int problemId, String title, String family, String primaryConcept, int baseOrder,
                  Double necesidad, Double adecuacion, Double repaso, Double novedad, Double objetivo) {
            this(problemId, title, family, primaryConcept, baseOrder, necesidad, adecuacion, repaso, novedad,
                    objetivo, null, false);
        }

        Candidate {
            if (family == null || !FAMILY_ORDER.contains(family)) {
                throw new IllegalArgumentException("Familia híbrida no válida: " + family);
            }
            if (primaryConcept == null || primaryConcept.isBlank()) {
                throw new IllegalArgumentException("El candidato híbrido exige un concepto primario.");
            }
            if (baseOrder < 0) {
                throw new IllegalArgumentException("El orden base híbrido no puede ser negativo.");
            }
            checkFactor("necesidad", necesidad);
            checkFactor("adecuacion", adecuacion);
            checkFactor("repaso", repaso);
            checkFactor("novedad", novedad);
            checkFactor("objetivo", objetivo);
            checkFactor(GRAPH_FACTOR, graph);
        }

        private static void checkFactor(String name, Double value) {
            if (value != null && (!Double.isFinite(value) || value < 0.0 || value > 1.0)) {
                throw new IllegalArgumentException(
                        "Factor híbrido «" + name + "» no válido: presente debe ser finito y estar en [0,1] (ausente = null).");
            }
        }
    }

    /**
     * Candidato puntuado: desglose por factor en orden canónico, score
     * renormalizado (nulo en la ruta base), denominador de pesos disponibles
     * y marca de personalización ({@code PRESENTE}/{@code AUSENTE}).
     */
    record ScoredCandidate(int problemId, String title, String family, String primaryConcept, int baseOrder,
                           Double score, double availableWeight, String personalizacion,
                           List<FactorContribution> factors) {
        ScoredCandidate {
            factors = List.copyOf(factors);
        }
    }

    /** Puntúa un candidato renormalizando solo sobre sus factores presentes. */
    static ScoredCandidate score(Candidate candidate) {
        var factors = new ArrayList<>(List.of(
                new FactorContribution("necesidad", candidate.necesidad(), WEIGHT_NECESIDAD, candidate.necesidad() != null),
                new FactorContribution("adecuacion", candidate.adecuacion(), WEIGHT_ADECUACION, candidate.adecuacion() != null),
                new FactorContribution("repaso", candidate.repaso(), WEIGHT_REPASO, candidate.repaso() != null),
                new FactorContribution("novedad", candidate.novedad(), WEIGHT_NOVEDAD, candidate.novedad() != null),
                new FactorContribution("objetivo", candidate.objetivo(), WEIGHT_OBJETIVO, candidate.objetivo() != null)));
        if (candidate.includeGraph()) {
            factors.add(new FactorContribution(GRAPH_FACTOR, candidate.graph(), WEIGHT_GRAPH, candidate.graph() != null));
        }
        double numerator = 0.0;
        double denominator = 0.0;
        for (FactorContribution factor : factors) {
            if (factor.present()) {
                numerator += factor.weight() * factor.value();
                denominator += factor.weight();
            }
        }
        if (denominator == 0.0) {
            return new ScoredCandidate(candidate.problemId(), candidate.title(), candidate.family(),
                    candidate.primaryConcept(), candidate.baseOrder(), null, 0.0,
                    PERSONALIZACION_AUSENTE, factors);
        }
        return new ScoredCandidate(candidate.problemId(), candidate.title(), candidate.family(),
                candidate.primaryConcept(), candidate.baseOrder(), numerator / denominator, denominator,
                PERSONALIZACION_PRESENTE, factors);
    }

    /**
     * Ordena una sola familia: score descendente (sin score al final), orden
     * base de v2 y id como desempates; después difiere los conceptos primarios
     * repetidos tras las alternativas de otros conceptos. Mezclar familias o
     * repetir un reto en la entrada se rechaza.
     */
    static List<ScoredCandidate> rankFamily(List<Candidate> candidates) {
        if (candidates == null) {
            throw new IllegalArgumentException("El ranking híbrido exige candidatos.");
        }
        String family = null;
        Set<Integer> seenIds = new HashSet<>();
        var scored = new ArrayList<ScoredCandidate>(candidates.size());
        for (Candidate candidate : candidates) {
            if (candidate == null) {
                throw new IllegalArgumentException("El ranking híbrido no admite candidatos nulos.");
            }
            if (family == null) {
                family = candidate.family();
            } else if (!family.equals(candidate.family())) {
                throw new IllegalArgumentException(
                        "El ranking híbrido no mezcla categorías: " + family + " con " + candidate.family());
            }
            if (!seenIds.add(candidate.problemId())) {
                throw new IllegalArgumentException("Reto repetido en la familia híbrida: " + candidate.problemId());
            }
            scored.add(score(candidate));
        }
        Comparator<ScoredCandidate> byScoreDescNullsLast = Comparator.comparing(ScoredCandidate::score,
                Comparator.nullsLast(Comparator.reverseOrder()));
        scored.sort(Comparator
                .comparing((ScoredCandidate scoredCandidate) -> scoredCandidate.score() == null)
                .thenComparing(byScoreDescNullsLast)
                .thenComparingInt(ScoredCandidate::baseOrder)
                .thenComparingInt(ScoredCandidate::problemId));
        var diversified = new ArrayList<ScoredCandidate>(scored.size());
        var deferred = new ArrayList<ScoredCandidate>();
        Set<String> seenConcepts = new HashSet<>();
        for (ScoredCandidate candidate : scored) {
            if (seenConcepts.add(Taxonomy.INSTANCE.conceptIdentity(candidate.primaryConcept()))) {
                diversified.add(candidate);
            } else {
                deferred.add(candidate);
            }
        }
        diversified.addAll(deferred);
        return List.copyOf(diversified);
    }

    /** Rankea todas las familias presentes concatenándolas en REVIEW &gt; REINFORCE &gt; NEXT. */
    static List<ScoredCandidate> rankAll(List<Candidate> candidates) {
        if (candidates == null) {
            throw new IllegalArgumentException("El ranking híbrido exige candidatos.");
        }
        Map<String, List<Candidate>> byFamily = new LinkedHashMap<>();
        for (String family : FAMILY_ORDER) {
            byFamily.put(family, new ArrayList<>());
        }
        for (Candidate candidate : candidates) {
            byFamily.get(candidate.family()).add(candidate);
        }
        var ranked = new ArrayList<ScoredCandidate>();
        for (String family : FAMILY_ORDER) {
            ranked.addAll(rankFamily(byFamily.get(family)));
        }
        return List.copyOf(ranked);
    }

    /**
     * Cercanía de la esperanza Elo a la banda hipótesis 0.60–0.80
     * ({@code elo-v1}, no calibración): 1 dentro de la banda (inclusive),
     * 0 en los extremos 0 y 1, y lineal entre medias (bajo la banda:
     * {@code 1 − (0.60−E)/0.60}; sobre la banda: {@code 1 − (E−0.80)/0.20}).
     */
    static double bandCloseness(double expected) {
        if (!Double.isFinite(expected) || expected < 0.0 || expected > 1.0) {
            throw new IllegalArgumentException("Esperanza Elo no válida para adecuación: debe ser finita y estar en [0,1].");
        }
        if (expected >= Elo.BAND_MIN && expected <= Elo.BAND_MAX) {
            return 1.0;
        }
        if (expected < Elo.BAND_MIN) {
            return 1.0 - (Elo.BAND_MIN - expected) / Elo.BAND_MIN;
        }
        return 1.0 - (expected - Elo.BAND_MAX) / (1.0 - Elo.BAND_MAX);
    }

    /**
     * Urgencia de repaso desde una fecha efectiva (vigente o propuesta FSRS):
     * 1 si está vencida o es hoy; {@code 1 − días/90} si vence en el futuro,
     * con suelo 0 a partir de 90 días. Es el mismo mapeo para ambas fuentes:
     * por candidato solo alimenta el factor la fecha elegida (vigente primero).
     */
    static double reviewUrgency(LocalDate today, LocalDate effectiveDue) {
        if (today == null || effectiveDue == null) {
            throw new IllegalArgumentException("La urgencia de repaso exige hoy y una fecha efectiva.");
        }
        long daysUntilDue = ChronoUnit.DAYS.between(today, effectiveDue);
        if (daysUntilDue <= 0L) {
            return 1.0;
        }
        return Math.max(0.0, 1.0 - (double) daysUntilDue / (double) REVIEW_URGENCY_HORIZON_DAYS);
    }

    /**
     * Novedad desde la última actividad conocida en la ventana de R-507:
     * sin actividad en la ventana (o antes de ella) = 1; actividad de hoy = 0;
     * lineal {@code díasDesdeLaÚltima/60} entre medias. Una actividad en el
     * futuro (reloj entre fuentes) se acota a 0, nunca fuera de [0,1].
     */
    static double novelty(OffsetDateTime lastActivityAt, LocalDate today) {
        if (today == null) {
            throw new IllegalArgumentException("La novedad híbrida exige una fecha de hoy.");
        }
        if (lastActivityAt == null) {
            return 1.0;
        }
        LocalDate lastDate = lastActivityAt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        long daysSince = ChronoUnit.DAYS.between(lastDate, today);
        if (daysSince <= 0L) {
            return 0.0;
        }
        return Math.min(1.0, (double) daysSince / (double) NOVELTY_WINDOW_DAYS);
    }
}
