package es.retolab;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
                            @Valid @RequestBody Choice input) {
        return decisions.start(workspace, id, new AdaptiveDecisions.Selection(input.family(), input.source(), input.problemId()));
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
        var base = learning.dashboard();
        var node = (ObjectNode) db.json.valueToTree(base);
        var workspace = learning.workspace();
        if (!"hibrido-v2".equals(workspace.preferences().recommender())) {
            node.put("recommenderPolicy", Learning.SUGGESTION_POLICY);
            node.set("fallbackFamilies", db.json.valueToTree(List.of()));
            node.putNull("decisionId");
            return node;
        }
        try {
            return compose(node, base, workspace);
        } catch (RuntimeException failure) {
            log.warn("Recomendador híbrido no disponible; se usa la referencia convencional ({})",
                    failure.getClass().getSimpleName());
            node.put("recommenderPolicy", Learning.SUGGESTION_POLICY);
            node.set("fallbackFamilies", db.json.valueToTree(List.of("ALL")));
            node.putNull("decisionId");
            node.put("fallbackReason", failure.getClass().getSimpleName());
            return node;
        }
    }

    private ObjectNode compose(ObjectNode node, Learning.Dashboard base, Learning.Workspace workspace) {
        var now = OffsetDateTime.now(ZoneOffset.UTC);
        var report = hybrid.shadow(now);
        var suggestions = new ArrayList<Learning.Suggestion>();
        var fallback = new ArrayList<String>();
        var seen = new HashSet<Integer>();
        for (var family : report.families()) {
            var v2 = family.v2Suggestion();
            var top = family.hybrid().stream().filter(c -> !seen.contains(c.problemId())).findFirst().orElse(null);
            if (top != null) seen.add(top.problemId());
            if (v2 != null && top != null && v2.problemId() != null && !seen.contains(v2.problemId())) {
                // v2 solo se reutiliza como fallback si su reto no se ha sugerido ya.
            }
            if (top != null) {
                suggestions.add(hybridSuggestion(family.family(), top,
                        v2 != null && top.problemId() == v2.problemId() ? v2.evidence() : List.of()));
            } else if (v2 != null && v2.problemId() != null && seen.add(v2.problemId())) {
                suggestions.add(v2);
                fallback.add(family.family());
            }
        }
        node.set("suggestions", db.json.valueToTree(suggestions));
        node.put("recommenderPolicy", Hybrid.VERSION);
        node.put("coldStart", report.families().stream().anyMatch(HybridShadow.FamilyComparison::coldStart));
        node.set("fallbackFamilies", db.json.valueToTree(fallback));
        try {
            var captured = decisions.captureReport(workspace.generation(), decisionId(report, base, workspace), report);
            node.put("decisionId", captured.id().toString());
        } catch (RuntimeException captureFailure) {
            fallback.add("CAPTURA");
            node.set("fallbackFamilies", db.json.valueToTree(fallback));
            node.putNull("decisionId");
        }
        return node;
    }

    private Learning.Suggestion hybridSuggestion(String family, Hybrid.ScoredCandidate top,
                                                 List<Learning.Evidence> evidence) {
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
                case "repaso" -> factor.value() > 0.25 ? "toca repasar este ejercicio" : null;
                case "novedad" -> factor.value() >= 0.5 ? "no has trabajado esto recientemente" : null;
                case "objetivo" -> factor.value() > 0 ? "está entre tus objetivos declarados" : null;
                case "grafo_prerrequisitos" -> factor.value() > 0
                        ? "tienes evidencia en sus prerrequisitos directos"
                        : "aún no hay evidencia en sus prerrequisitos: exploración prudente";
                default -> null;
            };
            if (phrase != null) phrases.add(phrase);
        }
        String reason = phrases.isEmpty()
                ? "Exploración inicial: aún no hay evidencias para personalizar; es un reto sencillo clasificado."
                : "El motor adaptativo lo ordena primero porque " + String.join(", ", phrases) + ".";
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
                                   Learning.Workspace workspace) {
        var prefs = workspace.preferences();
        var text = new StringBuilder(report.policyVersion())
                .append('|').append(report.computedAt().toLocalDate())
                .append('|').append(prefs.recommender()).append('|').append(prefs.minutes())
                .append('|').append(prefs.concepts()).append('|').append(prefs.goal());
        for (var family : report.families()) {
            text.append('|').append(family.family())
                    .append(':').append(family.v2Suggestion() == null ? "-" : family.v2Suggestion().problemId());
            for (var candidate : family.hybrid()) {
                text.append(':').append(candidate.problemId()).append('@').append(candidate.score());
                for (var factor : candidate.factors()) {
                    if (factor.present()) text.append(',').append(factor.name()).append('=').append(factor.value());
                }
            }
        }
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
