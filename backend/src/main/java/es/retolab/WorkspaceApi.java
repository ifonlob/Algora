package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class WorkspaceApi {
    record RunnerStatus(boolean available, CodeRunner.Profile profile, Map<Language, CodeRunner.Profile> profiles, String message) {}
    record JudgeStatus(boolean manual, boolean lookup, boolean assist, boolean receipt,
                       boolean reviewRatingSupported, String reason,
                       JudgeCapabilityContributor.PollScopeView pollScope,
                       boolean verdictObserve, boolean autoSubmit, boolean backgroundTab) {
        JudgeStatus(boolean manual, boolean lookup, boolean assist, boolean receipt,
                    boolean reviewRatingSupported, String reason,
                    JudgeCapabilityContributor.PollScopeView pollScope,
                    boolean verdictObserve) {
            this(manual, lookup, assist, receipt, reviewRatingSupported, reason, pollScope,
                    verdictObserve, false, false);
        }

        JudgeStatus(boolean manual, boolean lookup, boolean assist, boolean receipt,
                    boolean reviewRatingSupported, String reason,
                    JudgeCapabilityContributor.PollScopeView pollScope) {
            this(manual, lookup, assist, receipt, reviewRatingSupported, reason, pollScope,
                    false, false, false);
        }

        JudgeStatus(boolean manual, boolean lookup, boolean assist, boolean receipt,
                    boolean reviewRatingSupported, String reason) {
            this(manual, lookup, assist, receipt, reviewRatingSupported, reason, null,
                    false, false, false);
        }
    }
    record Services(RunnerStatus runner, AIProvider.Info ai, JudgeStatus judge) {
        Services(RunnerStatus runner, AIProvider.Info ai) {
            this(runner, ai, new JudgeStatus(true, false, false, false, true, null));
        }
    }
    record DeleteData(@Size(max = 12) String confirmation) {}
    private final Catalog catalog;
    private final Practice practice;
    private final Importer importer;
    private final Runs runs;
    private final Learning learning;
    private final Tutor tutor;
    private final Backup backup;
    private final CodeRunner runner;
    private final ChatProvider chatProvider;
    private final ClassificationReview classificationReview;
    private final BktShadow bktShadow;
    private final BktEvaluation bktEvaluation;
    private final EloShadow eloShadow;
    private final FsrsShadow fsrsShadow;
    private final HybridShadow hybridShadow;
    private final PrerequisiteGraph prerequisiteGraph;
    private final TemporalTrials temporalTrials;
    private final List<JudgeCapabilityContributor> judgeCapabilities;

    @Autowired
    WorkspaceApi(Catalog catalog, Practice practice, Importer importer, Runs runs, Learning learning, Tutor tutor,
                 Backup backup, CodeRunner runner, ChatProvider chatProvider, ClassificationReview classificationReview,
                 BktShadow bktShadow, BktEvaluation bktEvaluation, EloShadow eloShadow, FsrsShadow fsrsShadow,
                 HybridShadow hybridShadow, PrerequisiteGraph prerequisiteGraph, TemporalTrials temporalTrials,
                 ObjectProvider<JudgeCapabilityContributor> judgeCapabilities) {
        this(catalog, practice, importer, runs, learning, tutor, backup, runner, chatProvider, classificationReview,
                bktShadow, bktEvaluation, eloShadow, fsrsShadow, hybridShadow, prerequisiteGraph, temporalTrials,
                judgeCapabilities == null ? List.of() : judgeCapabilities.orderedStream().toList());
    }

    WorkspaceApi(Catalog catalog, Practice practice, Importer importer, Runs runs, Learning learning, Tutor tutor,
                 Backup backup, CodeRunner runner, ChatProvider chatProvider, ClassificationReview classificationReview,
                 BktShadow bktShadow, BktEvaluation bktEvaluation, EloShadow eloShadow, FsrsShadow fsrsShadow,
                 HybridShadow hybridShadow, PrerequisiteGraph prerequisiteGraph, TemporalTrials temporalTrials) {
        this(catalog, practice, importer, runs, learning, tutor, backup, runner, chatProvider, classificationReview,
                bktShadow, bktEvaluation, eloShadow, fsrsShadow, hybridShadow, prerequisiteGraph, temporalTrials, List.of());
    }

    WorkspaceApi(Catalog catalog, Practice practice, Importer importer, Runs runs, Learning learning, Tutor tutor,
                 Backup backup, CodeRunner runner, ChatProvider chatProvider, ClassificationReview classificationReview,
                 BktShadow bktShadow, BktEvaluation bktEvaluation, EloShadow eloShadow, FsrsShadow fsrsShadow,
                 HybridShadow hybridShadow, PrerequisiteGraph prerequisiteGraph, TemporalTrials temporalTrials,
                 List<JudgeCapabilityContributor> judgeCapabilities) {
        this.catalog = catalog;
        this.practice = practice;
        this.importer = importer;
        this.runs = runs;
        this.learning = learning;
        this.tutor = tutor;
        this.backup = backup;
        this.runner = runner;
        this.chatProvider = chatProvider;
        this.classificationReview = classificationReview;
        this.bktShadow = bktShadow;
        this.bktEvaluation = bktEvaluation;
        this.eloShadow = eloShadow;
        this.fsrsShadow = fsrsShadow;
        this.hybridShadow = hybridShadow;
        this.prerequisiteGraph = prerequisiteGraph;
        this.temporalTrials = temporalTrials;
        this.judgeCapabilities = judgeCapabilities == null ? List.of() : List.copyOf(judgeCapabilities);
    }

    /** Conservado para las pruebas existentes que montan la API sin el servicio temporal. */
    WorkspaceApi(Catalog catalog, Practice practice, Importer importer, Runs runs, Learning learning, Tutor tutor,
                 Backup backup, CodeRunner runner, ChatProvider chatProvider, ClassificationReview classificationReview,
                 BktShadow bktShadow, BktEvaluation bktEvaluation, EloShadow eloShadow, FsrsShadow fsrsShadow,
                 HybridShadow hybridShadow, PrerequisiteGraph prerequisiteGraph) {
        this(catalog, practice, importer, runs, learning, tutor, backup, runner, chatProvider, classificationReview,
                bktShadow, bktEvaluation, eloShadow, fsrsShadow, hybridShadow, prerequisiteGraph, null);
    }

    @GetMapping("/workspace")
    Learning.Workspace workspace() { return learning.workspace(); }

    @PutMapping("/workspace/preferences")
    Learning.Workspace preferences(@RequestHeader(Api.WORKSPACE) UUID workspace,
                                   @RequestHeader(value = Api.PREFERENCES_VERSION, required = false) UUID version,
                                   @Valid @RequestBody Learning.Preferences input) {
        if (version == null) {
            throw new Api(428, "falta_version_preferencias", "Recarga la página para obtener la versión de las preferencias.");
        }
        return learning.preferences(workspace, version, input);
    }

    @GetMapping("/services")
    Services services() {
        RunnerStatus status;
        try {
            var profiles = runner.profiles();
            status = new RunnerStatus(!profiles.isEmpty(), profiles.get(Language.JAVA), profiles,
                    profiles.isEmpty() ? "No hay compiladores disponibles." : null);
        } catch (IOException e) {
            status = new RunnerStatus(false, null, Map.of(), "Ejecutor no disponible. El borrador puede seguir guardándose.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            status = new RunnerStatus(false, null, Map.of(), "No se pudo consultar el ejecutor.");
        }
        boolean lookup = false;
        boolean assist = false;
        boolean receipt = false;
        boolean verdictObserve = false;
        boolean autoSubmit = false;
        boolean backgroundTab = false;
        String reason = null;
        JudgeCapabilityContributor.PollScopeView pollScope = null;
        for (JudgeCapabilityContributor contributor : judgeCapabilities) {
            if (contributor == null) continue;
            var cap = contributor.contribute();
            if (cap == null) continue;
            lookup |= cap.lookup();
            assist |= cap.assist();
            receipt |= cap.receipt();
            verdictObserve |= contributor.verdictObserveEnabled();
            autoSubmit |= contributor.autoSubmitEnabled();
            backgroundTab |= contributor.backgroundTabEnabled();
            if (reason == null && cap.reason() != null) reason = cap.reason();
            if (pollScope == null && cap.pollScope() != null) pollScope = cap.pollScope();
        }
        return new Services(status, tutor.info(),
                new JudgeStatus(true, lookup, assist, receipt, true, reason, pollScope,
                        verdictObserve, autoSubmit, backgroundTab));
    }

    @GetMapping("/catalog")
    Catalog.Page list(@RequestParam(defaultValue = "") String q, @RequestParam(required = false) Integer volume,
                      @RequestParam(required = false) String concept, @RequestParam(required = false) Integer level,
                      @RequestParam(required = false) Practice.Work work, @RequestParam(defaultValue = "false") boolean favorite,
                      @RequestParam(defaultValue = "false") boolean due, @RequestParam(defaultValue = "false") boolean review,
                      @RequestParam(defaultValue = "0") int page) {
        if (q.length() > 150 || (concept != null && concept.length() > Catalog.MAX_CONCEPT_LENGTH)) {
            throw Api.invalid("La búsqueda es demasiado larga.");
        }
        return catalog.list(new Catalog.Query(q, volume, concept, level, work, favorite, due, review, page));
    }

    @GetMapping("/catalog/coverage")
    Catalog.Coverage coverage() { return catalog.coverage(); }

    @GetMapping("/catalog/coverage/inventory")
    Catalog.CoverageInventory coverageInventory(@RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "30") int size) {
        return catalog.coverageInventory(page, size);
    }

    @GetMapping("/problems/{id}")
    Catalog.Detail detail(@PathVariable int id) { return catalog.detail(id); }

    @GetMapping("/catalog/classification-candidates")
    ClassificationReview.CandidatePage classificationCandidates(@RequestParam(defaultValue = "0") int page,
                                                               @RequestParam(defaultValue = "30") int size) {
        return classificationReview.candidates(page, size);
    }

    @PostMapping("/problems/{id}/classification-review")
    ClassificationReview.Outcome classifyReview(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                                                @Valid @RequestBody ClassificationReview.PromotionRequest request) {
        return classificationReview.promote(workspace, id, request);
    }

    @PostMapping("/catalog/classification-review-batches")
    ClassificationReview.BatchReport classifyReviewBatch(@RequestHeader(Api.WORKSPACE) UUID workspace,
                                                          @Valid @RequestBody ClassificationReview.BatchPromotion request) {
        return classificationReview.promoteBatch(workspace, request);
    }

    @PostMapping("/personal-problems")
    @ResponseStatus(HttpStatus.CREATED)
    Catalog.Detail personalProblem(@RequestHeader(Api.WORKSPACE) UUID workspace, @Valid @RequestBody Practice.PersonalProblem request) {
        return catalog.detail(practice.personalProblem(workspace, request));
    }

    @GetMapping("/imports/latest")
    Importer.Job latestImport() { return importer.latest(); }

    @PostMapping("/imports")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Importer.Job importContent(@RequestHeader(Api.WORKSPACE) UUID workspace, @Valid @RequestBody Importer.Request request) {
        return importer.enqueue(workspace, request);
    }

    @GetMapping("/problems/{id}/draft")
    Practice.Draft draft(@PathVariable int id, @RequestParam(defaultValue = "JAVA") Language language) {
        practice.requireProblem(id);
        return practice.draft(id, language);
    }

    @PutMapping("/problems/{id}/draft")
    Practice.Draft save(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                        @Valid @RequestBody Practice.SaveDraft request) { return practice.save(id, workspace, request); }

    @PutMapping("/problems/{id}/study")
    Practice.Study study(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                         @Valid @RequestBody Practice.Study request) { return practice.updateStudy(id, workspace, request); }

    @GetMapping("/problems/{id}/revisions")
    List<Practice.Revision> revisions(@PathVariable int id, @RequestParam(defaultValue = "0") int page) {
        return practice.revisions(id, page(page));
    }

    @GetMapping("/problems/{id}/revisions/{revisionId}")
    Practice.Revision revision(@PathVariable int id, @PathVariable UUID revisionId) { return practice.revision(id, revisionId); }

    // Señales estáticas léxicas (R-606, señales-v1): solo lectura sobre una
    // revisión ya almacenada; no recibe código por HTTP, no ejecuta nada y
    // sus propuestas nunca alimentan clasificaciones ni indicadores.
    @GetMapping("/problems/{id}/revisions/{revisionId}/signals")
    StaticSignals.RevisionReport revisionSignals(@PathVariable int id, @PathVariable UUID revisionId) {
        var revision = practice.revision(id, revisionId);
        return new StaticSignals.RevisionReport(revision.id(), id, revision.language(),
                StaticSignals.analyze(revision.code(), revision.language()));
    }

    @PostMapping("/problems/{id}/revisions")
    @ResponseStatus(HttpStatus.CREATED)
    Practice.Revision milestone(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                                @Valid @RequestBody Practice.Milestone request) {
        return practice.milestone(id, workspace, request);
    }

    @PostMapping("/problems/{id}/restorations")
    @ResponseStatus(HttpStatus.CREATED)
    Practice.Restored restore(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                              @Valid @RequestBody Practice.Restore request) { return practice.restore(id, workspace, request); }

    @GetMapping("/problems/{id}/tests")
    List<Practice.Case> tests(@PathVariable int id, @RequestParam(defaultValue = "0") int page) {
        return practice.tests(id, page(page));
    }

    @PostMapping("/problems/{id}/tests")
    @ResponseStatus(HttpStatus.CREATED)
    Practice.Case newTest(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                          @Valid @RequestBody Practice.NewCase request) { return practice.addTest(id, workspace, request); }

    @GetMapping("/problems/{id}/official")
    List<Practice.Official> official(@PathVariable int id, @RequestParam(defaultValue = "0") int page) {
        return practice.official(id, page(page));
    }

    @PostMapping("/problems/{id}/official")
    @ResponseStatus(HttpStatus.CREATED)
    Practice.Official declare(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                              @Valid @RequestBody Practice.Declare request) { return learning.declareOfficial(id, workspace, request); }

    @PostMapping(value = "/problems/{id}/official", params = "includeClose=true")
    @ResponseStatus(HttpStatus.CREATED)
    Learning.OfficialDeclareResult declareWithClose(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                                                   @Valid @RequestBody Practice.Declare request) {
        return learning.declareOfficialWithCloseStatus(id, workspace, request);
    }

    // #108: recuperación idempotente de los AC confirmados antes de que la
    // confirmación cerrara su sesión. Devuelve las sesiones cerradas por esta
    // llamada; repetirla no devuelve ninguna ni duplica efectos.
    @PostMapping("/learning/recover-confirmed-ac")
    List<UUID> recoverConfirmedAc(@RequestHeader(Api.WORKSPACE) UUID workspace) {
        return learning.recoverConfirmedAcSessions(workspace);
    }

    @GetMapping("/problems/{id}/runs")
    List<Runs.Run> runs(@PathVariable int id, @RequestParam(defaultValue = "0") int page) {
        return runs.history(id, page(page));
    }

    @PostMapping("/problems/{id}/runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Runs.Run start(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                   @Valid @RequestBody Runs.Start request) { return runs.start(id, workspace, request); }

    @GetMapping("/runs/{id}")
    Runs.Detail run(@PathVariable UUID id) { return runs.detail(id); }

    @DeleteMapping("/runs/{id}")
    Runs.Run cancel(@PathVariable UUID id, @RequestHeader(Api.WORKSPACE) UUID workspace) { return runs.cancel(id, workspace); }

    @GetMapping("/dashboard")
    Learning.Dashboard dashboard() { return learning.dashboard(); }

    @GetMapping("/dashboard/evidence/{problemId}")
    Learning.ProblemEvidence problemEvidence(@PathVariable int problemId, @RequestParam(defaultValue = "0") int page) {
        return learning.problemEvidence(problemId, page(page));
    }

    @GetMapping("/sessions")
    List<Learning.Session> sessions(@RequestParam(defaultValue = "0") int page) { return learning.sessions(page(page)); }

    @GetMapping("/learning-observations")
    List<Learning.LearningObservation> learningObservations(@RequestParam(required = false) Integer problemId) {
        return learning.learningObservations(problemId);
    }

    // Modo sombra (R-602): lectura del prototipo BKT sin calibrar; no alimenta
    // dashboard, progreso ni fechas de repaso.
    @GetMapping("/learning/bkt/shadow")
    BktShadow.ShadowReport bktShadow(@RequestParam(required = false) String concept) {
        return bktShadow.shadow(concept);
    }

    // Evaluación derivada en sombra (R-603): solo lectura, sin persistencia;
    // compara predicciones previas al intento contra la tasa histórica previa.
    @GetMapping("/learning/bkt/evaluation")
    BktEvaluation.Report bktEvaluation(@RequestParam(required = false) String concept) {
        return bktEvaluation.evaluate(concept);
    }

    // Grafo de prerrequisitos (R-506): solo lectura e informativo. Ningún flujo
    // lo consulta para bloquear la libre elección de retos.
    // Modo sombra (R-608): lectura del prototipo Elo sin calibrar; no alimenta
    // dashboard, progreso ni plan.
    @GetMapping("/learning/graph")
    PrerequisiteGraph.GraphReport prerequisiteGraph() {
        return prerequisiteGraph.graph();
    }

    @GetMapping("/learning/graph/readiness")
    PrerequisiteGraph.ReadinessReport prerequisiteReadiness(@RequestParam String concept) {
        return prerequisiteGraph.readiness(concept);
    }

    @GetMapping("/learning/elo/shadow")
    EloShadow.ShadowReport eloShadow() {
        return eloShadow.shadow();
    }

    // Modo sombra (R-605): propuesta FSRS-7 de solo lectura frente a la
    // programación vigente; jamás escribe study.review_at. El corte declarado
    // es la fecha actual del servidor (computedAt), nunca un now() del núcleo.
    @GetMapping("/learning/fsrs/shadow")
    FsrsShadow.ShadowReport fsrsShadow(@RequestParam(required = false) Integer problemId) {
        return fsrsShadow.shadow(problemId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    // Modo sombra (R-609): ranking híbrido hibrido-v1 con factores explicados
    // junto a la elección de recomendaciones-v2 sobre la misma foto; jamás
    // escribe study ni cambia el dashboard. Corte declarado: fecha del servidor.
    @GetMapping("/learning/hybrid/shadow")
    HybridShadow.ShadowReport hybridShadow() {
        return hybridShadow.shadow(OffsetDateTime.now(ZoneOffset.UTC));
    }

    // Evaluación temporal real sin fuga (fase 4, #58): extracción desde las
    // observaciones/sesiones almacenadas hacia TemporalEvaluation, solo lectura.
    // Ventana validada como /evaluation: from < until y until no futuro.
    @GetMapping("/learning/temporal/{model}")
    TemporalEvaluation.Report temporalEvaluation(@PathVariable String model,
                                                 @RequestParam OffsetDateTime from,
                                                 @RequestParam OffsetDateTime until) {
        if (!from.isBefore(until) || until.isAfter(OffsetDateTime.now())) {
            throw Api.invalid("El corte debe ser posterior al inicio y no estar en el futuro.");
        }
        if (temporalTrials == null) {
            throw Api.invalid("La evaluación temporal no está disponible.");
        }
        return switch (model) {
            case "bkt" -> temporalTrials.bkt(from, until);
            case "elo" -> temporalTrials.elo(from, until);
            case "fsrs" -> temporalTrials.fsrs(from, until);
            default -> throw Api.invalid("Modelo de evaluación temporal no soportado: " + model);
        };
    }

    @PostMapping("/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    Learning.Session startSession(@RequestHeader(Api.WORKSPACE) UUID workspace, @RequestParam(required = false) UUID previous,
                                  @Valid @RequestBody Learning.StartSession request) {
        return learning.switchSession(workspace, previous, () -> learning.startSession(workspace, request));
    }

    @GetMapping("/sessions/paused")
    List<Learning.Session> pausedSessions() { return learning.pausedSessions(); }

    @PutMapping("/sessions/{id}/pause")
    Learning.Session pauseSession(@PathVariable UUID id, @RequestHeader(Api.WORKSPACE) UUID workspace) {
        return learning.pauseSession(id, workspace);
    }

    @PutMapping("/sessions/{id}/resume")
    Learning.Session resumeSession(@PathVariable UUID id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                                   @RequestParam(required = false) UUID previous) {
        return learning.switchSession(workspace, previous, id::equals, () -> learning.resumeSession(id, workspace));
    }

    @PutMapping("/sessions/{id}")
    Learning.Session endSession(@PathVariable UUID id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                                @Valid @RequestBody Learning.EndSession request) {
        return learning.endSession(id, workspace, request);
    }

    @GetMapping("/problems/{id}/tutor")
    List<Tutor.Review> tutorHistory(@PathVariable int id, @RequestParam(defaultValue = "0") int page) {
        return tutor.history(id, page(page));
    }

    @PostMapping("/problems/{id}/tutor")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Tutor.Review ask(@PathVariable int id, @RequestHeader(Api.WORKSPACE) UUID workspace,
                     @Valid @RequestBody Tutor.Ask request) { return tutor.ask(id, workspace, request); }

    @GetMapping("/tutor/{id}")
    Tutor.Review review(@PathVariable UUID id) { return tutor.get(id); }

    @PutMapping("/tutor/provider")
    AIProvider.Info configureTutor(@RequestHeader(Api.WORKSPACE) UUID workspace,
                                   @Valid @RequestBody ChatProvider.Change input) {
        return chatProvider.configure(workspace, input);
    }

    @DeleteMapping("/tutor/provider")
    AIProvider.Info removeTutor(@RequestHeader(Api.WORKSPACE) UUID workspace, @RequestParam UUID version) {
        return chatProvider.remove(workspace, version);
    }

    @DeleteMapping("/tutor/{id}")
    Tutor.Review cancelTutor(@PathVariable UUID id, @RequestHeader(Api.WORKSPACE) UUID workspace) { return tutor.cancel(id, workspace); }

    @GetMapping("/backup")
    ResponseEntity<JsonNode> export() {
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=\"algora-copia.json\"").body(backup.export());
    }

    @PostMapping("/backup")
    Learning.Workspace restoreBackup(@RequestHeader(Api.WORKSPACE) UUID workspace, @RequestBody JsonNode data) {
        return backup.restore(workspace, data);
    }

    @PostMapping("/personal-data/deletion")
    Learning.Workspace deleteData(@RequestHeader(Api.WORKSPACE) UUID workspace, @Valid @RequestBody DeleteData input) {
        return backup.delete(workspace, input.confirmation());
    }

    private static int page(int page) {
        if (page < 0 || page > 40000) throw Api.invalid("La página no es válida.");
        return page;
    }
}
