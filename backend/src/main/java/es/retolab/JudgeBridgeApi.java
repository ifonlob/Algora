package es.retolab;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class JudgeBridgeApi {
    private static final int MAX_CLAIM_RESPONSE_BYTES = 512 * 1024;
    private static final Set<String> VALID_CHANGES = Set.of("UNKNOWN", "CHANGED", "UNCHANGED");
    private static final Pattern EXTENSION_ORIGIN = Pattern.compile("^chrome-extension://([a-p]{32})$");

    record PendingRequest(@NotBlank String nonce) {}

    record UnlinkRequest(@NotBlank String nonce) {}

    record PendingSummary(UUID id, int problemId, UUID revisionId, Language language,
                          String codeSha256, int codeBytes, String expectedAccount,
                          String state, long version, OffsetDateTime preparedAt,
                          OffsetDateTime expiresAt, boolean autoSubmitAuthorized) {}

    record ClaimRequest(@NotBlank String nonce, @NotNull @Min(1) Long version) {}

    record ClaimResponse(UUID id, int problemId, UUID revisionId, Language language,
                         String code, int codeBytes, String codeSha256, long pairEpoch, long version,
                         boolean autoSubmitAuthorized) {
        ClaimResponse(UUID id, int problemId, UUID revisionId, Language language,
                      String code, int codeBytes, String codeSha256, long pairEpoch, long version) {
            this(id, problemId, revisionId, language, code, codeBytes, codeSha256, pairEpoch, version, false);
        }
        @Override public String toString() {
            return "ClaimResponse[id=" + id + ", problemId=" + problemId + ", revisionId=" + revisionId
                    + ", language=" + language + ", codeBytes=" + codeBytes + ", pairEpoch=" + pairEpoch
                    + ", version=" + version + ", autoSubmitAuthorized=" + autoSubmitAuthorized
                    + ", code=redacted]";
        }
    }

    record AuthorizeSubmitRequest(@NotBlank String nonce,
                                  @NotNull @Min(1) Long version,
                                  @NotNull @Min(1) Integer problemId,
                                  @NotNull Language language,
                                  @NotBlank @Size(min = 64, max = 64) String codeSha256) {}

    record PreSubmitCheckRequest(@NotBlank String nonce,
                                 @NotNull @Min(1) Long version) {}

    record ProgressRequest(@NotBlank String nonce,
                           @NotBlank @Size(max = 80) String eventId,
                           @NotNull @Min(1) Long version,
                           @NotBlank @Size(max = 40) String phase,
                           @Size(max = 60) String errorCode,
                           @Size(max = 300) String errorMessage) {}

    static final String PHASE_PAGE_VERDICT_PENDING = "PAGE_VERDICT_PENDING";
    static final String PHASE_PAGE_VERDICT_OBSERVED = "PAGE_VERDICT_OBSERVED";

    record ObservedRequest(@NotBlank String nonce,
                           @NotBlank @Size(max = 80) String eventId,
                           @NotNull @Min(1) Long version,
                           @Size(max = 16) String remoteId,
                           @NotBlank String change,
                           @Size(max = 40) String phase,
                           @Size(max = 16) String verdictRaw) {
        ObservedRequest(String nonce, String eventId, Long version, String remoteId, String change, String phase) {
            this(nonce, eventId, version, remoteId, change, phase, null);
        }
    }

    private final JudgeBridgeSecurity security;
    private final JudgeBridgeIntentPort intentPort;
    private final Practice practice;
    private final ObjectMapper json;

    JudgeBridgeApi(JudgeBridgeSecurity security, JudgeBridgeIntentPort intentPort,
                   Practice practice, ObjectMapper json) {
        this.security = security;
        this.intentPort = intentPort;
        this.practice = practice;
        this.json = json;
    }

    // ---- Superficie UI (protegida por LocalApiFilter) ----

    @GetMapping("/judge/bridge/pair")
    JudgeBridgeSecurity.BridgeStatus status() {
        return security.status();
    }

    @PostMapping("/judge/bridge/pair")
    ResponseEntity<JudgeBridgeSecurity.PairingIssued> startPairing(
            @RequestHeader(Api.WORKSPACE) UUID workspace,
            @Valid @RequestBody JudgeBridgeSecurity.StartPairingRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(security.startPairing(workspace, request.extensionId()));
    }

    @DeleteMapping("/judge/bridge/pair")
    ResponseEntity<Void> revokePairing(@RequestHeader(Api.WORKSPACE) UUID workspace) {
        security.revoke(workspace);
        return ResponseEntity.noContent().build();
    }

    // ---- Superficie puente (protegida por JudgeBridgeFilter) ----

    @PostMapping("/judge-bridge/pair/complete")
    JudgeBridgeSecurity.SessionIssued completePairing(
            @Valid @RequestBody JudgeBridgeSecurity.CompletePairingRequest request,
            HttpServletRequest httpRequest) {
        requireVerified(httpRequest);
        String origin = httpRequest.getHeader("Origin");
        Matcher matcher = origin == null ? null : EXTENSION_ORIGIN.matcher(origin);
        if (matcher == null || !matcher.matches()) {
            throw new Api(403, "origen_invalido", "Origen de extensión no válido.");
        }
        int effectiveApiPort = httpRequest.getLocalPort() > 0 ? httpRequest.getLocalPort()
                : security.instancePort();
        return security.completePairing(request.code(), matcher.group(1), effectiveApiPort,
                request.profileId(), request.publicKey(), request.signature());
    }

    @PostMapping("/judge-bridge/pair/auto")
    JudgeBridgeSecurity.SessionIssued autoPair(
            @Valid @RequestBody JudgeBridgeSecurity.AutoPairRequest request,
            HttpServletRequest httpRequest) {
        requireVerified(httpRequest);
        String origin = httpRequest.getHeader("Origin");
        Matcher matcher = origin == null ? null : EXTENSION_ORIGIN.matcher(origin);
        if (matcher == null || !matcher.matches()) {
            throw new Api(403, "origen_invalido", "Origen de extensión no válido.");
        }
        int effectiveApiPort = httpRequest.getLocalPort() > 0 ? httpRequest.getLocalPort()
                : security.instancePort();
        return security.autoPairWithProof(matcher.group(1), effectiveApiPort,
                request.profileId(), request.nonce(), request.publicKey(), request.signature());
    }

    @PostMapping("/judge-bridge/pair/challenge")
    JudgeBridgeSecurity.ChallengeIssued profileChallenge(
            @Valid @RequestBody JudgeBridgeSecurity.ChallengeRequest request,
            HttpServletRequest httpRequest) {
        requireVerified(httpRequest);
        String origin = httpRequest.getHeader("Origin");
        Matcher matcher = origin == null ? null : EXTENSION_ORIGIN.matcher(origin);
        if (matcher == null || !matcher.matches()) {
            throw new Api(403, "origen_invalido", "Origen de extensión no válido.");
        }
        int effectiveApiPort = httpRequest.getLocalPort() > 0 ? httpRequest.getLocalPort()
                : security.instancePort();
        return security.issueProfileChallenge(request.profileId(), matcher.group(1), effectiveApiPort);
    }

    @PostMapping("/judge-bridge/session/check")
    ResponseEntity<Void> sessionCheck(@Valid @RequestBody JudgeBridgeSecurity.SessionCheckRequest request,
                                      HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/judge-bridge/pending")
    ResponseEntity<String> pending(@Valid @RequestBody PendingRequest request,
                                   HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);

        java.util.Set<UUID> allowedIntentIds = security.ownedIntentIds(session.pairId());
        if (allowedIntentIds.isEmpty()) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body("null");
        }
        List<JudgeBridgeIntentPort.PendingIntent> pending =
                intentPort.findPending(session.workspaceGeneration(), session.judgeEpoch(), allowedIntentIds);
        if (pending.isEmpty()) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body("null");
        }
        boolean canAutoSubmit = security.isAutoSubmitEnabled() && security.isBackgroundTabEnabled();
        JudgeBridgeIntentPort.PendingIntent first = canAutoSubmit
                ? pending.stream()
                        .filter(p -> JudgeSubmissions.PHASE_AUTO_SUBMIT_PREPARED.equals(p.observedPhase()))
                        .findFirst()
                        .orElse(pending.getFirst())
                : pending.getFirst();
        boolean autoSubmitAuthorized = canAutoSubmit
                && JudgeSubmissions.PHASE_AUTO_SUBMIT_PREPARED.equals(first.observedPhase());
        var summary = new PendingSummary(first.id(), first.problemId(), first.revisionId(), first.language(),
                first.codeSha256(), first.codeBytes(), first.expectedAccount(),
                first.state(), first.version(), first.preparedAt(), first.expiresAt(),
                autoSubmitAuthorized);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(encode(summary));
    }

    @PostMapping("/judge-bridge/intents/{id}/claim")
    ResponseEntity<byte[]> claim(@PathVariable UUID id,
                                 @Valid @RequestBody ClaimRequest request,
                                 HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);

        Optional<JudgeBridgeIntentPort.PendingIntent> claimed =
                intentPort.claimOne(session.workspaceGeneration(), session.judgeEpoch(),
                        session.pairId(), id, request.version());
        if (claimed.isEmpty()) {
            throw new Api(409, "reclamo_rechazado",
                    "El intento ya fue reclamado, caducó o no está disponible.");
        }
        JudgeBridgeIntentPort.PendingIntent intent = claimed.get();
        String code = practice.revision(intent.problemId(), intent.revisionId()).code();
        byte[] codeBytes = code.getBytes(StandardCharsets.UTF_8);
        String codeSha256 = Db.hash(codeBytes);
        if (codeBytes.length != intent.codeBytes() || !codeSha256.equals(intent.codeSha256())) {
            throw new Api(409, "integridad_codigo",
                    "La revisión no coincide con la huella preparada.");
        }
        boolean autoSubmitAuthorized = JudgeSubmissions.PHASE_AUTO_SUBMIT_PREPARED.equals(intent.observedPhase())
                && security.isAutoSubmitEnabled()
                && security.isBackgroundTabEnabled();
        var payload = new ClaimResponse(intent.id(), intent.problemId(), intent.revisionId(),
                intent.language(), code, codeBytes.length, codeSha256, session.judgeEpoch(), intent.version(),
                autoSubmitAuthorized);
        byte[] serialized = encodeBytes(payload);
        if (serialized.length > MAX_CLAIM_RESPONSE_BYTES) {
            throw new Api(413, "tamano", "La respuesta supera el tamaño permitido.");
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(serialized);
    }

    @PostMapping("/judge-bridge/intents/{id}/observed")
    JudgeBridgeIntentPort.ObservedOutcome observed(@PathVariable UUID id,
                                                   @Valid @RequestBody ObservedRequest request,
                                                   HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);

        if (!VALID_CHANGES.contains(request.change())) {
            throw Api.invalid("El cambio observado no es válido.");
        }
        String phase = request.phase();
        String verdictRaw = request.verdictRaw();
        boolean isVerdictPhase = PHASE_PAGE_VERDICT_PENDING.equals(phase)
                || PHASE_PAGE_VERDICT_OBSERVED.equals(phase);
        if (verdictRaw != null || isVerdictPhase) {
            if (!security.isVerdictObserveEnabled()) {
                throw new Api(403, "observacion_veredicto_desactivada",
                        "La observación pasiva de veredictos en página está desactivada hasta ampliación de G1.");
            }
            if (verdictRaw == null || !JudgeSubmissions.VERDICTS_RAW.contains(verdictRaw)) {
                throw Api.invalid("El veredicto observado no es válido.");
            }
            if (request.remoteId() == null) {
                throw Api.invalid("La observación de veredicto exige el identificador remoto del envío.");
            }
            if ("IQ".equals(verdictRaw) && !PHASE_PAGE_VERDICT_PENDING.equals(phase)) {
                throw Api.invalid("El estado pendiente IQ exige fase PAGE_VERDICT_PENDING.");
            }
            if (!"IQ".equals(verdictRaw) && !PHASE_PAGE_VERDICT_OBSERVED.equals(phase)) {
                throw Api.invalid("Un veredicto terminal exige fase PAGE_VERDICT_OBSERVED.");
            }
            return intentPort.recordObserved(session.workspaceGeneration(), session.judgeEpoch(),
                    session.pairId(), id, request.eventId(), request.version(), request.remoteId(),
                    request.change(), phase, verdictRaw);
        }
        return intentPort.recordObserved(session.workspaceGeneration(), session.judgeEpoch(),
                session.pairId(), id, request.eventId(), request.version(), request.remoteId(),
                request.change(), phase);
    }

    @PostMapping("/judge-bridge/intents/{id}/authorize-submit")
    JudgeBridgeIntentPort.AutoSubmitAuthOutcome authorizeSubmit(@PathVariable UUID id,
                                                                @Valid @RequestBody AuthorizeSubmitRequest request,
                                                                HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);
        if (!security.isAutoSubmitEnabled() || !security.isBackgroundTabEnabled()) {
            throw new Api(403, "autoenvio_desactivado",
                    "El envío automático iniciado desde Algora (G2-A++) está desactivado o carece de autorización G1 vigente.");
        }
        return intentPort.authorizeAutoSubmit(session.workspaceGeneration(), session.judgeEpoch(),
                session.pairId(), id, request.version(), request.problemId(),
                request.language(), request.codeSha256());
    }

    @PostMapping("/judge-bridge/intents/{id}/pre-submit-check")
    JudgeBridgeIntentPort.PreSubmitCheckOutcome preSubmitCheck(@PathVariable UUID id,
                                                               @Valid @RequestBody PreSubmitCheckRequest request,
                                                               HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);
        if (!security.isAutoSubmitEnabled() || !security.isBackgroundTabEnabled()) {
            throw new Api(403, "autoenvio_desactivado",
                    "El envío automático iniciado desde Algora (G2-A++) está desactivado o carece de autorización G1 vigente.");
        }
        var check = intentPort.preSubmitCheck(session.workspaceGeneration(), session.judgeEpoch(),
                session.pairId(), id, request.version());
        if (!check.valid()) return check;
        long deadlineMs = Math.min(check.deadlineMs(), security.autoSubmitDeadline(session).toEpochMilli());
        return new JudgeBridgeIntentPort.PreSubmitCheckOutcome(true, check.state(), check.version(),
                check.observedPhase(), deadlineMs);
    }

    @PostMapping("/judge-bridge/intents/{id}/progress")
    JudgeBridgeIntentPort.ObservedOutcome progress(@PathVariable UUID id,
                                                   @Valid @RequestBody ProgressRequest request,
                                                   HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);
        return intentPort.recordAutoSubmitProgress(session.workspaceGeneration(), session.judgeEpoch(),
                session.pairId(), id, request.eventId(), request.version(),
                request.phase(), request.errorCode(), request.errorMessage());
    }

    @PostMapping("/judge-bridge/unlink")
    ResponseEntity<Void> unlink(@Valid @RequestBody UnlinkRequest request,
                                HttpServletRequest httpRequest) {
        var session = requireSession(httpRequest);
        security.consumeNonce(session, request.nonce());
        security.requireMatchingWorkspace(session);
        security.revokeIfCurrentAndIsolate(session.pairId(), session.workspaceGeneration());
        return ResponseEntity.noContent().build();
    }

    private static void requireVerified(HttpServletRequest request) {
        if (!Boolean.TRUE.equals(request.getAttribute(JudgeBridgeFilter.VERIFIED_BRIDGE_ATTR))) {
            throw new Api(403, "solo_puente", "Ruta exclusiva del puente local.");
        }
    }

    private static JudgeBridgeSecurity.BridgeSessionView requireSession(HttpServletRequest request) {
        requireVerified(request);
        Object attr = request.getAttribute(JudgeBridgeFilter.BRIDGE_SESSION_ATTR);
        if (attr instanceof JudgeBridgeSecurity.BridgeSessionView session) {
            return session;
        }
        throw new Api(401, "no_autorizado", "Sesión del puente requerida.");
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo serializar la respuesta del puente", e);
        }
    }

    private byte[] encodeBytes(Object value) {
        try {
            return json.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo serializar la respuesta del puente", e);
        }
    }
}
