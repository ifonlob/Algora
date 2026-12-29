package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * H-14: valida paridad exacta entre Python (scripts/g2.py) y Java (JudgeBridgeSecurity)
 * usando el corpus compartido scripts/tests/fixtures/g1-parity-corpus.json.
 */
class G1AuthorizationParityTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void sharedG1ParityCorpusMatchesPythonContract(@TempDir Path tempDir) throws Exception {
        Path corpusPath = Path.of("..", "scripts", "tests", "fixtures", "g1-parity-corpus.json");
        assertThat(corpusPath).exists();
        JsonNode corpus = MAPPER.readTree(Files.readString(corpusPath, StandardCharsets.UTF_8));
        Instant now = Instant.parse(corpus.get("nowUtc").asText());
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        List<String> defaultExtIds = List.of(corpus.get("defaultExtensionIds").get(0).asText());
        ObjectNode baseManifest = (ObjectNode) corpus.get("cases").get(0).get("manifest");

        int checked = 0;
        for (JsonNode tc : corpus.get("cases")) {
            String id = tc.get("id").asText();
            boolean expectValid = tc.get("expectValid").asBoolean();
            Path manifestFile = tempDir.resolve(id + ".json");
            String payload;
            Set<String> expectedScopes = new HashSet<>();
            if (tc.has("raw")) {
                payload = tc.get("raw").asText();
            } else if (tc.has("manifest")) {
                payload = MAPPER.writeValueAsString(tc.get("manifest"));
                for (JsonNode s : tc.get("manifest").get("scopes")) {
                    expectedScopes.add(s.asText());
                }
            } else {
                ObjectNode mutated = baseManifest.deepCopy();
                JsonNode override = tc.get("override");
                var fields = override.fields();
                while (fields.hasNext()) {
                    var entry = fields.next();
                    mutated.set(entry.getKey(), entry.getValue());
                }
                payload = MAPPER.writeValueAsString(mutated);
            }
            Files.writeString(manifestFile, payload, StandardCharsets.UTF_8);

            boolean expectVerdictObserve = expectValid && expectedScopes.contains(JudgeBridgeSecurity.G1_SCOPE_PASSIVE_VERDICT);
            boolean expectBackgroundTab = expectValid && expectedScopes.contains(JudgeBridgeSecurity.G1_SCOPE_BACKGROUND_TAB);
            boolean expectAutoSubmit = expectValid && expectedScopes.contains(JudgeBridgeSecurity.G1_SCOPE_AUTO_SUBMIT);

            JudgeBridgeSecurity security = new JudgeBridgeSecurity(
                    mock(Db.class),
                    true,
                    Set.copyOf(defaultExtIds),
                    clock,
                    8741,
                    manifestFile,
                    true,
                    true,
                    true);

            assertThat(security.isEnabled())
                    .as("Caso de paridad G1 '%s' isEnabled (expectValid=%s)", id, expectValid)
                    .isEqualTo(expectValid);
            assertThat(security.isVerdictObserveEnabled())
                    .as("Caso de paridad G1 '%s' isVerdictObserveEnabled", id)
                    .isEqualTo(expectVerdictObserve);
            assertThat(security.isBackgroundTabEnabled())
                    .as("Caso de paridad G1 '%s' isBackgroundTabEnabled", id)
                    .isEqualTo(expectBackgroundTab);
            assertThat(security.isAutoSubmitEnabled())
                    .as("Caso de paridad G1 '%s' isAutoSubmitEnabled", id)
                    .isEqualTo(expectAutoSubmit);
            checked += 1;
        }
        assertThat(checked).isGreaterThanOrEqualTo(30);
    }
}
