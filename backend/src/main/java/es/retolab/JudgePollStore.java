package es.retolab;

import java.time.Duration;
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

    Optional<PollTask> claimNextDue(String owner, Duration lease);

    boolean recordPollResult(UUID intentId, long expectedVersion, String leaseOwner, PollResult result,
                             boolean terminal, OffsetDateTime nextPollAt);

    boolean recordPollError(UUID intentId, long expectedVersion, String leaseOwner,
                            String errorCode, String errorMessage,
                            boolean exhausted, OffsetDateTime nextPollAt);

    int recoverExpiredLeases();
}
