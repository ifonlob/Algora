package es.retolab;

import java.time.Instant;

@FunctionalInterface
interface JudgeCapabilityContributor {
    record PollScopeView(boolean stopped, Integer httpStatus, Instant blockedUntil, String reason) {
        static PollScopeView open() {
            return new PollScopeView(false, null, null, null);
        }
    }

    record JudgeCapabilities(boolean lookup, boolean assist, boolean receipt, String reason,
                             PollScopeView pollScope) {
        JudgeCapabilities(boolean lookup, boolean assist, boolean receipt, String reason) {
            this(lookup, assist, receipt, reason, null);
        }

        static JudgeCapabilities none() {
            return new JudgeCapabilities(false, false, false, null, null);
        }
    }

    JudgeCapabilities contribute();

    default boolean verdictObserveEnabled() {
        return false;
    }

    default boolean autoSubmitEnabled() {
        return false;
    }

    default boolean backgroundTabEnabled() {
        return false;
    }
}
