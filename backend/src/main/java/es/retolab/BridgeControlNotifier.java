package es.retolab;

import java.util.UUID;

/**
 * Notificador opcional del plano de control hacia el host nativo (Native Messaging).
 * En modo web o cuando el socket de control no está configurado, es un no-op seguro.
 */
interface BridgeControlNotifier {
    default void notifyWakePending(UUID intentId, int problemId) {}
    default void notifySessionRevoked(String reason) {}
    default void notifySessionExpired() {}
}
