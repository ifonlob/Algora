package es.retolab;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Guardia en memoria para ligar cada intento {@code BRIDGE} a la sesión emparejada exacta
 * que lo preparó. Todas las comprobaciones deben ejecutarse bajo el orden global
 * {@code BD (workspace FOR SHARE/UPDATE -> judge_intent) -> stateLock}.
 */
interface JudgeBridgeSessionGuard {
    Optional<UUID> activePairId(UUID workspaceGeneration);

    boolean bindPreparedIntent(UUID pairId, UUID intentId);

    boolean isSessionActive(UUID pairId, UUID workspaceGeneration);

    boolean isIntentOwnedBySession(UUID pairId, UUID intentId);

    Set<UUID> ownedIntentIds(UUID pairId);

    default boolean isVerdictObserveEnabled() {
        return false;
    }

    default boolean isBackgroundTabEnabled() {
        return false;
    }

    default boolean isAutoSubmitEnabled() {
        return false;
    }
}
