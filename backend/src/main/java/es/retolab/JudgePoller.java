package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Worker de conciliación de solo lectura (GET) para {@code /ws/submission/{id}}.
 * Apagado por defecto hasta autorización explícita ({@code G1}); no escribe en
 * {@code official_result} ni {@code learning_observation}.
 */
@Service
@DependsOnDatabaseInitialization
class JudgePoller implements JudgeCapabilityContributor {
    private static final Logger LOG = LoggerFactory.getLogger(JudgePoller.class);
    static final int MAX_POLLS = JudgeSubmissions.MAX_POLLS;
    static final Duration DEFAULT_MIN_INTERVAL = Duration.ofSeconds(10);
    private static final Duration LEASE_DURATION = Duration.ofSeconds(30);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(120);
    private static final String DISABLED_REASON =
            "La consulta automática al juez está desactivada hasta autorización (G1).";
    private static final String STOPPED_REASON =
            "La consulta automática al juez se detuvo por respuesta HTTP 403/429 hasta revisión manual.";

    private final JudgePollStore store;
    private final JudgeWsClient client;
    private final boolean lookupEnabled;
    private final Clock clock;
    private final Duration minInterval;
    private final String owner;

    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicReference<Instant> nextGlobalAllowed = new AtomicReference<>(Instant.EPOCH);

    @Autowired
    JudgePoller(JudgePollStore store,
                ObjectMapper json,
                @Value("${retolab.judge.lookup-enabled:false}") boolean lookupEnabled) {
        this(store,
                new JudgeWsClient(json),
                lookupEnabled,
                Clock.systemUTC(),
                DEFAULT_MIN_INTERVAL,
                "poller-" + UUID.randomUUID().toString().substring(0, 12));
    }

    JudgePoller(JudgePollStore store,
                JudgeWsClient client,
                boolean lookupEnabled,
                Clock clock,
                Duration minInterval,
                String owner) {
        this.store = Objects.requireNonNull(store, "store");
        this.client = Objects.requireNonNull(client, "client");
        this.lookupEnabled = lookupEnabled;
        this.clock = Objects.requireNonNull(clock, "clock");
        if (minInterval == null || minInterval.compareTo(DEFAULT_MIN_INTERVAL) < 0) {
            throw new IllegalArgumentException("El intervalo global mínimo debe ser >= 10s.");
        }
        this.minInterval = minInterval;
        if (owner == null || owner.isBlank() || owner.length() > 80) {
            throw new IllegalArgumentException("El identificador de propietario no es válido.");
        }
        this.owner = owner;
    }

    @Override
    public JudgeCapabilities contribute() {
        // Lectura pura (sin FOR UPDATE ni UPDATE lateral en GET /api/v1/services).
        JudgePollStore.PollScopeState scope = store.scopeStateReadOnly(clock.instant());
        boolean active = lookupEnabled && !scope.stopped();
        String reason = !lookupEnabled ? DISABLED_REASON : (scope.stopped() ? STOPPED_REASON : null);
        var scopeView = new PollScopeView(scope.stopped(), scope.httpStatus(), scope.blockedUntil(), scope.reason());
        return new JudgeCapabilities(active, false, false, reason, scopeView);
    }

    @PostConstruct
    void recoverLeasesOnStartup() {
        int recovered = store.recoverExpiredLeases();
        if (recovered > 0) {
            LOG.info("judge_poller evento=recuperacion leases={}", recovered);
        }
    }

    @Scheduled(fixedDelay = 1000)
    void tick() {
        pollOnce();
    }

    boolean isScopeStopped() {
        return store.scopeState(clock.instant()).stopped();
    }

    Instant blockedUntil() {
        return store.scopeState(clock.instant()).blockedUntil();
    }

    boolean pollOnce() {
        if (!lookupEnabled || store.scopeState(clock.instant()).stopped()) {
            return false;
        }
        Instant now = clock.instant();
        if (now.isBefore(nextGlobalAllowed.get())) {
            return false;
        }
        if (!inFlight.compareAndSet(false, true)) {
            return false;
        }
        try {
            if (store.scopeState(clock.instant()).stopped()) {
                return false;
            }
            Instant start = clock.instant();
            if (start.isBefore(nextGlobalAllowed.get())) {
                return false;
            }
            Optional<JudgePollStore.PollTask> claimed = store.claimNextDue(owner, LEASE_DURATION);
            if (claimed.isEmpty()) {
                return false;
            }
            JudgePollStore.PollTask task = claimed.get();
            Language expectedLanguage = resolveExpectedLanguage(task.intentId());

            // Espaciado global medido entre inicios de consulta HTTP (fuera de transacción).
            nextGlobalAllowed.set(clock.instant().plus(minInterval));
            JudgeWsClient.FetchResult result = client.fetch(task.remoteId());
            handleResult(task, expectedLanguage, result);
            return true;
        } finally {
            inFlight.set(false);
        }
    }

    private void handleResult(JudgePollStore.PollTask task,
                              Language expectedLanguage,
                              JudgeWsClient.FetchResult result) {
        switch (result) {
            case JudgeWsClient.FetchResult.Success success ->
                    handleSuccess(task, expectedLanguage, success.submission());
            case JudgeWsClient.FetchResult.HttpStop stop -> {
                if (stop.status() == 403 || stop.status() == 429) {
                    Duration retryAfter = stop.retryAfter();
                    Instant until = (stop.status() == 429 && retryAfter != null
                            && !retryAfter.isNegative() && !retryAfter.isZero())
                            ? clock.instant().plus(retryAfter)
                            : null;
                    String reason = "El juez detuvo las consultas automáticas (HTTP " + stop.status() + ").";
                    LOG.warn("judge_poller evento=ambito_detenido http={}", stop.status());
                    store.recordPollError(task.intentId(), task.version(), owner,
                            "http_" + stop.status(), reason, true, null);
                    store.recordScopeStop(stop.status(), until, reason);
                } else {
                    // HTTP 401 detiene solo este intento (RECONCILE); el ámbito global solo se detiene ante 403/429 (V22).
                    store.recordPollError(task.intentId(), task.version(), owner,
                            "http_" + stop.status(),
                            "El juez rechazó la consulta sin sesión (HTTP " + stop.status() + ").",
                            true, null);
                }
            }
            case JudgeWsClient.FetchResult.RedirectRejected redirect ->
                    store.recordPollError(task.intentId(), task.version(), owner,
                            "redirect_rejected",
                            "Se rechazó una redirección del juez (HTTP " + redirect.status() + ").",
                            true, null);
            case JudgeWsClient.FetchResult.InvalidResponse invalid ->
                    store.recordPollError(task.intentId(), task.version(), owner,
                            invalid.code(), invalid.message(), true, null);
            case JudgeWsClient.FetchResult.TransientFailure transientFailure -> {
                OffsetDateTime nextPollAt = computeNextPollAt(task);
                boolean exhausted = nextPollAt == null;
                store.recordPollError(task.intentId(), task.version(), owner,
                        transientFailure.code(), transientFailure.message(),
                        exhausted, exhausted ? null : nextPollAt);
            }
        }
    }

    private void handleSuccess(JudgePollStore.PollTask task,
                               Language expectedLanguage,
                               JudgeVerdictMapper.ParsedSubmission submission) {
        if (expectedLanguage == null) {
            store.recordPollError(task.intentId(), task.version(), owner,
                    "language_unavailable",
                    "No se pudo verificar el lenguaje esperado de la revisión enviada.",
                    true, null);
            return;
        }
        if (task.expectedAccount() == null) {
            store.recordPollError(task.intentId(), task.version(), owner,
                    "account_unavailable",
                    "No hay una cuenta de Acepta el Reto vinculada para contrastar este envío.",
                    true, null);
            return;
        }
        if (!Objects.equals(submission.remoteId(), task.remoteId())) {
            recordMismatch(task, "El identificador remoto devuelto no coincide con el envío observado.");
            return;
        }
        if (!Objects.equals(submission.accountId(), task.expectedAccount())) {
            recordMismatch(task, "La cuenta devuelta por el juez no coincide con la cuenta vinculada.");
            return;
        }
        if (submission.problemId() != task.problemId()) {
            recordMismatch(task, "El problema devuelto por el juez no coincide con este reto.");
            return;
        }
        if (submission.language() != expectedLanguage) {
            recordMismatch(task, "El lenguaje devuelto por el juez no coincide con la revisión enviada.");
            return;
        }

        if (submission.terminal()) {
            JudgePollStore.PollResult pollResult = new JudgePollStore.PollResult(
                    submission.verdictRaw(), submission.verdict(),
                    submission.executionMs(), submission.memoryKib(),
                    submission.ranking(), submission.submittedAt(),
                    "DONE", "WS_CONTRASTED");
            store.recordPollResult(task.intentId(), task.version(), owner, pollResult, true, null);
            return;
        }

        OffsetDateTime nextPollAt = computeNextPollAt(task);
        boolean terminal = nextPollAt == null;
        JudgePollStore.PollResult pollResult = new JudgePollStore.PollResult(
                submission.verdictRaw(), null,
                null, null, null, submission.submittedAt(),
                "IQ", "OBSERVED_ID");
        store.recordPollResult(task.intentId(), task.version(), owner,
                pollResult, terminal, terminal ? null : nextPollAt);
    }

    private void recordMismatch(JudgePollStore.PollTask task, String message) {
        store.recordPollError(task.intentId(), task.version(), owner, "mismatch", message, true, null);
    }

    private OffsetDateTime computeNextPollAt(JudgePollStore.PollTask task) {
        if (task.pollCount() >= MAX_POLLS) {
            return null;
        }
        Instant now = clock.instant();
        if (task.pollExpiresAt() != null && !now.isBefore(task.pollExpiresAt().toInstant())) {
            return null;
        }
        Duration delay = backoffWithPositiveJitter(task.pollCount());
        Instant candidate = now.plus(delay);
        if (task.pollExpiresAt() != null && !candidate.isBefore(task.pollExpiresAt().toInstant())) {
            return null;
        }
        return candidate.atOffset(ZoneOffset.UTC);
    }

    private static Duration backoffWithPositiveJitter(int pollCount) {
        int exponent = Math.max(0, pollCount - 1);
        long baseSeconds = Math.round(10.0 * Math.pow(1.5, exponent));
        long capped = Math.min(baseSeconds, MAX_BACKOFF.toSeconds());
        long jitter = ThreadLocalRandom.current().nextLong(1, 5);
        return Duration.ofSeconds(Math.min(capped + jitter, MAX_BACKOFF.toSeconds()));
    }

    private Language resolveExpectedLanguage(UUID intentId) {
        if (store instanceof JudgeSubmissions submissions) {
            try {
                return submissions.get(intentId).language();
            } catch (Api ignored) {
                return null;
            }
        }
        return null;
    }
}
