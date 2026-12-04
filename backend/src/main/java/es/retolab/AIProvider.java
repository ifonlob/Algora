package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.function.BooleanSupplier;

interface AIProvider {
    record Info(boolean configured, String provider, String model, String destination, boolean local) {}
    record Answer(String observation, String hypothesis, String nextStep, String proposedCode) {}

    Info info();
    Answer explain(String instructions, JsonNode context, boolean allowCode, BooleanSupplier canceled)
            throws IOException, InterruptedException;
}
