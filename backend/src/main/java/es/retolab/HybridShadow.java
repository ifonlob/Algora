package es.retolab;

import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

/**
 * Comparativa sombra del recomendador híbrido (R-609, política
 * {@code hibrido-v1}) contra las reglas vigentes
 * ({@code recomendaciones-v2}, R-507). La comparativa no persiste rankings,
 * anclas, snapshots ni fechas: los tres modelos replayan sobre la foto.
 *
 * <p><b>Foto única de datos.</b> Los pools por familia y las sugerencias v2
 * salen de la misma lectura repetible que el dashboard
 * ({@link Learning#hybridSnapshot}), con el mismo universo elegible y el
 * mismo orden base de v2 dentro de cada familia —salvo el pool `REVIEW`
 * híbrido, que la foto extiende con los elegibles sin fecha vigente y con
 * propuesta FSRS vencida o de hoy, ordenados por fecha efectiva y problema;
 * la sugerencia v2 de REVIEW sigue siendo la convencional—. El híbrido solo
 * reordena dentro de cada categoría (REVIEW antes que REINFORCE/NEXT, como en
 * v2); la sugerencia v2 de la familia se devuelve al lado del top híbrido
 * para comparar.
 *
 * <p><b>Qué dato alimenta cada factor y por qué no se solapan</b> (un mismo
 * dato no cuenta dos veces; cada factor usa una sola fuente por candidato):
 * <ul>
 *   <li>{@code necesidad} ← maestría BKT ({@code BktShadow}) del concepto
 *       primario: {@code 1 − mastery}. AUSENTE si el concepto no tiene
 *       observaciones elegibles BKT (conteo 0; la maestría inicial nunca se
 *       disfraza de evidencia). No interviene en ningún otro factor.</li>
 *   <li>{@code adecuacion} ← rating Elo global ({@code EloShadow}) frente a
 *       la dificultad anclada por nivel revisado vigente del reto
 *       ({@code Catalog.reviewedLevel} → {@code Elo.INITIAL_V1}), mapeada con
 *       {@link Hybrid#bandCloseness} a la banda hipótesis 0.60–0.80.
 *       AUSENTE sin nivel revisado vigente (sin ancla). Usar el nivel
 *       vigente —y no la fila histórica {@code elo_anchor}— es deliberado:
 *       la adecuación juzga el reto futuro, no el aplicado en su día; la
 *       maestría BKT por concepto y el rating Elo global son constructos
 *       distintos aunque deriven del mismo historial de resueltos.</li>
 *   <li>{@code repaso} ← una sola fecha por candidato: primero la vigente
 *       {@code study.review_at}; solo si falta, la propuesta FSRS
 *       ({@code FsrsShadow}) de ese problema. Mapeo
 *       {@link Hybrid#reviewUrgency}. AUSENTE sin ninguna de las dos. La
 *       fecha vigente manda porque es el calendario operativo; la propuesta
 *       en sombra solo rellena su ausencia en {@code hibrido-v2}.</li>
 *   <li>{@code novedad} ← última ejecución de la actividad de 60 días de
 *       R-507 para ese reto (o ninguna en la ventana), mapeada con
 *       {@link Hybrid#novelty}. No usa sesiones ni maestría: es actividad.</li>
 *   <li>{@code objetivo} ← preferencias: 1 si el primario está entre los
 *       conceptos objetivo declarados, 0 si no (cero observado).
 *       AUSENTE solo en el núcleo puro si el llamante no aporta preferencias;
 *       aquí las preferencias siempre existen (posiblemente vacías).</li>
 * </ul>
 *
 * <p><b>Reloj controlado.</b> {@code computedAt} entra por parámetro (la
 * respuesta lo declara); ningún {@code now()} escondido en el cálculo de
 * factores. Las lecturas de actividad de v2 (60/30 días) conservan sus
 * propias ventanas SQL vigentes, igual que el dashboard.
 *
 * <p><b>Grafo diferido.</b> El factor de preparación de prerrequisitos
 * ({@code grafo_prerrequisitos}, R-506) no está en {@code hibrido-v2} por
 * decisión de alcance, aunque el grafo ya está en esta base. Se declara en
 * {@code deferredFactors} y no renormaliza contra ningún peso fantasma.
 */
@Service
class HybridShadow {
    static final String MODE = "shadow";
    static final int MAX_PER_FAMILY = 200;
    private static final int MAX_SNAPSHOT_ATTEMPTS = 3;

    record Weights(double necesidad, double adecuacion, double repaso, double novedad, double objetivo, double grafoPrerrequisitos) {}

    static final Weights WEIGHTS = new Weights(Hybrid.WEIGHT_NECESIDAD, Hybrid.WEIGHT_ADECUACION,
            Hybrid.WEIGHT_REPASO, Hybrid.WEIGHT_NOVEDAD, Hybrid.WEIGHT_OBJETIVO, Hybrid.WEIGHT_GRAPH);

    record FamilyComparison(String family, List<Hybrid.ScoredCandidate> hybrid,
                            Learning.Suggestion v2Suggestion, int totalCandidates, boolean truncated, boolean coldStart) {
        FamilyComparison {
            hybrid = List.copyOf(hybrid);
        }
    }

    record ShadowReport(String mode, boolean calibrated, String policyVersion, Weights weights,
                        List<String> deferredFactors, List<FamilyComparison> families,
                        OffsetDateTime computedAt) {
        ShadowReport {
            deferredFactors = List.copyOf(deferredFactors);
            families = List.copyOf(families);
        }
    }

    record DashboardSnapshot(Learning.Workspace workspace, Learning.Dashboard baseline, ShadowReport report,
                             long closedSessions, long choices) {}

    private final Db db;
    private final Learning learning;
    private final Catalog catalog;
    private final BktShadow bktShadow;
    private final EloShadow eloShadow;
    // Residual solo por compatibilidad de cableado: no se lee. La única
    // fuente FSRS del ranking es el mapa de la foto (HybridSnapshot.fsrsByProblem).
    private final FsrsShadow fsrsShadow;
    private final PrerequisiteGraph graph;

    HybridShadow(Db db, Learning learning, Catalog catalog, BktShadow bktShadow, EloShadow eloShadow, FsrsShadow fsrsShadow,
                 PrerequisiteGraph graph) {
        this.db = db;
        this.learning = learning;
        this.catalog = catalog;
        this.bktShadow = bktShadow;
        this.eloShadow = eloShadow;
        this.fsrsShadow = fsrsShadow;
        this.graph = graph;
    }

    /**
     * Compara, sobre la misma foto, el ranking híbrido (factores explicados
     * por candidato) con la elección de {@code recomendaciones-v2} por
     * familia. Categorías en orden REVIEW, REINFORCE, NEXT (las tres se
     * devuelven siempre, vacías si no hay candidatos, para que la ausencia
     * sea explícita). Acotado a {@link #MAX_PER_FAMILY} por familia con
     * {@code totalCandidates}/{@code truncated}.
     */
    ShadowReport shadow(OffsetDateTime computedAt) {
        if (computedAt == null) {
            throw new IllegalArgumentException("La comparativa híbrida en sombra exige un computedAt explícito.");
        }
        return readWithRetry(() -> compute(db.snapshotTime()));
    }

    /** Preferencias, datos convencionales y ranking pertenecen a la misma generación y foto. */
    DashboardSnapshot dashboardSnapshot() {
        return readWithRetry(() -> {
            var workspace = learning.workspace();
            var baseline = learning.dashboard();
            var report = Hybrid.VERSION.equals(workspace.preferences().recommender())
                    ? compute(db.snapshotTime()) : null;
            // En la misma foto repetible: cerrar una sesión (aunque no cree
            // evidencia elegible) debe cambiar la identidad de la decisión.
            long closedSessions = db.sql.queryForObject(
                    "SELECT count(*) FROM practice_session WHERE finished_at IS NOT NULL", Long.class);
            // Una elección consume la oferta aunque no cambie ninguna señal.
            long choices = db.sql.queryForObject("SELECT count(*) FROM adaptive_choice", Long.class);
            return new DashboardSnapshot(workspace, baseline, report, closedSessions, choices);
        });
    }

    private <T> T readWithRetry(Supplier<T> operation) {
        for (int attempt = 1; ; attempt++) {
            try {
                return db.readSnapshot(operation);
            } catch (DataAccessException failure) {
                // Solo SQLSTATE 40001 permite repetir la foto completa tras el rollback.
                if (attempt == MAX_SNAPSHOT_ATTEMPTS
                        || !(failure.getMostSpecificCause() instanceof SQLException sql)
                        || !"40001".equals(sql.getSQLState())) throw failure;
            }
        }
    }

    ShadowReport compute(OffsetDateTime computedAt) {
        var snapshot = learning.hybridSnapshot(computedAt);
        LocalDate today = computedAt.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate();
        // Identidad canónica en ambos lados (corrección H): el objetivo
        // «Bucles» coincide con un primario «bucles»; lo desconocido se
        // identifica por su texto normalizado.
        Set<String> goalConcepts = snapshot.preferences().concepts() == null
                ? Set.of() : snapshot.preferences().concepts().stream()
                        .map(Taxonomy.INSTANCE::conceptIdentity).collect(java.util.stream.Collectors.toSet());

        // Una lectura por modelo dueño, reutilizando sus servicios sombra.
        var elo = eloShadow.readSnapshot(computedAt);
        Double eloRating = elo.counts().applied() == 0 ? null : elo.rating();
        Map<String, Double> necesidadByConcept = new HashMap<>();
        for (Learning.HybridSource source : snapshot.candidates()) {
            necesidadByConcept.computeIfAbsent(source.primaryConcept(), concept -> necesidad(concept));
        }
        // K1: la foto ya calculó una vez el mapa FSRS de los elegibles sin
        // fecha vigente; aquí solo se consume, sin releer por candidato.
        Map<Integer, FsrsShadow.ProblemShadow> fsrsByProblem = snapshot.fsrsByProblem();

        Map<String, List<Hybrid.Candidate>> candidatesByFamily = new LinkedHashMap<>();
        for (String family : Hybrid.FAMILY_ORDER) {
            candidatesByFamily.put(family, new ArrayList<>());
        }
        Map<String, java.util.Optional<Double>> readiness = new HashMap<>();
        for (Learning.HybridSource source : snapshot.candidates()) {
            Double preparation = Hybrid.FAMILY_NEXT.equals(source.family()) && !snapshot.coldStart()
                    ? readiness.computeIfAbsent(source.primaryConcept(), key -> java.util.Optional.ofNullable(preparation(key))).orElse(null)
                    : null;
            candidatesByFamily.get(source.family()).add(toCandidate(source, today, eloRating,
                    necesidadByConcept.get(source.primaryConcept()), goalConcepts,
                    fsrsByProblem.get(source.problemId()), snapshot.coldStart(), preparation));
        }

        var families = new ArrayList<FamilyComparison>();
        for (String family : Hybrid.FAMILY_ORDER) {
            var ranked = Hybrid.rankFamily(candidatesByFamily.get(family));
            var listed = ranked.size() > MAX_PER_FAMILY ? ranked.subList(0, MAX_PER_FAMILY) : ranked;
            Learning.Suggestion v2 = snapshot.v2Suggestions().stream()
                    .filter(suggestion -> family.equals(suggestion.family()))
                    .findFirst().orElse(null);
            families.add(new FamilyComparison(family, listed, v2, ranked.size(), ranked.size() > listed.size(), snapshot.coldStart()));
        }
        return new ShadowReport(MODE, false, Hybrid.VERSION, WEIGHTS,
                List.of(), families, computedAt);
    }

    private Hybrid.Candidate toCandidate(Learning.HybridSource source, LocalDate today, Double eloRating,
                                         Double necesidad, Set<String> goalConcepts,
                                         FsrsShadow.ProblemShadow fsrs, boolean coldStart, Double preparation) {
        if (coldStart) {
            return new Hybrid.Candidate(source.problemId(), source.title(), source.family(),
                    source.primaryConcept(), source.baseOrder(), null, null, null, null, null, null, true);
        }
        Double adecuacion = eloRating == null ? null : adecuacion(source.problemId(), eloRating);
        LocalDate effectiveDue = source.reviewAt();
        if (effectiveDue == null && fsrs != null && FsrsShadow.STATUS_CON_PROPUESTA.equals(fsrs.status())) {
            effectiveDue = fsrs.proposedReviewAt();
        }
        Double repaso = effectiveDue == null ? null : Hybrid.reviewUrgency(today, effectiveDue);
        Double novedad = coldStart ? null : Hybrid.novelty(source.lastActivityAt(), today);
        Double objetivo = goalConcepts.isEmpty() ? null
                : (goalConcepts.contains(Taxonomy.INSTANCE.conceptIdentity(source.primaryConcept())) ? 1.0 : 0.0);
        return new Hybrid.Candidate(source.problemId(), source.title(), source.family(),
                source.primaryConcept(), source.baseOrder(), necesidad, adecuacion, repaso, novedad, objetivo, preparation, true);
    }

    /** 1 − maestría BKT del concepto; AUSENTE (null) si no hay observaciones elegibles BKT. */
    private Double preparation(String concept) {
        // Resolución canónica (id, nombre exacto o normalizado) vía Taxonomy/BktShadow:
        // una variante «bucles» prepara igual que «Bucles»; «Bucles simples» no resuelve.
        var canonical = Taxonomy.INSTANCE.resolveReference(concept);
        if (canonical.isEmpty()) return null;
        var direct = graph.readiness(canonical.get().name()).prerequisites().stream()
                .filter(PrerequisiteGraph.PrerequisiteReadiness::direct).toList();
        if (direct.isEmpty() || direct.stream().anyMatch(p ->
                p.evidenceState() == PrerequisiteGraph.EvidenceState.SIN_DATOS)) return null;
        return (double) direct.stream().filter(p ->
                p.evidenceState() == PrerequisiteGraph.EvidenceState.CON_EVIDENCIA).count() / direct.size();
    }

    private Double necesidad(String concept) {
        if (concept == null || concept.isBlank() || concept.length() > Catalog.MAX_CONCEPT_LENGTH) {
            return null;
        }
        // BktShadow agrupa por el nombre canónico de la variante recibida.
        BktShadow.State state = bktShadow.readState(Taxonomy.INSTANCE.canonicalName(concept));
        if (state.observations() == 0) {
            return null;
        }
        double value = 1.0 - state.mastery();
        return Double.isFinite(value) && value >= 0.0 && value <= 1.0 ? value : null;
    }

    /**
     * Cercanía a la banda hipótesis 0.60–0.80 de la esperanza Elo con la D
     * anclada por el nivel revisado vigente del reto. AUSENTE (null) sin
     * nivel revisado vigente: una provisional nunca ancla ni aquí.
     */
    private Double adecuacion(int problemId, double eloRating) {
        Catalog.ReviewedLevel reviewed = catalog.reviewedLevel(problemId);
        if (reviewed == null) {
            return null;
        }
        double difficulty = Elo.INITIAL_V1.difficultyForLevel(reviewed.level());
        return Hybrid.bandCloseness(Elo.expected(eloRating, difficulty));
    }
}
