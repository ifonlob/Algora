package es.retolab;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedRuntimeException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/learning/experiment")
class AdaptiveDecisionApi {
    private static final Logger log = LoggerFactory.getLogger(AdaptiveDecisionApi.class);

    record Choice(@NotNull @Pattern(regexp = "REVIEW|REINFORCE|NEXT") String family,
                  @NotNull AdaptiveDecisions.Source source, @Min(100) int problemId) {}

    private final AdaptiveDecisions decisions;
    private final Learning learning;
    private final HybridShadow hybrid;
    private final FsrsShadow fsrs;
    private final Db db;

    AdaptiveDecisionApi(AdaptiveDecisions decisions, Learning learning, HybridShadow hybrid,
                        FsrsShadow fsrs, Db db) {
        this.decisions = decisions;
        this.learning = learning;
        this.hybrid = hybrid;
        this.fsrs = fsrs;
        this.db = db;
    }

    @PutMapping("/decisions/{id}")
    AdaptiveDecisions.Capture capture(@RequestHeader(Api.WORKSPACE) UUID workspace, @PathVariable UUID id) {
        return decisions.capture(workspace, id);
    }

    @PutMapping("/decisions/{id}/choice")
    Learning.Session choose(@RequestHeader(Api.WORKSPACE) UUID workspace, @PathVariable UUID id,
                            @RequestParam(required = false) UUID previous, @Valid @RequestBody Choice input) {
        return learning.switchSession(workspace, previous, active -> decisions.linked(id, active), () -> decisions.start(workspace, id,
                new AdaptiveDecisions.Selection(input.family(), input.source(), input.problemId())));
    }

    @GetMapping("/decisions/{id}/follow-up")
    AdaptiveDecisions.FollowUp followUp(@PathVariable UUID id) { return decisions.followUp(id); }

    /**
     * Dashboard principal con el motor seleccionado en preferencias (R-611):
     * por defecto hibrido-v2 como fuente real de las sugerencias, con
     * recomendaciones-v2 como referencia y fallback visible por familia.
     * La captura de la decisión es idempotente por contenido del informe.
     */
    @GetMapping("/dashboard/main")
    ObjectNode dashboardMain() {
        HybridShadow.DashboardSnapshot snapshot;
        try {
            snapshot = hybrid.dashboardSnapshot();
        } catch (DataAccessException | TransactionException failure) {
            log.warn("Recomendador híbrido no disponible; se usa la referencia convencional ({}; SQLSTATE={})",
                    failure.getClass().getSimpleName(), sqlState(failure));
            // La transacción anterior se revirtió: leer la referencia en una foto nueva.
            // J: el motivo queda solo en el log del servidor; el JSON público no
            // expone el nombre de la excepción.
            var node = conventionalDashboard(db.readSnapshot(learning::dashboard), List.of("ALL"));
            return node;
        }
        if (snapshot.report() == null) return conventionalDashboard(snapshot.baseline(), List.of());
        var node = (ObjectNode) db.json.valueToTree(snapshot.baseline());
        return compose(node, snapshot.baseline(), snapshot.workspace(), snapshot.report(), snapshot.closedSessions(), snapshot.choices());
    }

    private ObjectNode conventionalDashboard(Learning.Dashboard base, List<String> fallback) {
        var node = (ObjectNode) db.json.valueToTree(base);
        node.put("recommenderPolicy", Learning.SUGGESTION_POLICY);
        node.set("fallbackFamilies", db.json.valueToTree(fallback));
        node.putNull("decisionId");
        return node;
    }

    private ObjectNode compose(ObjectNode node, Learning.Dashboard base, Learning.Workspace workspace,
                               HybridShadow.ShadowReport report, long closedSessions, long choices) {
        var suggestions = new ArrayList<Learning.Suggestion>();
        var fallback = new ArrayList<String>();
        var seen = new HashSet<Integer>();
        // Informe de la oferta MOSTRADA: cada familia conserva su ranking híbrido
        // ya filtrado de los retos mostrados en familias anteriores (empieza en
        // el top mostrado). v2Suggestion, coldStart, totalCandidates y truncated
        // quedan intactos. La comparativa explícita PUT /decisions/{id} sigue
        // capturando el ranking bruto por otra ruta (AdaptiveDecisions.capture).
        var shownFamilies = new ArrayList<HybridShadow.FamilyComparison>();
        for (var family : report.families()) {
            var v2 = family.v2Suggestion();
            var shownRanking = family.hybrid().stream()
                    .filter(c -> !seen.contains(c.problemId())).toList();
            shownFamilies.add(new HybridShadow.FamilyComparison(family.family(), shownRanking,
                    v2, family.totalCandidates(), family.truncated(), family.coldStart()));
            var top = shownRanking.isEmpty() ? null : shownRanking.getFirst();
            if (top != null) seen.add(top.problemId());
            if (top != null) {
                suggestions.add(hybridSuggestion(family.family(), top,
                        v2 != null && top.problemId() == v2.problemId() ? v2.evidence() : List.of(),
                        family.coldStart()));
            } else if (v2 != null && v2.problemId() != null && seen.add(v2.problemId())) {
                suggestions.add(v2);
                fallback.add(family.family());
            }
        }
        var shownReport = new HybridShadow.ShadowReport(report.mode(), report.calibrated(),
                report.policyVersion(), report.weights(), report.deferredFactors(), shownFamilies,
                report.computedAt());
        node.set("suggestions", db.json.valueToTree(suggestions));
        node.put("recommenderPolicy", Hybrid.VERSION);
        node.put("coldStart", report.families().stream().anyMatch(HybridShadow.FamilyComparison::coldStart));
        node.set("fallbackFamilies", db.json.valueToTree(fallback));
        try {
            var captured = decisions.captureReport(workspace.generation(),
                    decisionId(shownReport, base, workspace, closedSessions, choices), shownReport);
            node.put("decisionId", captured.id().toString());
            return node;
        } catch (Api captureFailure) {
            if (!"espacio_cambiado".equals(captureFailure.code)) throw captureFailure;
            log.warn("Se omitió la captura híbrida porque cambió la generación");
        } catch (DataAccessException | TransactionException captureFailure) {
            log.warn("Captura híbrida no disponible ({}; SQLSTATE={})",
                    captureFailure.getClass().getSimpleName(), sqlState(captureFailure));
        }
        fallback.add("CAPTURA");
        node.set("fallbackFamilies", db.json.valueToTree(fallback));
        node.putNull("decisionId");
        return node;
    }

    private static String sqlState(NestedRuntimeException failure) {
        return failure.getMostSpecificCause() instanceof SQLException sql ? sql.getSQLState() : "-";
    }

    private Learning.Suggestion hybridSuggestion(String family, Hybrid.ScoredCandidate top,
                                                 List<Learning.Evidence> evidence, boolean coldStart) {
        var codes = new ArrayList<String>();
        var phrases = new ArrayList<String>();
        for (var factor : top.factors()) {
            if (!factor.present() || factor.value() == null) continue;
            codes.add(factor.name());
            String phrase = switch (factor.name()) {
                case "necesidad" -> factor.value() >= 0.5
                        ? "necesitas reforzar este concepto según la estimación de conocimiento" : null;
                case "adecuacion" -> factor.value() >= 0.75
                        ? "la dificultad encaja con tu nivel estimado" : null;
                // J: solo urgencia 1.0 (vencido o hoy) afirma que toca repasar;
                // una fecha futura da urgencia <1 y no se anuncia como vencida.
                case "repaso" -> factor.value() == 1.0 ? "toca repasar este ejercicio" : null;
                case "novedad" -> factor.value() >= 0.5 ? "no has trabajado esto recientemente" : null;
                case "objetivo" -> factor.value() > 0 ? "está entre tus objetivos declarados" : null;
                case "grafo_prerrequisitos" -> factor.value() > 0
                        ? "tienes evidencia en sus prerrequisitos directos"
                        : "aún no hay evidencia en sus prerrequisitos: exploración prudente";
                default -> null;
            };
            if (phrase != null) phrases.add(phrase);
        }
        // J: la exploración inicial solo se afirma en arranque en frío real
        // de la familia; fuera de él, sin frase sobre umbral, texto neutro que
        // no afirma ausencia de evidencia ni falta de personalización —tampoco
        // cuando hay factores presentes pero bajos—.
        String reason = !phrases.isEmpty()
                ? "El motor adaptativo lo ordena primero porque " + String.join(", ", phrases) + "."
                : coldStart
                ? "Exploración inicial: aún no hay evidencias para personalizar; es un reto sencillo clasificado."
                : "El motor adaptativo lo ordena primero por la clasificación del catálogo y las señales disponibles, sin destacar ninguna en particular.";
        var kind = switch (family) {
            case "REVIEW" -> "Consolidación";
            case "REINFORCE" -> "Refuerzo";
            default -> "Siguiente desafío";
        };
        var factors = top.factors().stream().filter(f -> f.present() && f.value() != null)
                .map(f -> f.name() + "=" + f.value()).toList();
        return new Learning.Suggestion(kind, top.problemId(), top.title(), reason, evidence, family,
                Hybrid.VERSION, codes, top.primaryConcept(), factors);
    }

    private static UUID decisionId(HybridShadow.ShadowReport report, Learning.Dashboard base,
                                   Learning.Workspace workspace, long closedSessions, long choices) {
        var prefs = workspace.preferences();
        var text = new StringBuilder(report.policyVersion())
                .append('|').append(report.computedAt().toLocalDate())
                .append('|').append(prefs.recommender()).append('|').append(prefs.minutes())
                .append('|').append(prefs.concepts()).append('|').append(prefs.goal());
        for (var family : report.families()) {
            text.append('|').append(family.family())
                    .append(':').append(family.v2Suggestion() == null ? "-" : family.v2Suggestion().problemId());
            for (var candidate : family.hybrid()) {
                text.append(':').append(candidate.problemId()).append('@').append(candidate.score())
                        .append('@').append(candidate.primaryConcept());
                for (var factor : candidate.factors()) {
                    if (factor.present()) text.append(',').append(factor.name()).append('=').append(factor.value());
                }
            }
        }
        text.append("|closedSessions=").append(closedSessions);
        text.append("|choices=").append(choices);
        text.append("|obs=").append(base.observations().size()).append("|skills=").append(base.skills().stream()
                .map(s -> s.name() + s.practiced().size() + s.autonomous().size() + s.reviewed().size()).toList());
        return UUID.nameUUIDFromBytes(Db.hash(text.toString()).getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/evaluation")
    List<RankingEvaluation.Result> evaluate(@RequestParam OffsetDateTime from, @RequestParam OffsetDateTime until) {
        if (!from.isBefore(until) || until.isAfter(OffsetDateTime.now())) throw Api.invalid("El corte debe ser posterior al inicio y no estar en el futuro.");
        return decisions.evaluate(from, until);
    }
}
