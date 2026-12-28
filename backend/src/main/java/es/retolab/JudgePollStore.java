package es.retolab;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

interface JudgePollStore {
    record PollTask(UUID intentId, UUID generation, int problemId, String remoteId,
                    String expectedAccount, long version, int pollCount,
                    OffsetDateTime pollStartedAt, OffsetDateTime pollExpiresAt,
                    String leaseOwner, OffsetDateTime leaseUntil) {}

    record PollResult(String verdictRaw, String verdict, Integer executionMs, Integer memoryKib,
                      Integer ranking, OffsetDateTime remoteSubmittedAt, String observedPhase,
                      String remoteEvidence) {}

    record PollScopeState(boolean stopped, Integer httpStatus, Instant blockedUntil, String reason) {
        static PollScopeState open() {
            return new PollScopeState(false, null, null, null);
        }
    }

    Optional<PollTask> reserveDispatch(String owner, Duration lease, UUID ticket, Instant now);

    default boolean hasOwnershipSource() { return false; }

    /** Revalidación local inmediatamente antes de HTTP. Sin autorización no hay lenguaje despachable. */
    default Optional<Language> authorizedLanguage(PollTask task) { return Optional.empty(); }

    /** Admisión final serializada (sin mantener transacción abierta durante HTTP). */
    default Optional<Language> admitBeforeTransport(PollTask task, Instant now) {
        return authorizedLanguage(task);
    }

    void finishDispatch(UUID ticket, Instant now, Duration interval);

    boolean recordPollResult(UUID intentId, long expectedVersion, String leaseOwner, PollResult result,
                             boolean terminal, OffsetDateTime nextPollAt);

    boolean recordPollError(UUID intentId, long expectedVersion, String leaseOwner,
                            String errorCode, String errorMessage,
                            boolean exhausted, OffsetDateTime nextPollAt);

    int recoverExpiredLeases();

    PollScopeState scopeState(Instant now);

    default PollScopeState scopeStateReadOnly(Instant now) {
        return scopeState(now);
    }

    PollScopeState recordScopeStop(int httpStatus, Instant blockedUntil, String reason);

    void clearScopeStop();
}
