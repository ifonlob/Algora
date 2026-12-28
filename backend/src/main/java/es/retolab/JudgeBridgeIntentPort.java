package es.retolab;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface JudgeBridgeIntentPort {
    record PendingIntent(UUID id, UUID generation, int problemId, UUID revisionId, Language language,
                         String codeSha256, int codeBytes, String channel, String expectedAccount,
                         String state, long version, OffsetDateTime preparedAt, OffsetDateTime expiresAt) {}

    record ObservedOutcome(boolean applied, boolean duplicateEvent, String state, long version,
                           String observedRemoteId, String observedChange, String observedPhase) {}

    List<PendingIntent> findPending(UUID generation, long expectedEpoch);

    Optional<PendingIntent> claimOne(UUID generation, long expectedEpoch, UUID intentId, long expectedVersion);

    ObservedOutcome recordObserved(UUID generation, long expectedEpoch, UUID intentId, String eventId,
                                   long expectedVersion, String remoteId, String change, String phase);
}
