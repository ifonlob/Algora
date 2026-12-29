package es.retolab;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

interface JudgeBridgeIntentPort {
    record PendingIntent(UUID id, UUID generation, int problemId, UUID revisionId, Language language,
                         String codeSha256, int codeBytes, String channel, String expectedAccount,
                         String state, long version, OffsetDateTime preparedAt, OffsetDateTime expiresAt,
                         String observedPhase) {
        PendingIntent(UUID id, UUID generation, int problemId, UUID revisionId, Language language,
                      String codeSha256, int codeBytes, String channel, String expectedAccount,
                      String state, long version, OffsetDateTime preparedAt, OffsetDateTime expiresAt) {
            this(id, generation, problemId, revisionId, language, codeSha256, codeBytes, channel,
                    expectedAccount, state, version, preparedAt, expiresAt, null);
        }
    }

    record AutoSubmitAuthOutcome(boolean authorized, String state, long version, String observedPhase) {}

    record PreSubmitCheckOutcome(boolean valid, String state, long version, String observedPhase,
                                 Long deadlineMs) {}

    record ObservedOutcome(boolean applied, boolean duplicateEvent, String state, long version,
                           String observedRemoteId, String observedChange, String observedPhase,
                           String remoteVerdictRaw, String remoteVerdict) {
        ObservedOutcome(boolean applied, boolean duplicateEvent, String state, long version,
                        String observedRemoteId, String observedChange, String observedPhase) {
            this(applied, duplicateEvent, state, version, observedRemoteId, observedChange,
                    observedPhase, null, null);
        }
    }

    List<PendingIntent> findPending(UUID generation, long expectedEpoch);

    default List<PendingIntent> findPending(UUID generation, long expectedEpoch, Set<UUID> allowedIntentIds) {
        return findPending(generation, expectedEpoch);
    }

    Optional<PendingIntent> claimOne(UUID generation, long expectedEpoch, UUID intentId, long expectedVersion);

    default Optional<PendingIntent> claimOne(UUID generation, long expectedEpoch, UUID pairId,
                                             UUID intentId, long expectedVersion) {
        return claimOne(generation, expectedEpoch, intentId, expectedVersion);
    }

    ObservedOutcome recordObserved(UUID generation, long expectedEpoch, UUID intentId, String eventId,
                                   long expectedVersion, String remoteId, String change, String phase);

    default ObservedOutcome recordObserved(UUID generation, long expectedEpoch, UUID pairId,
                                           UUID intentId, String eventId, long expectedVersion,
                                           String remoteId, String change, String phase) {
        return recordObserved(generation, expectedEpoch, intentId, eventId, expectedVersion,
                remoteId, change, phase);
    }

    default ObservedOutcome recordObserved(UUID generation, long expectedEpoch, UUID pairId,
                                           UUID intentId, String eventId, long expectedVersion,
                                           String remoteId, String change, String phase,
                                           String verdictRaw) {
        if (verdictRaw != null) {
            throw new UnsupportedOperationException(
                    "La implementación de JudgeBridgeIntentPort no soporta observación pasiva de veredicto.");
        }
        return recordObserved(generation, expectedEpoch, pairId, intentId, eventId, expectedVersion,
                remoteId, change, phase);
    }

    default AutoSubmitAuthOutcome authorizeAutoSubmit(UUID generation, long expectedEpoch, UUID pairId,
                                                      UUID intentId, long expectedVersion, int problemId,
                                                      Language language, String codeSha256) {
        throw new UnsupportedOperationException(
                "La implementación de JudgeBridgeIntentPort no soporta autorización de envío automático.");
    }

    default PreSubmitCheckOutcome preSubmitCheck(UUID generation, long expectedEpoch, UUID pairId,
                                                 UUID intentId, long expectedVersion) {
        throw new UnsupportedOperationException(
                "La implementación de JudgeBridgeIntentPort no soporta revalidación previa al envío automático.");
    }

    default ObservedOutcome recordAutoSubmitProgress(UUID generation, long expectedEpoch, UUID pairId,
                                                     UUID intentId, String eventId, long expectedVersion,
                                                     String phase, String errorCode, String errorMessage) {
        throw new UnsupportedOperationException(
                "La implementación de JudgeBridgeIntentPort no soporta progreso de envío automático.");
    }
}
