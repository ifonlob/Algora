package es.retolab;

@FunctionalInterface
interface JudgeCapabilityContributor {
    record JudgeCapabilities(boolean lookup, boolean assist, boolean receipt, String reason) {
        static JudgeCapabilities none() {
            return new JudgeCapabilities(false, false, false, null);
        }
    }

    JudgeCapabilities contribute();
}
