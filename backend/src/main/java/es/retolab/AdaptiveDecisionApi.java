package es.retolab;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/learning/experiment")
class AdaptiveDecisionApi {
    record Choice(@NotNull @Pattern(regexp = "REVIEW|REINFORCE|NEXT") String family,
                  @NotNull AdaptiveDecisions.Source source, @Min(100) int problemId) {}

    private final AdaptiveDecisions decisions;

    AdaptiveDecisionApi(AdaptiveDecisions decisions) { this.decisions = decisions; }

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

    @GetMapping("/evaluation")
    List<RankingEvaluation.Result> evaluate(@RequestParam OffsetDateTime from, @RequestParam OffsetDateTime until) {
        if (!from.isBefore(until) || until.isAfter(OffsetDateTime.now())) throw Api.invalid("El corte debe ser posterior al inicio y no estar en el futuro.");
        return decisions.evaluate(from, until);
    }
}
