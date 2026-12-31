package es.retolab;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
class JudgeSubmissions implements JudgePollStore, JudgeBridgeIntentPort {
    private static final Logger LOG = LoggerFactory.getLogger(JudgeSubmissions.class);
    static final String JUDGE = "ACEPTA_EL_RETO";
    static final String SEND_URL_PREFIX = "https://aceptaelreto.com/problem/send.php?id=";
    static final int MAX_CODE_BYTES = 65536;
    static final int MAX_POLLS = 8;
    static final Duration INTENT_TTL = Duration.ofMinutes(10);
    static final Pattern ACCOUNT_ID = Pattern.compile("^[1-9][0-9]{0,15}$");
    static final Pattern REMOTE_ID = Pattern.compile("^[1-9][0-9]{0,15}$");
    static final Set<String> TERMINAL_STATES = Set.of("DECLARED", "CANCELED", "EXPIRED", "FAILED");
    static final Set<String> CHANNELS = Set.of("D_PLUS", "BRIDGE");
    static final Set<String> OBSERVED_CHANGES = Set.of("UNKNOWN", "CHANGED", "UNCHANGED");
    static final Set<String> VERDICTS_RAW = Set.of("IQ", "AC", "PE", "WA", "CE", "RTE", "TL", "ML", "OL", "RF", "IR");
    static final Set<String> VERDICTS = Set.of("AC", "WA", "PE", "CE", "RTE", "TLE", "MLE", "RF", "OTRO");
    static final Set<String> METRIC_VERDICTS = Set.of("AC", "PE", "WA");
    static final Set<String> LINK_EVIDENCES = Set.of("OBSERVED_ID", "WS_CONTRASTED");
    static final String PHASE_AUTO_SUBMIT_PREPARED = "AUTO_SUBMIT_PREPARED";
    static final String PHASE_BG_TAB_OPENING = "BG_TAB_OPENING";
    static final String PHASE_FORM_RECOGNIZED = "FORM_RECOGNIZED";
    static final String PHASE_INTEGRITY_VERIFIED = "INTEGRITY_VERIFIED";
    static final String PHASE_AUTO_SUBMIT_AUTHORIZED = "AUTO_SUBMIT_AUTHORIZED";
    static final String PHASE_AUTO_SUBMIT_DISPATCHED = "AUTO_SUBMIT_DISPATCHED";
    static final String PHASE_AUTO_SUBMIT_UNCERTAIN = "AUTO_SUBMIT_UNCERTAIN";
    static final String PHASE_INTERVENTION_REQUIRED = "INTERVENTION_REQUIRED";
    static final Set<String> PRE_AUTH_AUTO_PHASES = Set.of(
            PHASE_AUTO_SUBMIT_PREPARED, PHASE_BG_TAB_OPENING,
            PHASE_FORM_RECOGNIZED, PHASE_INTEGRITY_VERIFIED);
    static final Set<String> POST_AUTH_AUTO_PHASES = Set.of(
            PHASE_AUTO_SUBMIT_AUTHORIZED, PHASE_AUTO_SUBMIT_DISPATCHED);
    static final Set<String> ALL_AUTO_SUBMIT_PHASES = Set.of(
            PHASE_AUTO_SUBMIT_PREPARED, PHASE_BG_TAB_OPENING, PHASE_FORM_RECOGNIZED,
            PHASE_INTEGRITY_VERIFIED, PHASE_AUTO_SUBMIT_AUTHORIZED,
            PHASE_AUTO_SUBMIT_DISPATCHED, PHASE_AUTO_SUBMIT_UNCERTAIN, PHASE_INTERVENTION_REQUIRED);
    private static final String RESERVED_EVENT_PREFIX = "__algora_";
    private static final String AUTO_SUBMIT_MARKER_EVENT = "__algora_auto_submit__";

    record Profile(String judge, String accountId, long epoch, boolean lookupEnabled, OffsetDateTime updatedAt) {}
    record ProfileStatus(boolean configured, String judge, String accountId, long epoch,
                         boolean lookupEnabled, OffsetDateTime updatedAt) {
        static ProfileStatus unconfigured() {
            return new ProfileStatus(false, JUDGE, null, 0L, false, null);
        }

        static ProfileStatus from(Profile profile) {
            return profile == null ? unconfigured()
                    : new ProfileStatus(true, profile.judge(), profile.accountId(), profile.epoch(),
                            profile.lookupEnabled(), profile.updatedAt());
        }
    }
    record UpdateProfile(@NotBlank @Size(max = 16) String accountId, Boolean lookupEnabled) {
        UpdateProfile(String accountId) {
            this(accountId, null);
        }
    }

    record PrepareRequest(@NotNull UUID clientOperationId, UUID revisionId,
                          @Size(max = 65536) String code, Language language,
                          UUID sessionId, @Size(max = 16) String channel,
                          Boolean autoSubmit) {
        PrepareRequest(UUID clientOperationId, UUID revisionId, String code,
                       Language language, UUID sessionId, String channel) {
            this(clientOperationId, revisionId, code, language, sessionId, channel, null);
        }
    }

    record PrepareResult(Intent intent, boolean created) {}

    record ReconcileRequest(@NotNull @Min(1) Long version, @Size(max = 16) String remoteId,
                            Boolean noSubmission) {
        ReconcileRequest(Long version, String remoteId) {
            this(version, remoteId, null);
        }
    }

    record SubmitReceiptRequest(@NotNull @Min(1) Long version, @NotBlank @Size(max = 4096) String receipt) {
        @Override
        public String toString() {
            return "SubmitReceiptRequest[version=" + version + ", receipt=<REDACTED>]";
        }
    }

    record ConfirmRequest(@NotNull @Min(1) Long version, @NotNull UUID clientOperationId,
                          @NotNull Boolean attested, @Size(max = 16) String remoteId,
                          @NotNull Practice.Verdict verdict, @NotNull @PastOrPresent LocalDate date,
                          @NotBlank @Size(max = 250) String reference, UUID sessionId, Boolean close,
                          @Size(max = 4000) String reflection, Boolean autonomous, Boolean scheduleReview,
                          @Size(max = 5) String reviewRating) {}

    record ConfirmResult(Practice.Official official, JudgeLink judgeLink, UUID closedSessionId, String closeReason) {}

    record Intent(UUID id, UUID generation, String judge, int problemId, UUID revisionId, Language language,
                  String codeSha256, int codeBytes, UUID sessionId, UUID clientOperationId, String channel,
                  String expectedAccount, String state, long version, OffsetDateTime preparedAt,
                  OffsetDateTime expiresAt, OffsetDateTime claimedAt, String observedRemoteId,
                  String observedChange, String observedPhase, int pollCount, OffsetDateTime nextPollAt,
                  OffsetDateTime pollStartedAt, OffsetDateTime pollExpiresAt, String remoteEvidence,
                  String remoteVerdictRaw, String remoteVerdict, Integer remoteExecutionMs,
                  Integer remoteMemoryKib, Integer remoteRanking, OffsetDateTime remoteSubmittedAt,
                  String remoteErrorCode, String remoteErrorMessage, UUID confirmOperationId,
                  Long confirmBaseVersion, UUID officialResultId, UUID closedSessionId,
                  String closeReason, OffsetDateTime updatedAt, String sendUrl) {}

    record JudgeLink(UUID officialResultId, String judge, String remoteId, String accountId, int problemId,
                     UUID revisionId, Language language, String channel, String remoteEvidence,
                     String binding, String verdictRaw, String verdict, Integer executionMs,
                     Integer memoryKib, Integer ranking, OffsetDateTime remoteSubmittedAt,
                     OffsetDateTime observedAt, boolean importedHistory) {}

    private record StoredIntent(Intent intent, String confirmFingerprint) {}

    private final Db db;
    private final Practice practice;
    private final Learning learning;
    private final List<WorkspaceResetHook> resetHooks;
    private final boolean serverLookupEnabled;
    private final JudgeOwnership ownership;
    private final JudgeBridgeSessionGuard bridgeSessionGuard;
    private final JudgeReceiptOwnershipStore receiptStore;
    private volatile BridgeControlNotifier controlNotifier;

    JudgeSubmissions(Db db, Practice practice, Learning learning) {
        this(db, practice, learning, List.of(), false, null, null);
    }

    JudgeSubmissions(Db db, Practice practice, Learning learning, List<WorkspaceResetHook> resetHooks) {
        this(db, practice, learning, resetHooks, false, null, null);
    }

    JudgeSubmissions(Db db, Practice practice, Learning learning, List<WorkspaceResetHook> resetHooks,
                     boolean serverLookupEnabled) {
        this(db, practice, learning, resetHooks, serverLookupEnabled, null, null);
    }

    JudgeSubmissions(Db db, Practice practice, Learning learning, List<WorkspaceResetHook> resetHooks,
                     boolean serverLookupEnabled, JudgeOwnership ownership) {
        this(db, practice, learning, resetHooks, serverLookupEnabled, ownership, null);
    }

    JudgeSubmissions(Db db, Practice practice, Learning learning, List<WorkspaceResetHook> resetHooks,
                     boolean serverLookupEnabled, JudgeOwnership ownership,
                     JudgeBridgeSessionGuard bridgeSessionGuard) {
        this(db, practice, learning, resetHooks, serverLookupEnabled, ownership, bridgeSessionGuard, null);
    }

    JudgeSubmissions(Db db, Practice practice, Learning learning, List<WorkspaceResetHook> resetHooks,
                     boolean serverLookupEnabled, JudgeOwnership ownership,
                     JudgeBridgeSessionGuard bridgeSessionGuard,
                     JudgeReceiptOwnershipStore receiptStore) {
        this(db, practice, learning, resetHooks, serverLookupEnabled, ownership, bridgeSessionGuard, receiptStore, null);
    }

    JudgeSubmissions(Db db, Practice practice, Learning learning, List<WorkspaceResetHook> resetHooks,
                     boolean serverLookupEnabled, JudgeOwnership ownership,
                     JudgeBridgeSessionGuard bridgeSessionGuard,
                     JudgeReceiptOwnershipStore receiptStore,
                     BridgeControlNotifier controlNotifier) {
        this.db = db;
        this.practice = practice;
        this.learning = learning;
        this.resetHooks = resetHooks == null ? List.of() : List.copyOf(resetHooks);
        this.serverLookupEnabled = serverLookupEnabled;
        this.ownership = ownership;
        this.bridgeSessionGuard = bridgeSessionGuard;
        this.receiptStore = receiptStore;
        this.controlNotifier = controlNotifier == null ? new BridgeControlNotifier() {} : controlNotifier;
    }

    @Autowired
    JudgeSubmissions(Db db, Practice practice, Learning learning, ObjectProvider<WorkspaceResetHook> resetHooks,
                     @Value("${retolab.judge.lookup-enabled:false}") boolean serverLookupEnabled,
                     ObjectProvider<JudgeOwnership> ownership,
                     ObjectProvider<JudgeReceiptOwnershipStore> receiptStore,
                     JudgeBridgeSessionGuard bridgeSessionGuard) {
        this(db, practice, learning, resetHooks == null ? List.of() : resetHooks.orderedStream().toList(),
                serverLookupEnabled, ownership.getIfAvailable(),
                Objects.requireNonNull(bridgeSessionGuard, "bridgeSessionGuard"),
                receiptStore == null ? null : receiptStore.getIfAvailable(),
                null);
    }

    @Autowired(required = false)
    void setControlNotifier(BridgeControlNotifier controlNotifier) {
        this.controlNotifier = controlNotifier == null ? new BridgeControlNotifier() {} : controlNotifier;
    }

    Profile profile() {
        return db.one("SELECT judge, account_id, epoch, lookup_enabled, updated_at FROM judge_profile WHERE id = 1",
                this::profileRow);
    }

    ProfileStatus profileStatus() {
        return ProfileStatus.from(profile());
    }

    Profile updateProfile(UUID generation, String accountId) {
        return updateProfile(generation, accountId, false);
    }

    Profile updateProfile(UUID generation, String accountId, boolean lookupEnabled) {
        String canonical = requireAccountId(accountId);
        if (lookupEnabled && !hasOwnershipSource()) {
            throw new Api(403, "consulta_desactivada",
                    "La consulta requiere autorización (G1) y una fuente de titularidad del envío.");
        }
        return db.replace(generation, () -> {
            UUID previousGeneration = db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
            Profile existing = db.one("""
                    SELECT judge, account_id, epoch, lookup_enabled, updated_at
                    FROM judge_profile WHERE id = 1 FOR UPDATE
                    """, this::profileRow);
            Profile saved = existing == null
                    ? db.one("""
                            INSERT INTO judge_profile(id, judge, account_id, epoch, lookup_enabled, updated_at)
                            VALUES (1, ?, ?, 1, ?, now())
                            RETURNING judge, account_id, epoch, lookup_enabled, updated_at
                            """, this::profileRow, JUDGE, canonical, lookupEnabled)
                    : db.one("""
                            UPDATE judge_profile
                            SET account_id = ?, epoch = epoch + 1, lookup_enabled = ?, updated_at = now()
                            WHERE id = 1
                            RETURNING judge, account_id, epoch, lookup_enabled, updated_at
                            """, this::profileRow, canonical, lookupEnabled);
            cancelNonTerminalIntents();
            scheduleResetHooks(previousGeneration);
            return saved;
        });
    }

    void deleteProfile(UUID generation) {
        db.replace(generation, () -> {
            UUID previousGeneration = db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
            db.sql.update("DELETE FROM judge_profile WHERE id = 1");
            cancelNonTerminalIntents();
            scheduleResetHooks(previousGeneration);
            return null;
        });
    }

    PrepareResult prepare(int problemId, UUID generation, PrepareRequest request) {
        if (request == null || request.clientOperationId() == null) {
            throw Api.invalid("Indica la clave de operación para preparar el envío.");
        }
        String channel = request.channel() == null ? "D_PLUS" : request.channel();
        if (!CHANNELS.contains(channel)) {
            throw Api.invalid("El canal de envío no es válido.");
        }
        boolean autoSubmitRequested = Boolean.TRUE.equals(request.autoSubmit());
        if (autoSubmitRequested) {
            if (!"BRIDGE".equals(channel)) {
                throw Api.invalid("El envío automático desde Algora requiere el canal BRIDGE.");
            }
            requireAutoSubmitEnabled();
        }
        boolean hasRevision = request.revisionId() != null;
        boolean hasCode = request.code() != null;
        if (hasRevision == hasCode) {
            throw Api.invalid("Indica una revisión existente o el código a preparar, pero no ambos.");
        }
        if (hasCode) {
            Db.checkedText(request.code(), MAX_CODE_BYTES, "El código");
        }
        PrepareResult result = db.write(generation, () -> {
            requireOfficialProblem(problemId);
            requireSessionForProblem(problemId, request.sessionId());
            UUID effectiveGeneration = currentGeneration();

            db.sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                    (r, n) -> null, effectiveGeneration + ":" + request.clientOperationId());

            StoredIntent existing = findByOperation(effectiveGeneration, request.clientOperationId());
            if (existing != null) {
                return replayPrepared(existing.intent(), problemId, request, channel);
            }

            UUID activePairId = null;
            if ("BRIDGE".equals(channel) && bridgeSessionGuard != null) {
                activePairId = bridgeSessionGuard.activePairId(effectiveGeneration)
                        .orElseThrow(() -> new Api(409, "puente_no_emparejado",
                                "Empareja la extensión Algora Judge Bridge en Ajustes antes de preparar un envío asistido."));
                if (autoSubmitRequested) {
                    requireAutoSubmitEnabled();
                }
            }

            if (autoSubmitRequested) {
                db.sql.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                        (r, n) -> null, effectiveGeneration + ":auto-submit:" + problemId);
                if (!blockingAutoSubmit(problemId, effectiveGeneration).isEmpty()) {
                    throw new Api(409, "envio_auto_en_curso",
                            "Ya hay un envío automático pendiente para este problema. Revisa el intento existente.");
                }
            }

            UUID revisionId;
            Language language;
            byte[] codeBytes;
            if (hasRevision) {
                Practice.Revision rev = practice.revision(problemId, request.revisionId());
                if (request.language() != null && request.language() != rev.language()) {
                    throw Api.invalid("El lenguaje indicado no coincide con el de la revisión.");
                }
                Db.checkedText(rev.code(), MAX_CODE_BYTES, "El código");
                revisionId = rev.id();
                language = rev.language();
                codeBytes = rev.code().getBytes(StandardCharsets.UTF_8);
            } else {
                language = Language.orJava(request.language());
                codeBytes = request.code().getBytes(StandardCharsets.UTF_8);
                Practice.Revision created = practice.addRevision(problemId, language, request.code(),
                        "Envío al juez", "MANUAL", null);
                revisionId = created.id();
            }
            String sha256 = Db.hash(codeBytes);
            String expectedAccount = db.one("SELECT account_id FROM judge_profile WHERE id = 1",
                    (r, n) -> r.getString(1));
            String initialPhase = autoSubmitRequested ? PHASE_AUTO_SUBMIT_PREPARED : null;

            Intent inserted = db.one("""
                    INSERT INTO judge_intent(generation, judge, problem_id, revision_id, language,
                        code_sha256, code_bytes, session_id, client_operation_id, channel,
                        expected_account, state, observed_phase, version, prepared_at, expires_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PREPARED', ?, 1,
                        statement_timestamp(), statement_timestamp() + interval '10 minutes', statement_timestamp())
                    ON CONFLICT (generation, client_operation_id) DO NOTHING
                    RETURNING *
                    """, this::intentRow, effectiveGeneration, JUDGE, problemId, revisionId, language.name(),
                    sha256, codeBytes.length, request.sessionId(), request.clientOperationId(),
                    channel, expectedAccount, initialPhase);
            if (inserted != null) {
                if (autoSubmitRequested) {
                    requireAutoSubmitEnabled();
                    db.sql.update("""
                            INSERT INTO judge_intent_event(intent_id, event_id, received_at)
                            VALUES (?, ?, statement_timestamp())
                            ON CONFLICT (intent_id, event_id) DO NOTHING
                            """, inserted.id(), AUTO_SUBMIT_MARKER_EVENT);
                }
                if (activePairId != null && !bridgeSessionGuard.bindPreparedIntent(activePairId, inserted.id())) {
                    throw new Api(409, "puente_no_emparejado",
                            "La sesión del puente cambió durante la preparación. Vuelve a emparejar.");
                }
                if (autoSubmitRequested) {
                    requireAutoSubmitEnabled();
                }
                return new PrepareResult(inserted, true);
            }
            StoredIntent raced = findByOperation(effectiveGeneration, request.clientOperationId());
            if (raced == null) {
                throw Api.conflict("Ya hay una preparación con esa clave de operación en curso.");
            }
            return replayPrepared(raced.intent(), problemId, request, channel);
        });
        if ("BRIDGE".equals(channel) && "PREPARED".equals(result.intent().state())) {
            controlNotifier.notifyWakePending(result.intent().id(), problemId);
        }
        return result;
    }

    Intent get(UUID intentId) {
        Intent intent = db.one("SELECT * FROM judge_intent WHERE id = ?", this::intentRow, intentId);
        if (intent == null) throw Api.missing("No existe ese intento de envío.");
        return intent;
    }

    List<Intent> listByProblem(int problemId, int page) {
        if (page < 0 || page > 40000) throw Api.invalid("La página no es válida.");
        return db.sql.query("""
                SELECT * FROM judge_intent WHERE problem_id = ?
                ORDER BY prepared_at DESC, id LIMIT 30 OFFSET ?
                """, this::intentRow, problemId, page * 30L);
    }

    List<Intent> blockingAutoSubmit(int problemId, UUID generation) {
        return db.sql.query("""
                SELECT * FROM judge_intent
                WHERE generation = ? AND problem_id = ? AND channel = 'BRIDGE'
                  AND (
                    (state IN ('PREPARED', 'CLAIMED')
                      AND observed_phase IN ('AUTO_SUBMIT_PREPARED', 'BG_TAB_OPENING',
                          'FORM_RECOGNIZED', 'INTEGRITY_VERIFIED')
                      AND expires_at > statement_timestamp())
                    OR (state = 'CLAIMED' AND observed_phase IN
                        ('AUTO_SUBMIT_AUTHORIZED', 'AUTO_SUBMIT_DISPATCHED'))
                    OR (state = 'RECONCILE' AND observed_phase IN
                        ('AUTO_SUBMIT_AUTHORIZED', 'AUTO_SUBMIT_DISPATCHED', 'AUTO_SUBMIT_UNCERTAIN'))
                  )
                ORDER BY prepared_at, id LIMIT 1
                """, this::intentRow, generation, problemId);
    }

    List<Intent> blockingAutoSubmit(int problemId) {
        return blockingAutoSubmit(problemId, currentGeneration());
    }

    Intent reconcile(UUID intentId, UUID generation, ReconcileRequest request) {
        if (request == null || request.version() == null || request.version() < 1) {
            throw Api.invalid("Indica la versión actual del intento.");
        }
        boolean noSubmission = Boolean.TRUE.equals(request.noSubmission());
        if (noSubmission && request.remoteId() != null) {
            throw Api.invalid("La conciliación sin envío no admite un identificador remoto.");
        }
        String remoteId = noSubmission ? null : requireRemoteId(request.remoteId());
        return db.write(generation, () -> {
            lockAdmissionParents();
            StoredIntent locked = lockIntent(intentId);
            Intent intent = locked.intent();
            requireSameGeneration(intent);
            if (intent.version() != request.version()) {
                throw Api.conflict("El intento cambió en otra pestaña o proceso. Recarga antes de conciliar.");
            }
            boolean postAuthClaimed = "CLAIMED".equals(intent.state())
                    && intent.observedPhase() != null
                    && POST_AUTH_AUTO_PHASES.contains(intent.observedPhase())
                    && (!intent.expiresAt().isAfter(db.snapshotTime())
                        || (bridgeSessionGuard != null
                            && bridgeSessionGuard.activePairId(intent.generation())
                                .map(pairId -> !bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId))
                                .orElse(true)));
            if (!Set.of("PREPARED", "RECONCILE", "CANDIDATE").contains(intent.state()) && !postAuthClaimed) {
                throw Api.conflict("El intento no admite conciliación manual en estado " + intent.state() + ".");
            }
            if (noSubmission) {
                if ((!postAuthClaimed && !isUncertainAutoSubmit(intent)) || intent.observedRemoteId() != null) {
                    throw Api.conflict("El intento no admite cerrar la conciliación sin un envío.");
                }
                return db.one("""
                        UPDATE judge_intent
                        SET state = 'CANCELED', version = version + 1,
                            remote_error_code = 'no_submission_attested',
                            remote_error_message = NULL, updated_at = statement_timestamp()
                        WHERE id = ?
                        RETURNING *
                        """, this::intentRow, intentId);
            }
            boolean lookupEnabled = owns(intent, remoteId)
                    && !scopeStateReadOnly(db.snapshotTime().toInstant()).stopped();
            String nextState = lookupEnabled ? "POLLING" : "CANDIDATE";
            return db.one("""
                    UPDATE judge_intent
                    SET state = ?,
                        observed_remote_id = ?,
                        observed_change = 'UNKNOWN',
                        remote_evidence = CASE
                            WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN 'OBSERVED_ID'
                            WHEN remote_evidence = 'NONE' THEN 'OBSERVED_ID'
                            ELSE remote_evidence
                        END,
                        remote_verdict_raw = CASE WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_verdict_raw END,
                        remote_verdict = CASE WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_verdict END,
                        remote_execution_ms = CASE WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_execution_ms END,
                        remote_memory_kib = CASE WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_memory_kib END,
                        remote_ranking = CASE WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_ranking END,
                        remote_submitted_at = CASE WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_submitted_at END,
                        observed_phase = CASE
                            WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text)
                              OR observed_phase IN ('AUTO_SUBMIT_UNCERTAIN', 'INTERVENTION_REQUIRED',
                                  'AUTO_SUBMIT_AUTHORIZED', 'AUTO_SUBMIT_DISPATCHED')
                            THEN NULL
                            ELSE observed_phase
                        END,
                        remote_error_code = CASE
                            WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text)
                              OR observed_phase IN ('AUTO_SUBMIT_UNCERTAIN', 'INTERVENTION_REQUIRED',
                                  'AUTO_SUBMIT_AUTHORIZED', 'AUTO_SUBMIT_DISPATCHED')
                            THEN NULL
                            ELSE remote_error_code
                        END,
                        remote_error_message = CASE
                            WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text)
                              OR observed_phase IN ('AUTO_SUBMIT_UNCERTAIN', 'INTERVENTION_REQUIRED',
                                  'AUTO_SUBMIT_AUTHORIZED', 'AUTO_SUBMIT_DISPATCHED')
                            THEN NULL
                            ELSE remote_error_message
                        END,
                        next_poll_at = CASE WHEN ? THEN statement_timestamp() ELSE NULL END,
                        poll_started_at = CASE WHEN ? THEN COALESCE(poll_started_at, statement_timestamp()) ELSE poll_started_at END,
                        poll_expires_at = CASE WHEN ? THEN COALESCE(poll_expires_at, statement_timestamp() + interval '5 minutes') ELSE poll_expires_at END,
                        version = version + 1,
                        updated_at = statement_timestamp()
                    WHERE id = ? AND version = ?
                    RETURNING *
                    """, this::intentRow, nextState, remoteId,
                    remoteId, remoteId, remoteId, remoteId, remoteId, remoteId, remoteId,
                    remoteId, remoteId, remoteId,
                    lookupEnabled, lookupEnabled, lookupEnabled,
                    intentId, request.version());
        });
    }

    private static boolean isUncertainAutoSubmit(Intent intent) {
        return "RECONCILE".equals(intent.state()) && intent.observedPhase() != null
                && (POST_AUTH_AUTO_PHASES.contains(intent.observedPhase())
                    || PHASE_AUTO_SUBMIT_UNCERTAIN.equals(intent.observedPhase()));
    }

    ConfirmResult confirm(UUID intentId, UUID generation, ConfirmRequest request) {
        if (request == null || !Boolean.TRUE.equals(request.attested())) {
            throw Api.invalid("Debes confirmar que revisaste el veredicto en Acepta el Reto.");
        }
        if (request.clientOperationId() == null || request.version() == null || request.version() < 1) {
            throw Api.invalid("Indica la versión y la clave de operación para confirmar.");
        }
        String remoteId = request.remoteId() == null ? null : requireRemoteId(request.remoteId());
        Db.checkedText(request.reference(), 1000, "La referencia");
        Db.checkedText(request.reflection(), 16000, "La reflexión");
        Learning.parseReviewRating(request.reviewRating());

        return db.write(generation, () -> {
            StoredIntent locked = lockIntent(intentId);
            Intent intent = locked.intent();
            requireSameGeneration(intent);

            UUID effectiveSessionId = request.sessionId() != null ? request.sessionId() : intent.sessionId();
            String fingerprint = confirmFingerprint(intentId, request, intent.revisionId(), remoteId, effectiveSessionId);

            if ("DECLARED".equals(intent.state())
                    && Objects.equals(intent.confirmOperationId(), request.clientOperationId())
                    && Objects.equals(intent.confirmBaseVersion(), request.version())) {
                if (!Objects.equals(locked.confirmFingerprint(), fingerprint)) {
                    throw Api.conflict("Esa confirmación ya se registró con otros datos.");
                }
                Practice.Official official = practice.officialById(intent.problemId(), intent.officialResultId());
                JudgeLink link = judgeLinkByOfficial(intent.officialResultId());
                return new ConfirmResult(official, link, intent.closedSessionId(), intent.closeReason());
            }

            if (TERMINAL_STATES.contains(intent.state())) {
                throw Api.conflict("El intento ya está en un estado terminal (" + intent.state() + ").");
            }
            if (intent.version() != request.version()) {
                throw Api.conflict("El intento cambió. Recarga antes de confirmar.");
            }

            if (request.verdict() == Practice.Verdict.AC && effectiveSessionId != null) {
                requireSessionForProblem(intent.problemId(), effectiveSessionId);
                Learning.Session session = learning.lockSession(effectiveSessionId);
                if (Boolean.FALSE.equals(request.close())
                        && session.finishedAt() == null && session.pausedAt() == null) {
                    throw Api.conflict("Tienes una sesión abierta para este reto; debes cerrarla al confirmar un AC o pausarla antes.");
                }
            }

            Practice.Declare declare = new Practice.Declare(
                    intent.revisionId(), request.verdict(), request.date(), request.reference(),
                    request.clientOperationId(), effectiveSessionId, null,
                    request.reflection(), request.autonomous(), request.scheduleReview(), request.reviewRating());
            Learning.OfficialDeclareResult declared = learning.declareOfficialWithCloseStatus(
                    intent.problemId(), generation, declare);

            JudgeLink link = null;
            if (remoteId != null) {
                link = insertJudgeLink(intent, declared.official(), remoteId, request.verdict());
            }

            db.sql.update("""
                    UPDATE judge_intent
                    SET state = 'DECLARED', version = version + 1,
                        lease_owner = NULL, lease_until = NULL, next_poll_at = NULL,
                        confirm_operation_id = ?, confirm_base_version = ?, confirm_fingerprint = ?,
                        official_result_id = ?, closed_session_id = ?, close_reason = ?,
                        updated_at = statement_timestamp()
                    WHERE id = ?
                    """, request.clientOperationId(), request.version(), fingerprint,
                    declared.official().id(), declared.closedSessionId(), declared.closeReason(), intentId);

            return new ConfirmResult(declared.official(), link, declared.closedSessionId(), declared.closeReason());
        });
    }

    Intent submitOwnershipReceipt(UUID intentId, UUID generation, SubmitReceiptRequest request) {
        if (receiptStore == null || !receiptStore.isActive()) {
            throw new Api(403, "recibos_desactivados",
                    "La verificación de recibos firmados está desactivada hasta acuerdo del operador (G1).");
        }
        if (request == null || request.version() == null || request.version() < 1
                || request.receipt() == null || request.receipt().isBlank()) {
            throw Api.invalid("Indica la versión actual del intento y el recibo firmado.");
        }
        return db.write(generation, () -> {
            lockAdmissionParents();
            StoredIntent locked = lockIntent(intentId);
            Intent intent = locked.intent();
            requireSameGeneration(intent);
            if (intent.version() != request.version()) {
                throw Api.conflict("El intento cambió en otra pestaña o proceso. Recarga antes de acreditar titularidad.");
            }
            if (!Set.of("CANDIDATE", "RECONCILE").contains(intent.state())) {
                throw Api.conflict("El intento no admite recibo de titularidad en estado " + intent.state() + ".");
            }
            if (intent.observedRemoteId() == null) {
                throw new Api(409, "envio_sin_id",
                        "El intento todavía no tiene un identificador remoto observado.");
            }
            Profile currentProfile = profile();
            Instant now = db.snapshotTime().toInstant();
            if (currentProfile == null || !currentProfile.lookupEnabled()) {
                throw new Api(403, "consulta_desactivada",
                        "Activa la consulta automática en el perfil antes de acreditar el recibo.");
            }
            if (!hasOwnershipSource()) {
                throw new Api(403, "consulta_desactivada",
                        "La consulta automática está desactivada en el servidor (G1).");
            }
            if (scopeStateReadOnly(now).stopped()) {
                throw new Api(409, "ambito_detenido",
                        "Las consultas automáticas están detenidas por HTTP 403/429. El recibo no se ha consumido.");
            }
            if (intent.pollCount() >= MAX_POLLS
                    || (intent.pollExpiresAt() != null && !now.isBefore(intent.pollExpiresAt().toInstant()))) {
                throw new Api(409, "quota_exhausted",
                        "Se agotó el presupuesto o la ventana de consulta de este envío. El recibo no se ha consumido.");
            }
            JudgeReceiptOwnershipStore.StoredProof stored =
                    receiptStore.registerVerifiedReceipt(intent, currentProfile, request.receipt().trim());
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status != STATUS_COMMITTED) {
                            receiptStore.revokeIntent(intentId, stored);
                        }
                    }
                });
            }

            Instant cappedExpiry = stored.expiresAt();
            Instant defaultWindow = now.plus(Duration.ofMinutes(5));
            if (defaultWindow.isBefore(cappedExpiry)) {
                cappedExpiry = defaultWindow;
            }
            if (intent.pollExpiresAt() != null && intent.pollExpiresAt().toInstant().isBefore(cappedExpiry)) {
                cappedExpiry = intent.pollExpiresAt().toInstant();
            }
            OffsetDateTime effectiveExpiry = OffsetDateTime.ofInstant(cappedExpiry, ZoneOffset.UTC);
            return db.one("""
                    UPDATE judge_intent
                    SET state = 'POLLING',
                        next_poll_at = statement_timestamp(),
                        poll_started_at = COALESCE(poll_started_at, statement_timestamp()),
                        poll_expires_at = ?,
                        remote_error_code = NULL,
                        remote_error_message = NULL,
                        version = version + 1,
                        updated_at = statement_timestamp()
                    WHERE id = ? AND version = ?
                    RETURNING *
                    """, this::intentRow, effectiveExpiry, intentId, request.version());
        });
    }

    Intent cancel(UUID intentId, UUID generation) {
        return db.write(generation, () -> {
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (TERMINAL_STATES.contains(intent.state())) {
                throw Api.conflict("El intento ya está en estado terminal (" + intent.state() + ").");
            }
            if ("CLAIMED".equals(intent.state())
                    && intent.observedPhase() != null
                    && POST_AUTH_AUTO_PHASES.contains(intent.observedPhase())) {
                throw new Api(409, "envio_ya_autorizado",
                        "El envío ya fue autorizado o despachado al juez; comprueba su estado en ¡Acepta el reto! antes de volver a enviar.");
            }
            if (isUncertainAutoSubmit(intent)) {
                throw new Api(409, "envio_ya_autorizado", "Concilia el intento tras comprobar el historial del juez.");
            }
            Intent canceled = db.one("""
                    UPDATE judge_intent
                    SET state = 'CANCELED', version = version + 1,
                        lease_owner = NULL, lease_until = NULL, next_poll_at = NULL,
                        updated_at = statement_timestamp()
                    WHERE id = ?
                    RETURNING *
                    """, this::intentRow, intentId);
            if (receiptStore != null) {
                receiptStore.revokeIntent(intentId);
            }
            return canceled;
        });
    }

    List<JudgeLink> officialLinks(int problemId) {
        return db.sql.query("""
                SELECT * FROM judge_link WHERE problem_id = ?
                ORDER BY observed_at DESC, official_result_id
                """, this::judgeLinkRow, problemId);
    }

    // ---- JudgePollStore ----

    @Override
    public boolean hasOwnershipSource() {
        if (!serverLookupEnabled || ownership == null) {
            return false;
        }
        if (ownership instanceof JudgeReceiptOwnershipStore store) {
            return store.isActive();
        }
        return true;
    }

    private Optional<Language> verifyOwnershipLocked(Intent intent, String remoteId,
                                                     PollTask taskConstraint, Instant checkExpiryAt) {
        if (!hasOwnershipSource() || intent == null || remoteId == null || intent.expectedAccount() == null) {
            return Optional.empty();
        }
        Profile current = profile();
        if (current == null || !current.lookupEnabled() || !current.judge().equals(intent.judge())
                || !current.accountId().equals(intent.expectedAccount())
                || !intent.generation().equals(currentGeneration())) {
            return Optional.empty();
        }
        if (checkExpiryAt != null && intent.pollExpiresAt() != null
                && !checkExpiryAt.isBefore(intent.pollExpiresAt().toInstant())) {
            return Optional.empty();
        }
        var expected = new JudgeOwnership.Proof(intent.id(), intent.generation(), intent.judge(),
                current.epoch(), current.accountId(), remoteId, intent.problemId(), intent.language());
        final JudgeOwnership.Proof first;
        try {
            first = ownership.find(intent.id());
        } catch (RuntimeException unavailable) {
            // Una fuente local no disponible no autoriza HTTP ni debe dejar un turno huérfano.
            return Optional.empty();
        }
        if (!expected.equals(first)) {
            return Optional.empty();
        }
        return db.transaction(() -> {
            // Serializar la admisión contra cambios de espacio, perfil, intento o parada 403/429.
            UUID lockedGen = db.sql.queryForObject("SELECT generation FROM workspace FOR SHARE", UUID.class);
            if (!expected.generation().equals(lockedGen)) return Optional.empty();
            Profile lockedProfile = db.one("""
                    SELECT judge, account_id, epoch, lookup_enabled, updated_at
                    FROM judge_profile WHERE id = 1 FOR SHARE
                    """, this::profileRow);
            if (lockedProfile == null || !lockedProfile.lookupEnabled()
                    || !lockedProfile.judge().equals(expected.judge())
                    || lockedProfile.epoch() != expected.profileEpoch()
                    || !lockedProfile.accountId().equals(expected.accountId())) {
                return Optional.empty();
            }
            PollScopeState lockedScope = db.one("""
                    SELECT stopped, http_status, blocked_until, reason
                    FROM judge_poll_scope WHERE judge = ? FOR SHARE
                    """, (rs, ignored) -> {
                boolean stopped = rs.getBoolean("stopped");
                Integer status = rs.getObject("http_status", Integer.class);
                OffsetDateTime until = rs.getObject("blocked_until", OffsetDateTime.class);
                return new PollScopeState(stopped, status, until == null ? null : until.toInstant(),
                        rs.getString("reason"));
            }, expected.judge());
            Instant now = checkExpiryAt != null ? checkExpiryAt : Instant.now();
            if (lockedScope != null && lockedScope.stopped()
                    && (lockedScope.blockedUntil() == null || now.isBefore(lockedScope.blockedUntil()))) {
                return Optional.empty();
            }
            Intent lockedIntent = taskConstraint == null
                    ? db.one("SELECT * FROM judge_intent WHERE id = ? FOR SHARE",
                            this::intentRow, expected.intentId())
                    : db.one("""
                            SELECT * FROM judge_intent
                            WHERE id = ? AND generation = ? AND version = ? AND state = 'POLLING'
                              AND observed_remote_id = ? AND expected_account = ? AND problem_id = ?
                              AND lease_owner = ? AND lease_until > statement_timestamp()
                            FOR SHARE
                            """, this::intentRow, taskConstraint.intentId(), taskConstraint.generation(),
                            taskConstraint.version(), taskConstraint.remoteId(), taskConstraint.expectedAccount(),
                            taskConstraint.problemId(), taskConstraint.leaseOwner());
            if (lockedIntent == null
                    || !expected.generation().equals(lockedIntent.generation())
                    || !expected.judge().equals(lockedIntent.judge())
                    || !expected.accountId().equals(lockedIntent.expectedAccount())
                    || expected.problemId() != lockedIntent.problemId()
                    || expected.language() != lockedIntent.language()) {
                return Optional.empty();
            }
            if (checkExpiryAt != null && lockedIntent.pollExpiresAt() != null
                    && !checkExpiryAt.isBefore(lockedIntent.pollExpiresAt().toInstant())) {
                return Optional.empty();
            }
            final JudgeOwnership.Proof second;
            try {
                second = ownership.find(expected.intentId());
            } catch (RuntimeException unavailable) {
                return Optional.empty();
            }
            return expected.equals(second) ? Optional.of(expected.language()) : Optional.empty();
        });
    }

    private boolean owns(Intent intent, String remoteId) {
        return verifyOwnershipLocked(intent, remoteId, null, null).isPresent();
    }

    @Override
    public Optional<Language> authorizedLanguage(PollTask task) {
        return admitBeforeTransport(task, null);
    }

    @Override
    public Optional<Language> admitBeforeTransport(PollTask task, Instant now) {
        Intent intent = db.one("""
                SELECT * FROM judge_intent
                WHERE id = ? AND generation = ? AND version = ? AND state = 'POLLING'
                  AND observed_remote_id = ? AND expected_account = ? AND problem_id = ?
                  AND lease_owner = ? AND lease_until > statement_timestamp()
                  AND NOT EXISTS (SELECT 1 FROM judge_poll_scope s WHERE s.judge = judge_intent.judge AND s.stopped)
                """, this::intentRow, task.intentId(), task.generation(), task.version(), task.remoteId(),
                task.expectedAccount(), task.problemId(), task.leaseOwner());
        if (intent == null) {
            return Optional.empty();
        }
        return verifyOwnershipLocked(intent, task.remoteId(), task, now);
    }

    private void lockAdmissionParents() {
        db.sql.query("SELECT generation FROM workspace FOR SHARE", (rs, i) -> rs.getObject(1));
        db.sql.query("SELECT id FROM judge_profile WHERE id = 1 FOR SHARE", (rs, i) -> rs.getInt(1));
        db.sql.query("SELECT judge FROM judge_poll_scope WHERE judge = ? FOR SHARE", (rs, i) -> rs.getString(1), JUDGE);
    }

    @Override
    public Optional<PollTask> reserveDispatch(String owner, Duration lease, UUID ticket, Instant now) {
        var quota = new JudgeRequestQuota(db);
        return db.transaction(() -> {
            if (!quota.reserve(ticket, now, false)) return Optional.empty();
            // Orden global de bloqueos antes de tocar judge_intent: workspace -> judge_profile -> judge_poll_scope -> judge_intent.
            lockAdmissionParents();
            // Una cola larga puede agotar la ventana sin que ningún worker llegue a reclamar la fila.
            db.sql.update("""
                    UPDATE judge_intent
                    SET state = 'RECONCILE', lease_owner = NULL, lease_until = NULL, next_poll_at = NULL,
                        version = version + 1, updated_at = statement_timestamp()
                    WHERE state = 'POLLING' AND next_poll_at <= statement_timestamp()
                      AND (lease_until IS NULL OR lease_until <= statement_timestamp())
                      AND (poll_expires_at <= statement_timestamp() OR poll_count >= ?)
                    """, MAX_POLLS);
            PollTask task = claimNextDue(owner, lease).orElse(null);
            if (task == null) {
                quota.cancelBeforeSend(ticket);
                return Optional.empty();
            }
            // También se pueden encontrar filas POLLING antiguas o una autorización revocada.
            if (admitBeforeTransport(task, now).isEmpty()) {
                db.sql.update("""
                        UPDATE judge_intent SET state = 'RECONCILE', lease_owner = NULL, lease_until = NULL,
                            next_poll_at = NULL, poll_count = poll_count - 1, remote_error_code = ?,
                            remote_error_message = 'No se pudo acreditar la titularidad antes de consultar.'
                        WHERE id = ?
                        """, task.expectedAccount() == null ? "account_unavailable" : "ownership_unverified",
                        task.intentId());
                quota.cancelBeforeSend(ticket);
                return Optional.empty();
            }
            var budget = task.pollExpiresAt() != null && !now.isBefore(task.pollExpiresAt().toInstant())
                    ? null : quota.spend(task.remoteId(), now, task.pollExpiresAt());
            if (budget == null) {
                // La reserva local aún no se ha confirmado: no contabilizar un GET rechazado.
                db.sql.update("""
                        UPDATE judge_intent SET state = 'RECONCILE', lease_owner = NULL, lease_until = NULL,
                            next_poll_at = NULL, poll_count = poll_count - 1, remote_error_code = 'quota_exhausted',
                            remote_error_message = 'Se agotó el presupuesto o la ventana de consulta de este envío.'
                        WHERE id = ?
                        """, task.intentId());
                quota.cancelBeforeSend(ticket);
                return Optional.empty();
            }
            var deadline = task.pollExpiresAt() == null || budget.expiresAt().isBefore(task.pollExpiresAt())
                    ? budget.expiresAt() : task.pollExpiresAt();
            return Optional.of(new PollTask(task.intentId(), task.generation(), task.problemId(), task.remoteId(),
                    task.expectedAccount(), task.version(), Math.max(task.pollCount(), budget.used()),
                    task.pollStartedAt(), deadline, owner, task.leaseUntil()));
        });
    }

    @Override
    public void finishDispatch(UUID ticket, Instant now, Duration interval) {
        new JudgeRequestQuota(db).finish(ticket, now, interval, true);
    }

    Optional<PollTask> claimNextDue(String owner, Duration lease) {
        if (owner == null || owner.isBlank() || owner.length() > 80) {
            throw Api.invalid("El propietario del lease no es válido.");
        }
        if (lease == null || lease.isNegative() || lease.isZero()) {
            throw Api.invalid("La duración del lease debe ser positiva.");
        }
        long leaseMillis = lease.toMillis();
        if (leaseMillis <= 0) leaseMillis = 1;
        PollTask claimed = db.one("""
                WITH candidate AS (
                    SELECT id FROM judge_intent
                    WHERE state = 'POLLING'
                      AND next_poll_at IS NOT NULL
                      AND next_poll_at <= statement_timestamp()
                      AND (lease_until IS NULL OR lease_until <= statement_timestamp())
                      AND (poll_expires_at IS NULL OR poll_expires_at > statement_timestamp())
                      AND poll_count < ?
                      AND observed_remote_id IS NOT NULL
                      AND NOT EXISTS (
                          SELECT 1 FROM judge_poll_scope s
                          WHERE s.judge = judge_intent.judge AND s.stopped
                      )
                    ORDER BY next_poll_at ASC, prepared_at ASC
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                )
                UPDATE judge_intent j
                SET lease_owner = ?,
                    lease_until = statement_timestamp() + (? * interval '1 millisecond'),
                    poll_count = j.poll_count + 1,
                    version = j.version + 1,
                    updated_at = statement_timestamp()
                FROM candidate
                WHERE j.id = candidate.id
                RETURNING j.id, j.generation, j.problem_id, j.observed_remote_id, j.expected_account,
                    j.version, j.poll_count, j.poll_started_at, j.poll_expires_at, j.lease_owner, j.lease_until
                """, (row, ignored) -> new PollTask(
                row.getObject("id", UUID.class), row.getObject("generation", UUID.class),
                row.getInt("problem_id"), row.getString("observed_remote_id"),
                row.getString("expected_account"), row.getLong("version"), row.getInt("poll_count"),
                row.getObject("poll_started_at", OffsetDateTime.class),
                row.getObject("poll_expires_at", OffsetDateTime.class),
                row.getString("lease_owner"), row.getObject("lease_until", OffsetDateTime.class)),
                MAX_POLLS, owner, leaseMillis);
        return Optional.ofNullable(claimed);
    }

    @Override
    public boolean recordPollResult(UUID intentId, long expectedVersion, String leaseOwner, PollResult result,
                                    boolean terminal, OffsetDateTime nextPollAt) {
        if (result == null) throw Api.invalid("Falta el resultado de la consulta.");
        if (result.verdictRaw() != null && !VERDICTS_RAW.contains(result.verdictRaw())) {
            throw Api.invalid("Veredicto remoto bruto no reconocido.");
        }
        if (result.verdict() != null && !VERDICTS.contains(result.verdict())) {
            throw Api.invalid("Veredicto remoto no reconocido.");
        }
        if (result.remoteEvidence() != null && !LINK_EVIDENCES.contains(result.remoteEvidence())) {
            throw Api.invalid("Nivel de evidencia remota no válido.");
        }
        if (result.ranking() != null && !"AC".equals(result.verdict())) {
            throw Api.invalid("El ranking solo es válido con veredicto AC.");
        }
        if ((result.executionMs() != null || result.memoryKib() != null)
                && (result.verdict() == null || !METRIC_VERDICTS.contains(result.verdict()))) {
            throw Api.invalid("Las métricas de ejecución solo se admiten en AC, PE o WA.");
        }
        String evidence = result.remoteEvidence() == null ? "OBSERVED_ID" : result.remoteEvidence();
        String phase = truncate(result.observedPhase(), 40);
        boolean endPolling = terminal || nextPollAt == null;
        int updated = db.sql.update("""
                UPDATE judge_intent
                SET state = CASE
                        WHEN ? THEN CASE WHEN CAST(? AS text) IS NOT NULL THEN 'OBSERVED' ELSE 'RECONCILE' END
                        WHEN poll_count >= ? THEN CASE WHEN CAST(? AS text) IS NOT NULL THEN 'OBSERVED' ELSE 'RECONCILE' END
                        WHEN poll_expires_at IS NOT NULL AND CAST(? AS timestamptz) >= poll_expires_at
                            THEN CASE WHEN CAST(? AS text) IS NOT NULL THEN 'OBSERVED' ELSE 'RECONCILE' END
                        ELSE 'POLLING'
                    END,
                    next_poll_at = CASE
                        WHEN ? OR poll_count >= ? OR (poll_expires_at IS NOT NULL AND CAST(? AS timestamptz) >= poll_expires_at)
                            THEN NULL::timestamptz
                        ELSE CAST(? AS timestamptz)
                    END,
                    lease_owner = NULL,
                    lease_until = NULL,
                    remote_evidence = ?,
                    remote_verdict_raw = ?,
                    remote_verdict = ?,
                    remote_execution_ms = ?,
                    remote_memory_kib = ?,
                    remote_ranking = ?,
                    remote_submitted_at = ?,
                    observed_phase = COALESCE(?, observed_phase),
                    remote_error_code = NULL,
                    remote_error_message = NULL,
                    version = version + 1,
                    updated_at = statement_timestamp()
                WHERE id = ? AND version = ? AND state = 'POLLING'
                  AND lease_owner = ? AND lease_until > statement_timestamp()
                """, endPolling, result.verdict(), MAX_POLLS, result.verdict(), nextPollAt, result.verdict(),
                endPolling, MAX_POLLS, nextPollAt, nextPollAt,
                evidence, result.verdictRaw(), result.verdict(),
                result.executionMs(), result.memoryKib(), result.ranking(),
                result.remoteSubmittedAt(), phase,
                intentId, expectedVersion, leaseOwner);
        return updated == 1;
    }

    @Override
    public boolean recordPollError(UUID intentId, long expectedVersion, String leaseOwner,
                                   String errorCode, String errorMessage,
                                   boolean exhausted, OffsetDateTime nextPollAt) {
        String code = truncate(errorCode, 60);
        String msg = truncate(errorMessage, 300);
        boolean stop = exhausted || nextPollAt == null;
        int updated = db.sql.update("""
                UPDATE judge_intent
                SET state = CASE
                        WHEN ? OR poll_count >= ?
                             OR (poll_expires_at IS NOT NULL AND (poll_expires_at <= statement_timestamp() OR CAST(? AS timestamptz) >= poll_expires_at))
                        THEN 'RECONCILE'
                        ELSE 'POLLING'
                    END,
                    next_poll_at = CASE
                        WHEN ? OR poll_count >= ?
                             OR (poll_expires_at IS NOT NULL AND (poll_expires_at <= statement_timestamp() OR CAST(? AS timestamptz) >= poll_expires_at))
                        THEN NULL::timestamptz
                        ELSE CAST(? AS timestamptz)
                    END,
                    lease_owner = NULL,
                    lease_until = NULL,
                    remote_error_code = ?,
                    remote_error_message = ?,
                    version = version + 1,
                    updated_at = statement_timestamp()
                WHERE id = ? AND version = ? AND state = 'POLLING'
                  AND lease_owner = ? AND lease_until > statement_timestamp()
                """, stop, MAX_POLLS, nextPollAt,
                stop, MAX_POLLS, nextPollAt, nextPollAt,
                code, msg, intentId, expectedVersion, leaseOwner);
        return updated == 1;
    }

    @Override
    public int recoverExpiredLeases() {
        int exhausted = db.sql.update("""
                UPDATE judge_intent
                SET state = 'RECONCILE', lease_owner = NULL, lease_until = NULL,
                    next_poll_at = NULL, version = version + 1, updated_at = statement_timestamp()
                WHERE state = 'POLLING'
                  AND lease_until IS NOT NULL AND lease_until <= statement_timestamp()
                  AND (poll_count >= ? OR (poll_expires_at IS NOT NULL AND poll_expires_at <= statement_timestamp()))
                """, MAX_POLLS);
        int requeued = db.sql.update("""
                UPDATE judge_intent
                SET lease_owner = NULL, lease_until = NULL,
                    next_poll_at = LEAST(COALESCE(next_poll_at, statement_timestamp()), statement_timestamp()),
                    version = version + 1, updated_at = statement_timestamp()
                WHERE state = 'POLLING'
                  AND lease_until IS NOT NULL AND lease_until <= statement_timestamp()
                """);
        return exhausted + requeued;
    }

    @Override
    public PollScopeState scopeState(Instant now) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        return db.transaction(() -> {
            PollScopeState row = db.one("""
                    SELECT stopped, http_status, blocked_until, reason
                    FROM judge_poll_scope WHERE judge = ? FOR UPDATE
                    """, (rs, ignored) -> {
                boolean stopped = rs.getBoolean("stopped");
                Integer httpStatus = rs.getObject("http_status", Integer.class);
                OffsetDateTime until = rs.getObject("blocked_until", OffsetDateTime.class);
                String reason = rs.getString("reason");
                return new PollScopeState(stopped, httpStatus, until == null ? null : until.toInstant(), reason);
            }, JUDGE);
            if (row == null || !row.stopped()) {
                return PollScopeState.open();
            }
            if (row.httpStatus() != null && row.httpStatus() == 429
                    && row.blockedUntil() != null && !effectiveNow.isBefore(row.blockedUntil())) {
                db.sql.update("""
                        UPDATE judge_poll_scope
                        SET stopped = false, http_status = NULL, blocked_until = NULL, reason = NULL,
                            updated_at = statement_timestamp()
                        WHERE judge = ?
                        """, JUDGE);
                return PollScopeState.open();
            }
            return row;
        });
    }

    @Override
    public PollScopeState scopeStateReadOnly(Instant now) {
        return new JudgeRequestQuota(db).activeScopeStop(now);
    }

    @Override
    public PollScopeState recordScopeStop(int httpStatus, Instant blockedUntil, String reason) {
        return new JudgeRequestQuota(db).recordScopeStop(httpStatus, blockedUntil, reason);
    }

    @Override
    public void clearScopeStop() {
        db.sql.update("""
                UPDATE judge_poll_scope
                SET stopped = false, http_status = NULL, blocked_until = NULL, reason = NULL,
                    updated_at = statement_timestamp()
                WHERE judge = ?
                """, JUDGE);
    }

    // ---- JudgeBridgeIntentPort ----

    private List<PendingIntent> findPendingRows(UUID generation, long expectedEpoch) {
        if (!Objects.equals(generation, currentGeneration()) || currentEpoch() != expectedEpoch) {
            return List.of();
        }
        return db.sql.query("""
                SELECT id, generation, problem_id, revision_id, language, code_sha256, code_bytes,
                    channel, expected_account, state, version, prepared_at, expires_at, observed_phase
                FROM judge_intent
                WHERE generation = ? AND channel = 'BRIDGE' AND state = 'PREPARED'
                  AND expires_at > statement_timestamp()
                ORDER BY prepared_at ASC, id
                """, this::pendingRow, generation);
    }

    private void requireNoProductionSessionGuard() {
        if (bridgeSessionGuard != null) {
            throw new IllegalStateException("Operación del puente sin ámbito de sesión no permitida en producción.");
        }
    }

    @Override
    public List<PendingIntent> findPending(UUID generation, long expectedEpoch) {
        requireNoProductionSessionGuard();
        return findPendingRows(generation, expectedEpoch);
    }

    @Override
    public List<PendingIntent> findPending(UUID generation, long expectedEpoch, Set<UUID> allowedIntentIds) {
        if (bridgeSessionGuard != null) {
            if (allowedIntentIds == null || allowedIntentIds.isEmpty()) {
                return List.of();
            }
            return findPendingRows(generation, expectedEpoch).stream()
                    .filter(item -> allowedIntentIds.contains(item.id()))
                    .toList();
        }
        return findPendingRows(generation, expectedEpoch);
    }

    @Override
    public Optional<PendingIntent> claimOne(UUID generation, long expectedEpoch, UUID intentId, long expectedVersion) {
        requireNoProductionSessionGuard();
        return claimOne(generation, expectedEpoch, null, intentId, expectedVersion);
    }

    @Override
    public Optional<PendingIntent> claimOne(UUID generation, long expectedEpoch, UUID pairId,
                                            UUID intentId, long expectedVersion) {
        return db.write(generation, () -> {
            if (bridgeSessionGuard != null) {
                if (pairId == null || !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                    throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
                }
                if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                    return Optional.empty();
                }
            }
            if (currentEpoch() != expectedEpoch) return Optional.empty();
            PendingIntent claimed = db.one("""
                    UPDATE judge_intent
                    SET state = 'CLAIMED', claimed_at = statement_timestamp(),
                        version = version + 1, updated_at = statement_timestamp()
                    WHERE id = ? AND generation = ? AND channel = 'BRIDGE'
                      AND state = 'PREPARED' AND version = ? AND expires_at > statement_timestamp()
                    RETURNING id, generation, problem_id, revision_id, language, code_sha256, code_bytes,
                        channel, expected_account, state, version, prepared_at, expires_at, observed_phase
                    """, this::pendingRow, intentId, generation, expectedVersion);
            if (claimed != null && bridgeSessionGuard != null
                    && !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            return Optional.ofNullable(claimed);
        });
    }

    @Override
    public ObservedOutcome recordObserved(UUID generation, long expectedEpoch, UUID intentId, String eventId,
                                          long expectedVersion, String remoteId, String change, String phase) {
        requireNoProductionSessionGuard();
        return recordObserved(generation, expectedEpoch, null, intentId, eventId, expectedVersion,
                remoteId, change, phase);
    }

    @Override
    public ObservedOutcome recordObserved(UUID generation, long expectedEpoch, UUID pairId, UUID intentId,
                                          String eventId, long expectedVersion, String remoteId,
                                          String change, String phase) {
        return recordObserved(generation, expectedEpoch, pairId, intentId, eventId, expectedVersion,
                remoteId, change, phase, null);
    }

    @Override
    public ObservedOutcome recordObserved(UUID generation, long expectedEpoch, UUID pairId, UUID intentId,
                                          String eventId, long expectedVersion, String remoteId,
                                          String change, String phase, String verdictRaw) {
        if (verdictRaw != null) {
            return recordObservedPageVerdict(generation, expectedEpoch, pairId, intentId, eventId,
                    expectedVersion, remoteId, phase, verdictRaw);
        }
        if (eventId == null || eventId.isBlank() || eventId.length() > 80
                || eventId.startsWith(RESERVED_EVENT_PREFIX)) {
            throw Api.invalid("El identificador de evento no es válido.");
        }
        String canonicalRemoteId = remoteId == null ? null : requireRemoteId(remoteId);
        String canonicalChange = change == null ? "UNKNOWN" : change;
        if (!OBSERVED_CHANGES.contains(canonicalChange)) {
            throw Api.invalid("El cambio observado no es válido.");
        }
        String canonicalPhase = truncate(phase, 40);
        if (canonicalPhase != null && canonicalPhase.isEmpty()) canonicalPhase = null;
        if ("PAGE_VERDICT_PENDING".equals(canonicalPhase) || "PAGE_VERDICT_OBSERVED".equals(canonicalPhase)) {
            throw Api.invalid("Las fases de veredicto en página requieren un veredicto explícito.");
        }
        if (canonicalPhase != null && ALL_AUTO_SUBMIT_PHASES.contains(canonicalPhase)) {
            throw Api.invalid("Las fases de autoenvío deben comunicarse mediante su endpoint dedicado.");
        }
        final String finalPhase = canonicalPhase;

        return db.write(generation, () -> {
            if (bridgeSessionGuard != null) {
                if (pairId == null || !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                    throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
                }
                if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                    throw new Api(409, "reclamo_rechazado",
                            "El intento pertenece a otra sesión del puente.");
                }
            }
            lockAdmissionParents();
            if (currentEpoch() != expectedEpoch) {
                throw Api.conflict("La época del perfil de Acepta el Reto cambió.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE aceptan observaciones del puente local.");
            }

            boolean alreadySeen = Boolean.TRUE.equals(db.sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM judge_intent_event WHERE intent_id = ? AND event_id = ?)
                    """, Boolean.class, intentId, eventId));
            if (alreadySeen) {
                return new ObservedOutcome(false, true, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }
            // H-08: validar la versión esperada ANTES de aplicar expiración perezosa.
            if (intent.version() != expectedVersion) {
                return new ObservedOutcome(false, false, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }
            boolean postAuth = "CLAIMED".equals(intent.state()) && intent.observedPhase() != null
                    && POST_AUTH_AUTO_PHASES.contains(intent.observedPhase());
            if (!postAuth && (intent.state().equals("PREPARED") || intent.state().equals("CLAIMED"))
                    && !intent.expiresAt().isAfter(db.snapshotTime())) {
                Intent expired = db.one("""
                        UPDATE judge_intent SET state = 'EXPIRED', version = version + 1, updated_at = statement_timestamp()
                        WHERE id = ? RETURNING *
                        """, this::intentRow, intentId);
                return new ObservedOutcome(false, false, expired.state(), expired.version(),
                        expired.observedRemoteId(), expired.observedChange(), expired.observedPhase());
            }
            if (postAuth && db.snapshotTime().isAfter(intent.expiresAt().plusMinutes(5))) {
                return new ObservedOutcome(false, false, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }
            if (intent.version() != expectedVersion || TERMINAL_STATES.contains(intent.state())
                    || "PREPARED".equals(intent.state()) || "POLLING".equals(intent.state())
                    || "OBSERVED".equals(intent.state())
                    || "PAGE_VERDICT_OBSERVED".equals(intent.observedPhase())
                    || (canonicalRemoteId == null && intent.observedPhase() != null
                        && ALL_AUTO_SUBMIT_PHASES.contains(intent.observedPhase()))
                    || (intent.remoteVerdict() != null
                        && Objects.equals(intent.observedRemoteId(), canonicalRemoteId))) {
                return new ObservedOutcome(false, false, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }
            // H-04/H-05/H-06: proteger CANDIDATE ya vinculado contra null (500), remoteId distinto y regresión.
            if ("CANDIDATE".equals(intent.state()) && intent.observedRemoteId() != null) {
                if (canonicalRemoteId == null) {
                    return new ObservedOutcome(false, false, intent.state(), intent.version(),
                            intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                            intent.remoteVerdictRaw(), intent.remoteVerdict());
                }
                if (!intent.observedRemoteId().equals(canonicalRemoteId)) {
                    throw new Api(409, "discrepancia_envio",
                            "El envío observado no coincide con el identificador ya vinculado a este intento.");
                }
                if (!"CHANGED".equals(canonicalChange) || "CHANGED".equals(intent.observedChange())) {
                    return new ObservedOutcome(false, false, intent.state(), intent.version(),
                            intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                            intent.remoteVerdictRaw(), intent.remoteVerdict());
                }
            }
            String effectivePhase = "PAGE_VERDICT_PENDING".equals(intent.observedPhase())
                    ? intent.observedPhase() : finalPhase;

            String nextState;
            boolean startPolling = false;
            if (canonicalRemoteId != null && "CHANGED".equals(canonicalChange)) {
                nextState = "OBSERVED";
            } else if (canonicalRemoteId != null) {
                if ("UNCHANGED".equals(canonicalChange) && "SUBMISSION_PAGE".equals(finalPhase)
                        && "CLAIMED".equals(intent.state()) && intent.claimedAt() != null
                        && owns(intent, canonicalRemoteId) && !scopeStateReadOnly(db.snapshotTime().toInstant()).stopped()) {
                    nextState = "POLLING";
                    startPolling = true;
                } else {
                    nextState = "CANDIDATE";
                }
            } else if ("CLAIMED".equals(intent.state())) {
                nextState = "CLAIMED";
            } else {
                nextState = "RECONCILE";
            }

            String insertedEvent = db.one("""
                    INSERT INTO judge_intent_event(intent_id, event_id, received_at)
                    VALUES (?, ?, statement_timestamp())
                    ON CONFLICT (intent_id, event_id) DO NOTHING
                    RETURNING event_id
                    """, (r, n) -> r.getString(1), intentId, eventId);
            if (insertedEvent == null) {
                return new ObservedOutcome(false, true, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }

            Intent updated = db.one("""
                    UPDATE judge_intent
                    SET state = ?,
                        observed_remote_id = COALESCE(CAST(? AS text), observed_remote_id),
                        observed_change = ?,
                        observed_phase = COALESCE(CAST(? AS text), observed_phase),
                        remote_evidence = CASE
                            WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN 'OBSERVED_ID'
                            WHEN CAST(? AS text) IS NOT NULL AND remote_evidence = 'NONE' THEN 'OBSERVED_ID'
                            ELSE remote_evidence
                        END,
                        remote_verdict_raw = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_verdict_raw END,
                        remote_verdict = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_verdict END,
                        remote_execution_ms = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_execution_ms END,
                        remote_memory_kib = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_memory_kib END,
                        remote_ranking = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_ranking END,
                        remote_submitted_at = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_submitted_at END,
                        remote_error_code = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_error_code END,
                        remote_error_message = CASE WHEN CAST(? AS text) IS NOT NULL AND observed_remote_id IS DISTINCT FROM CAST(? AS text) THEN NULL ELSE remote_error_message END,
                        lease_owner = NULL,
                        lease_until = NULL,
                        next_poll_at = CASE WHEN ? THEN statement_timestamp() ELSE NULL END,
                        poll_started_at = CASE WHEN ? THEN COALESCE(poll_started_at, statement_timestamp()) ELSE poll_started_at END,
                        poll_expires_at = CASE WHEN ? THEN COALESCE(poll_expires_at, statement_timestamp() + interval '5 minutes') ELSE poll_expires_at END,
                        version = version + 1,
                        updated_at = statement_timestamp()
                    WHERE id = ?
                    RETURNING *
                    """, this::intentRow, nextState, canonicalRemoteId, canonicalChange,
                    effectivePhase,
                    canonicalRemoteId, canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    canonicalRemoteId, canonicalRemoteId,
                    startPolling, startPolling, startPolling,
                    intentId);
            if (bridgeSessionGuard != null && !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            return new ObservedOutcome(true, false, updated.state(), updated.version(),
                    updated.observedRemoteId(), updated.observedChange(), updated.observedPhase(),
                    updated.remoteVerdictRaw(), updated.remoteVerdict());
        });
    }

    private void requireVerdictObserveEnabled() {
        if (bridgeSessionGuard == null || !bridgeSessionGuard.isVerdictObserveEnabled()) {
            throw new Api(403, "observacion_veredicto_desactivada",
                    "La observación pasiva de veredictos en página está desactivada hasta ampliación de G1.");
        }
    }

    private void requireAutoSubmitEnabled() {
        if (bridgeSessionGuard == null
                || !bridgeSessionGuard.isAutoSubmitEnabled()
                || !bridgeSessionGuard.isBackgroundTabEnabled()) {
            throw new Api(403, "autoenvio_desactivado",
                    "El envío automático iniciado desde Algora (G2-A++) está desactivado o carece de autorización G1 vigente.");
        }
    }

    private static int autoSubmitPhaseRank(String phase) {
        if (phase == null) return -1;
        return switch (phase) {
            case PHASE_AUTO_SUBMIT_PREPARED -> 1;
            case PHASE_BG_TAB_OPENING -> 2;
            case PHASE_FORM_RECOGNIZED -> 3;
            case PHASE_INTEGRITY_VERIFIED -> 4;
            case PHASE_AUTO_SUBMIT_AUTHORIZED -> 5;
            case PHASE_AUTO_SUBMIT_DISPATCHED -> 6;
            default -> -1;
        };
    }

    @Override
    public AutoSubmitAuthOutcome authorizeAutoSubmit(UUID generation, long expectedEpoch, UUID pairId,
                                                     UUID intentId, long expectedVersion, int problemId,
                                                     Language language, String codeSha256) {
        requireAutoSubmitEnabled();
        if (language == null || codeSha256 == null || !codeSha256.matches("^[0-9a-f]{64}$")) {
            throw Api.invalid("Los datos de verificación del envío no son válidos.");
        }
        return db.write(generation, () -> {
            requireAutoSubmitEnabled();
            if (pairId == null || !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                throw new Api(409, "reclamo_rechazado",
                        "El intento pertenece a otra sesión del puente.");
            }
            lockAdmissionParents();
            if (currentEpoch() != expectedEpoch) {
                throw Api.conflict("La época del perfil de Acepta el Reto cambió.");
            }
            if (scopeStateReadOnly(db.snapshotTime().toInstant()).stopped()) {
                throw new Api(409, "ambito_detenido",
                        "Las operaciones con el juez están detenidas temporalmente por HTTP 403/429.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE admiten autoenvío autorizado.");
            }
            if (!intent.expiresAt().isAfter(db.snapshotTime())) {
                throw new Api(409, "envio_expirado", "El intento ha expirado; no se ejecutará el envío.");
            }
            if (!"CLAIMED".equals(intent.state())
                    || intent.observedPhase() == null
                    || !PRE_AUTH_AUTO_PHASES.contains(intent.observedPhase())) {
                throw new Api(409, "autoenvio_no_autorizable",
                        "El intento ya fue autorizado, no fue preparado para autoenvío o cambió de estado.");
            }
            if (intent.version() != expectedVersion) {
                throw Api.conflict("La versión del intento cambió antes de autorizar el envío.");
            }
            if (intent.problemId() != problemId
                    || intent.language() != language
                    || !intent.codeSha256().equals(codeSha256)) {
                throw new Api(409, "discrepancia_integridad",
                        "El problema, lenguaje o huella SHA-256 no coinciden con la revisión preparada.");
            }
            Intent updated = db.one("""
                    UPDATE judge_intent
                    SET observed_phase = ?,
                        version = version + 1,
                        updated_at = statement_timestamp()
                    WHERE id = ?
                    RETURNING *
                    """, this::intentRow, PHASE_AUTO_SUBMIT_AUTHORIZED, intentId);
            requireAutoSubmitEnabled();
            if (!bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            return new AutoSubmitAuthOutcome(true, updated.state(), updated.version(), updated.observedPhase());
        });
    }

    @Override
    public PreSubmitCheckOutcome preSubmitCheck(UUID generation, long expectedEpoch, UUID pairId,
                                                UUID intentId, long expectedVersion) {
        requireAutoSubmitEnabled();
        return db.write(generation, () -> {
            requireAutoSubmitEnabled();
            if (pairId == null || !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                throw new Api(409, "reclamo_rechazado",
                        "El intento pertenece a otra sesión del puente.");
            }
            lockAdmissionParents();
            if (currentEpoch() != expectedEpoch) {
                throw Api.conflict("La época del perfil de Acepta el Reto cambió.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            OffsetDateTime checkedAt = db.sql.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
            if (scopeStateReadOnly(checkedAt.toInstant()).stopped()) {
                throw new Api(409, "ambito_detenido",
                        "Las operaciones con el juez están detenidas temporalmente por HTTP 403/429.");
            }
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE admiten revalidación previa al envío.");
            }
            if (!intent.expiresAt().isAfter(checkedAt)) {
                throw new Api(409, "envio_expirado", "El intento ha expirado; no se ejecutará el envío.");
            }
            boolean valid = "CLAIMED".equals(intent.state())
                    && PHASE_AUTO_SUBMIT_AUTHORIZED.equals(intent.observedPhase())
                    && intent.version() == expectedVersion;
            requireAutoSubmitEnabled();
            if (!bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            return new PreSubmitCheckOutcome(valid, intent.state(), intent.version(), intent.observedPhase(),
                    valid ? intent.expiresAt().toInstant().toEpochMilli() : null);
        });
    }

    @Override
    public ObservedOutcome recordAutoSubmitProgress(UUID generation, long expectedEpoch, UUID pairId,
                                                    UUID intentId, String eventId, long expectedVersion,
                                                    String phase, String errorCode, String errorMessage) {
        if (eventId == null || eventId.isBlank() || eventId.length() > 80
                || eventId.startsWith(RESERVED_EVENT_PREFIX)) {
            throw Api.invalid("El identificador de evento no es válido.");
        }
        boolean isPreProgress = PHASE_BG_TAB_OPENING.equals(phase)
                || PHASE_FORM_RECOGNIZED.equals(phase)
                || PHASE_INTEGRITY_VERIFIED.equals(phase);
        boolean isDispatched = PHASE_AUTO_SUBMIT_DISPATCHED.equals(phase);
        boolean isIntervention = PHASE_INTERVENTION_REQUIRED.equals(phase);
        boolean isUncertain = PHASE_AUTO_SUBMIT_UNCERTAIN.equals(phase);
        if (!isPreProgress && !isDispatched && !isIntervention && !isUncertain) {
            throw Api.invalid("La fase de progreso de autoenvío no es válida.");
        }
        if (isPreProgress || isDispatched) {
            requireAutoSubmitEnabled();
        }
        if (errorCode != null) {
            Db.checkedText(errorCode, 120, "El código de error");
        }
        if (errorMessage != null) {
            Db.checkedText(errorMessage, 600, "El mensaje de error");
        }
        String cleanCode = truncate(errorCode, 60);
        if (cleanCode != null && cleanCode.isBlank()) cleanCode = null;
        String cleanMsg = truncate(errorMessage, 300);
        if (cleanMsg != null && cleanMsg.isBlank()) cleanMsg = null;
        final String finalCode = cleanCode;
        final String finalMsg = cleanMsg;

        return db.write(generation, () -> {
            if (isPreProgress || isDispatched) {
                requireAutoSubmitEnabled();
            }
            if (bridgeSessionGuard != null) {
                if (pairId == null || !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                    throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
                }
                if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                    throw new Api(409, "reclamo_rechazado",
                            "El intento pertenece a otra sesión del puente.");
                }
            }
            lockAdmissionParents();
            if (currentEpoch() != expectedEpoch) {
                throw Api.conflict("La época del perfil de Acepta el Reto cambió.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE aceptan progreso de autoenvío.");
            }
            boolean alreadySeen = Boolean.TRUE.equals(db.sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM judge_intent_event WHERE intent_id = ? AND event_id = ?)
                    """, Boolean.class, intentId, eventId));
            if (alreadySeen) {
                return new ObservedOutcome(false, true, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }
            if (TERMINAL_STATES.contains(intent.state())
                    || !"CLAIMED".equals(intent.state())
                    || intent.version() != expectedVersion) {
                return new ObservedOutcome(false, false, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }
            // H-07: distinguir estrictamente pre-autorización (expira) de post-autorización (conservadora).
            boolean postAuth = intent.observedPhase() != null
                    && POST_AUTH_AUTO_PHASES.contains(intent.observedPhase());
            if (!postAuth && !intent.expiresAt().isAfter(db.snapshotTime())) {
                Intent expired = db.one("""
                        UPDATE judge_intent SET state = 'EXPIRED', version = version + 1, updated_at = statement_timestamp()
                        WHERE id = ? RETURNING *
                        """, this::intentRow, intentId);
                return new ObservedOutcome(false, false, expired.state(), expired.version(),
                        expired.observedRemoteId(), expired.observedChange(), expired.observedPhase(),
                        expired.remoteVerdictRaw(), expired.remoteVerdict());
            }
            if (postAuth && isDispatched && db.snapshotTime().isAfter(intent.expiresAt().plusMinutes(5))) {
                return new ObservedOutcome(false, false, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }

            boolean validTransition;
            if (isPreProgress) {
                int currentRank = autoSubmitPhaseRank(intent.observedPhase());
                int targetRank = autoSubmitPhaseRank(phase);
                validTransition = intent.observedPhase() != null
                        && PRE_AUTH_AUTO_PHASES.contains(intent.observedPhase())
                        && targetRank > currentRank;
            } else if (isDispatched) {
                validTransition = PHASE_AUTO_SUBMIT_AUTHORIZED.equals(intent.observedPhase());
            } else if (isIntervention) {
                validTransition = intent.observedPhase() != null
                        && PRE_AUTH_AUTO_PHASES.contains(intent.observedPhase());
            } else {
                // AUTO_SUBMIT_UNCERTAIN solo aplica tras autorización o despacho
                validTransition = intent.observedPhase() != null
                        && POST_AUTH_AUTO_PHASES.contains(intent.observedPhase());
            }
            if (!validTransition) {
                return new ObservedOutcome(false, false, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }

            String insertedEvent = db.one("""
                    INSERT INTO judge_intent_event(intent_id, event_id, received_at)
                    VALUES (?, ?, statement_timestamp())
                    ON CONFLICT (intent_id, event_id) DO NOTHING
                    RETURNING event_id
                    """, (r, n) -> r.getString(1), intentId, eventId);
            if (insertedEvent == null) {
                return new ObservedOutcome(false, true, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }

            String nextState = (isIntervention || isUncertain) ? "RECONCILE" : "CLAIMED";
            Intent updated = db.one("""
                    UPDATE judge_intent
                    SET state = ?,
                        observed_phase = ?,
                        remote_error_code = COALESCE(?, remote_error_code),
                        remote_error_message = COALESCE(?, remote_error_message),
                        version = version + 1,
                        updated_at = statement_timestamp()
                    WHERE id = ?
                    RETURNING *
                    """, this::intentRow, nextState, phase, finalCode, finalMsg, intentId);
            if (isPreProgress || isDispatched) {
                requireAutoSubmitEnabled();
            }
            if (bridgeSessionGuard != null && !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            return new ObservedOutcome(true, false, updated.state(), updated.version(),
                    updated.observedRemoteId(), updated.observedChange(), updated.observedPhase(),
                    updated.remoteVerdictRaw(), updated.remoteVerdict());
        });
    }

    private ObservedOutcome recordObservedPageVerdict(UUID generation, long expectedEpoch, UUID pairId,
                                                      UUID intentId, String eventId, long expectedVersion,
                                                      String remoteId, String phase, String verdictRaw) {
        requireVerdictObserveEnabled();
        if (eventId == null || eventId.isBlank() || eventId.length() > 80
                || eventId.startsWith(RESERVED_EVENT_PREFIX)) {
            throw Api.invalid("El identificador de evento no es válido.");
        }
        String canonicalRemoteId = requireRemoteId(remoteId);
        if (!VERDICTS_RAW.contains(verdictRaw)) {
            throw Api.invalid("El veredicto observado no es válido.");
        }
        boolean pending = "IQ".equals(verdictRaw);
        String expectedPhase = pending ? "PAGE_VERDICT_PENDING" : "PAGE_VERDICT_OBSERVED";
        if (!expectedPhase.equals(phase)) {
            throw Api.invalid("La fase observada no coincide con el estado del veredicto.");
        }
        String mappedVerdict = pending ? null : JudgeVerdictMapper.mapTerminalVerdict(verdictRaw);

        return db.write(generation, () -> {
            requireVerdictObserveEnabled();
            if (pairId == null || !bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                throw new Api(409, "reclamo_rechazado",
                        "El intento pertenece a otra sesión del puente.");
            }
            lockAdmissionParents();
            if (currentEpoch() != expectedEpoch) {
                throw Api.conflict("La época del perfil de Acepta el Reto cambió.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE aceptan observaciones del puente local.");
            }
            if (intent.observedRemoteId() == null || !intent.observedRemoteId().equals(canonicalRemoteId)) {
                throw new Api(409, "discrepancia_envio",
                        "El identificador del envío no coincide con el intento correlacionado.");
            }

            boolean alreadySeen = Boolean.TRUE.equals(db.sql.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM judge_intent_event WHERE intent_id = ? AND event_id = ?)
                    """, Boolean.class, intentId, eventId));
            if (alreadySeen) {
                return new ObservedOutcome(false, true, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }

            if (TERMINAL_STATES.contains(intent.state())
                    || (!"CANDIDATE".equals(intent.state()) && !"OBSERVED".equals(intent.state()))
                    || "WS_CONTRASTED".equals(intent.remoteEvidence())
                    || intent.remoteVerdict() != null
                    || intent.claimedAt() == null
                    || db.snapshotTime().isAfter(intent.expiresAt().plusMinutes(5))
                    || intent.version() != expectedVersion) {
                return new ObservedOutcome(false, false, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }
            if (pending && "IQ".equals(intent.remoteVerdictRaw())) {
                return new ObservedOutcome(false, true, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }

            String insertedEvent = db.one("""
                    INSERT INTO judge_intent_event(intent_id, event_id, received_at)
                    VALUES (?, ?, statement_timestamp())
                    ON CONFLICT (intent_id, event_id) DO NOTHING
                    RETURNING event_id
                    """, (r, n) -> r.getString(1), intentId, eventId);
            if (insertedEvent == null) {
                return new ObservedOutcome(false, true, intent.state(), intent.version(),
                        intent.observedRemoteId(), intent.observedChange(), intent.observedPhase(),
                        intent.remoteVerdictRaw(), intent.remoteVerdict());
            }

            String nextState = pending ? intent.state() : "OBSERVED";
            Intent updated = db.one("""
                    UPDATE judge_intent
                    SET state = ?,
                        observed_phase = ?,
                        remote_evidence = 'OBSERVED_ID',
                        remote_verdict_raw = ?,
                        remote_verdict = ?,
                        remote_execution_ms = NULL,
                        remote_memory_kib = NULL,
                        remote_ranking = NULL,
                        remote_submitted_at = NULL,
                        version = version + 1,
                        updated_at = statement_timestamp()
                    WHERE id = ?
                    RETURNING *
                    """, this::intentRow, nextState, expectedPhase, verdictRaw, mappedVerdict, intentId);
            requireVerdictObserveEnabled();
            if (!bridgeSessionGuard.isSessionActive(pairId, generation)) {
                throw new Api(401, "no_autorizado", "La sesión del puente ya no está activa.");
            }
            return new ObservedOutcome(true, false, updated.state(), updated.version(),
                    updated.observedRemoteId(), updated.observedChange(), updated.observedPhase(),
                    updated.remoteVerdictRaw(), updated.remoteVerdict());
        });
    }

    // ---- helpers ----

    private PrepareResult replayPrepared(Intent existing, int problemId, PrepareRequest request, String channel) {
        boolean requestedAuto = Boolean.TRUE.equals(request.autoSubmit());
        boolean hasAutoMarker = Boolean.TRUE.equals(db.sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM judge_intent_event WHERE intent_id = ? AND event_id = ?)
                """, Boolean.class, existing.id(), AUTO_SUBMIT_MARKER_EVENT));
        boolean existingAuto = hasAutoMarker
                || (existing.observedPhase() != null
                    && ALL_AUTO_SUBMIT_PHASES.contains(existing.observedPhase()));
        boolean matches = existing.problemId() == problemId
                && Objects.equals(existing.channel(), channel)
                && Objects.equals(existing.sessionId(), request.sessionId())
                && requestedAuto == existingAuto;
        if (matches) {
            if (request.revisionId() != null) {
                matches = Objects.equals(existing.revisionId(), request.revisionId());
                if (matches && request.language() != null) {
                    matches = existing.language() == request.language();
                }
            } else {
                Language lang = Language.orJava(request.language());
                byte[] bytes = request.code().getBytes(StandardCharsets.UTF_8);
                matches = existing.language() == lang
                        && existing.codeBytes() == bytes.length
                        && Objects.equals(existing.codeSha256(), Db.hash(bytes));
            }
        }
        if (!matches) {
            throw Api.conflict("Ya existe una preparación con esa clave de operación y datos distintos.");
        }
        return new PrepareResult(existing, false);
    }

    private JudgeLink insertJudgeLink(Intent intent, Practice.Official official, String remoteId, Practice.Verdict verdict) {
        boolean useContrasted = "WS_CONTRASTED".equals(intent.remoteEvidence())
                && remoteId.equals(intent.observedRemoteId())
                && intent.remoteVerdictRaw() != null
                && Objects.equals(intent.remoteVerdict(), verdict.name());
        String evidence = useContrasted ? "WS_CONTRASTED" : "OBSERVED_ID";
        String verdictRaw = useContrasted ? intent.remoteVerdictRaw() : null;
        String storedVerdict = useContrasted ? intent.remoteVerdict() : verdict.name();
        boolean allowMetrics = useContrasted && METRIC_VERDICTS.contains(storedVerdict);
        Integer executionMs = allowMetrics ? intent.remoteExecutionMs() : null;
        Integer memoryKib = allowMetrics ? intent.remoteMemoryKib() : null;
        Integer ranking = (useContrasted && "AC".equals(storedVerdict)) ? intent.remoteRanking() : null;
        OffsetDateTime remoteSubmittedAt = useContrasted ? intent.remoteSubmittedAt() : null;

        JudgeLink inserted = db.one("""
                INSERT INTO judge_link(official_result_id, judge, remote_id, account_id, problem_id, revision_id,
                    language, channel, remote_evidence, binding, verdict_raw, verdict, execution_ms, memory_kib,
                    ranking, remote_submitted_at, observed_at, imported_history)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'DECLARADO', ?, ?, ?, ?, ?, ?, statement_timestamp(), false)
                ON CONFLICT DO NOTHING
                RETURNING *
                """, this::judgeLinkRow,
                official.id(), JUDGE, remoteId, intent.expectedAccount(), intent.problemId(),
                intent.revisionId(), intent.language().name(), intent.channel(), evidence,
                verdictRaw, storedVerdict, executionMs, memoryKib, ranking, remoteSubmittedAt);
        if (inserted == null) {
            throw Api.conflict("Ese resultado oficial o identificador de envío de Acepta el Reto ya está vinculado.");
        }
        return inserted;
    }

    private static String confirmFingerprint(UUID intentId, ConfirmRequest request, UUID revisionId,
                                             String remoteId, UUID sessionId) {
        String reference = request.reference() == null ? "" : request.reference();
        byte[] refBytes = reference.getBytes(StandardCharsets.UTF_8);
        String reflection = request.reflection() == null ? "" : request.reflection();
        byte[] reflBytes = reflection.getBytes(StandardCharsets.UTF_8);
        String closeToken = request.close() == null ? "-" : (request.close() ? "1" : "0");
        String autoToken = Boolean.TRUE.equals(request.autonomous()) ? "1" : "0";
        String schedToken = Boolean.TRUE.equals(request.scheduleReview()) ? "1" : "0";
        Learning.ReviewRating rating = Learning.parseReviewRating(request.reviewRating());
        String canonical = "algora-judge-confirm-v1\0" + intentId
                + "\0" + request.clientOperationId()
                + "\0" + revisionId
                + "\0" + (remoteId == null ? "" : remoteId)
                + "\0" + (sessionId == null ? "" : sessionId)
                + "\0" + request.verdict().name()
                + "\0" + request.date()
                + "\0" + refBytes.length + ":" + reference
                + "\0" + closeToken
                + "\0" + reflBytes.length + ":" + reflection
                + "\0" + autoToken + "\0" + schedToken
                + "\0" + (rating == null ? "" : rating.name());
        return Db.hash(canonical);
    }

    private void cancelNonTerminalIntents() {
        db.sql.update("""
                UPDATE judge_intent
                SET state = 'RECONCILE', observed_phase = 'AUTO_SUBMIT_UNCERTAIN', version = version + 1,
                    remote_error_code = 'perfil_cambiado',
                    remote_error_message = 'El perfil del juez cambió. Comprueba el historial de la cuenta anterior antes de volver a enviar.',
                    lease_owner = NULL, lease_until = NULL, next_poll_at = NULL,
                    updated_at = statement_timestamp()
                WHERE state IN ('CLAIMED', 'RECONCILE') AND observed_phase IN
                    ('AUTO_SUBMIT_AUTHORIZED', 'AUTO_SUBMIT_DISPATCHED', 'AUTO_SUBMIT_UNCERTAIN')
                """);
        db.sql.update("""
                UPDATE judge_intent
                SET state = 'CANCELED', version = version + 1,
                    lease_owner = NULL, lease_until = NULL, next_poll_at = NULL,
                    updated_at = statement_timestamp()
                WHERE state NOT IN ('DECLARED', 'CANCELED', 'EXPIRED', 'FAILED')
                  AND (state <> 'RECONCILE' OR observed_phase IS DISTINCT FROM 'AUTO_SUBMIT_UNCERTAIN')
                """);
    }

    private void scheduleResetHooks(UUID previousGeneration) {
        if (resetHooks.isEmpty()) return;
        Runnable runHooks = () -> {
            for (WorkspaceResetHook hook : resetHooks) {
                try {
                    hook.onWorkspaceReplaced(previousGeneration);
                } catch (RuntimeException e) {
                    LOG.warn("Error en hook de reinicio de espacio ({})", e.getClass().getSimpleName());
                }
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_COMMITTED) runHooks.run();
                }
            });
        } else {
            runHooks.run();
        }
    }

    private void requireOfficialProblem(int problemId) {
        Boolean personalOnly = db.one("SELECT personal_only FROM problem WHERE id = ?",
                (r, n) -> r.getBoolean(1), problemId);
        if (personalOnly == null) {
            throw Api.missing("El reto no está en el catálogo. Puedes importarlo por su enlace oficial.");
        }
        if (personalOnly) {
            throw Api.invalid("Los retos personales no se pueden preparar para enviar a Acepta el Reto.");
        }
    }

    private void requireSessionForProblem(int problemId, UUID sessionId) {
        if (sessionId == null) return;
        Integer owner = db.one("SELECT problem_id FROM practice_session WHERE id = ?",
                (r, n) -> r.getObject(1, Integer.class), sessionId);
        if (owner == null) throw Api.missing("La sesión indicada no existe en este reto.");
        if (owner != problemId) throw Api.invalid("La sesión indicada no pertenece a este reto.");
    }

    private void requireSameGeneration(Intent intent) {
        UUID current = currentGeneration();
        if (!Objects.equals(intent.generation(), current)) {
            throw new Api(409, "espacio_cambiado", "El intento pertenece a un espacio de trabajo anterior.");
        }
    }

    private UUID currentGeneration() {
        return db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private long currentEpoch() {
        Long epoch = db.one("SELECT epoch FROM judge_profile WHERE id = 1", (r, n) -> r.getLong(1));
        return epoch == null ? 0L : epoch;
    }

    private StoredIntent findByOperation(UUID generation, UUID clientOperationId) {
        return db.one("SELECT * FROM judge_intent WHERE generation = ? AND client_operation_id = ?",
                this::storedIntentRow, generation, clientOperationId);
    }

    private StoredIntent lockIntent(UUID intentId) {
        StoredIntent row = db.one("SELECT * FROM judge_intent WHERE id = ? FOR UPDATE",
                this::storedIntentRow, intentId);
        if (row == null) throw Api.missing("No existe ese intento de envío.");
        return row;
    }

    private JudgeLink judgeLinkByOfficial(UUID officialResultId) {
        return db.one("SELECT * FROM judge_link WHERE official_result_id = ?",
                this::judgeLinkRow, officialResultId);
    }

    private static String requireAccountId(String accountId) {
        if (accountId == null || !ACCOUNT_ID.matcher(accountId).matches()) {
            throw Api.invalid("El identificador de cuenta de Acepta el Reto debe ser numérico canónico sin ceros iniciales.");
        }
        return accountId;
    }

    private static String requireRemoteId(String remoteId) {
        if (remoteId == null || !REMOTE_ID.matcher(remoteId).matches()) {
            throw Api.invalid("El identificador de envío de Acepta el Reto debe ser numérico canónico sin ceros iniciales.");
        }
        return remoteId;
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) return null;
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }

    private Profile profileRow(ResultSet row, int ignored) throws SQLException {
        return new Profile(row.getString("judge"), row.getString("account_id"),
                row.getLong("epoch"), row.getBoolean("lookup_enabled"),
                row.getObject("updated_at", OffsetDateTime.class));
    }

    private StoredIntent storedIntentRow(ResultSet row, int ignored) throws SQLException {
        return new StoredIntent(intentRow(row, ignored), row.getString("confirm_fingerprint"));
    }

    private Intent intentRow(ResultSet row, int ignored) throws SQLException {
        int problemId = row.getInt("problem_id");
        return new Intent(
                row.getObject("id", UUID.class),
                row.getObject("generation", UUID.class),
                row.getString("judge"),
                problemId,
                row.getObject("revision_id", UUID.class),
                Language.valueOf(row.getString("language")),
                row.getString("code_sha256"),
                row.getInt("code_bytes"),
                row.getObject("session_id", UUID.class),
                row.getObject("client_operation_id", UUID.class),
                row.getString("channel"),
                row.getString("expected_account"),
                row.getString("state"),
                row.getLong("version"),
                row.getObject("prepared_at", OffsetDateTime.class),
                row.getObject("expires_at", OffsetDateTime.class),
                row.getObject("claimed_at", OffsetDateTime.class),
                row.getString("observed_remote_id"),
                row.getString("observed_change"),
                row.getString("observed_phase"),
                row.getInt("poll_count"),
                row.getObject("next_poll_at", OffsetDateTime.class),
                row.getObject("poll_started_at", OffsetDateTime.class),
                row.getObject("poll_expires_at", OffsetDateTime.class),
                row.getString("remote_evidence"),
                row.getString("remote_verdict_raw"),
                row.getString("remote_verdict"),
                row.getObject("remote_execution_ms", Integer.class),
                row.getObject("remote_memory_kib", Integer.class),
                row.getObject("remote_ranking", Integer.class),
                row.getObject("remote_submitted_at", OffsetDateTime.class),
                row.getString("remote_error_code"),
                row.getString("remote_error_message"),
                row.getObject("confirm_operation_id", UUID.class),
                row.getObject("confirm_base_version", Long.class),
                row.getObject("official_result_id", UUID.class),
                row.getObject("closed_session_id", UUID.class),
                row.getString("close_reason"),
                row.getObject("updated_at", OffsetDateTime.class),
                SEND_URL_PREFIX + problemId);
    }

    private PendingIntent pendingRow(ResultSet row, int ignored) throws SQLException {
        return new PendingIntent(
                row.getObject("id", UUID.class),
                row.getObject("generation", UUID.class),
                row.getInt("problem_id"),
                row.getObject("revision_id", UUID.class),
                Language.valueOf(row.getString("language")),
                row.getString("code_sha256"),
                row.getInt("code_bytes"),
                row.getString("channel"),
                row.getString("expected_account"),
                row.getString("state"),
                row.getLong("version"),
                row.getObject("prepared_at", OffsetDateTime.class),
                row.getObject("expires_at", OffsetDateTime.class),
                row.getString("observed_phase"));
    }

    private JudgeLink judgeLinkRow(ResultSet row, int ignored) throws SQLException {
        return new JudgeLink(
                row.getObject("official_result_id", UUID.class),
                row.getString("judge"),
                row.getString("remote_id"),
                row.getString("account_id"),
                row.getInt("problem_id"),
                row.getObject("revision_id", UUID.class),
                Language.valueOf(row.getString("language")),
                row.getString("channel"),
                row.getString("remote_evidence"),
                row.getString("binding"),
                row.getString("verdict_raw"),
                row.getString("verdict"),
                row.getObject("execution_ms", Integer.class),
                row.getObject("memory_kib", Integer.class),
                row.getObject("ranking", Integer.class),
                row.getObject("remote_submitted_at", OffsetDateTime.class),
                row.getObject("observed_at", OffsetDateTime.class),
                row.getBoolean("imported_history"));
    }
}
