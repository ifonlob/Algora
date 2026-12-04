package es.retolab;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

interface CodeRunner {
    record Profile(String engine, String compiler, String file, int memoryMib, double compileSeconds,
                   double wallSeconds, int outputBytes, int tasks, String cpu) {}
    record Result(String outcome, String phase, String stdout, String stderr, Integer exitCode,
                  Long wallMs, Long peakKiB) {}

    Map<Language, Profile> profiles() throws IOException, InterruptedException;

    Result execute(UUID attempt, Language language, String code, String stdin, Consumer<String> phase, BooleanSupplier canceled)
            throws IOException, InterruptedException;
}
