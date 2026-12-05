package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.UUID;
import java.util.function.BooleanSupplier;

interface AIProvider {
    record Info(boolean configured, String provider, String model, String destination, boolean local,
                UUID version, boolean temporary, String serverDestination) {}
    record Answer(String observation, String hypothesis, String nextStep, String proposedCode) {}

    class Failure extends IOException {
        Failure(String message) { super(message); }
    }

    Info info();
    Answer explain(UUID version, String instructions, JsonNode context, boolean allowCode, BooleanSupplier canceled)
            throws IOException, InterruptedException;
}
