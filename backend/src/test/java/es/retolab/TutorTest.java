package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TutorTest {
    @Test
    void hidesPlaceholderProposalsWithoutLosingTheExplanation() throws Exception {
        var json = new ObjectMapper();
        for (String placeholder : new String[]{"null", "\" null\\n\"", "\"   \"", "42"}) {
            var answer = json.readTree("{\"observation\":\"Conserva el formato\", \"proposedCode\":" + placeholder + "}");
            var usable = Tutor.usableAnswer(answer);
            assertThat(usable.path("observation").asText()).isEqualTo("Conserva el formato");
            assertThat(usable.path("proposedCode").isNull()).isTrue();
        }
    }

    @Test
    void preservesRealProposalsExactly() throws Exception {
        var answer = new ObjectMapper().readTree("{\"proposedCode\":\"  // null\\n\"}");
        assertThat(Tutor.usableAnswer(answer)).isEqualTo(answer);
    }

    @Test
    void groundsTheTutorInTheCurrentPublicSampleAndPreservesFormatting() {
        var evidence = new ObjectMapper().createObjectNode();
        Tutor.addPublicSample(evidence, List.of(
                sample(Practice.Origin.PERSONAL, "actual", "privada"),
                sample(Practice.Origin.PUBLIC, "anterior", "obsoleta"),
                sample(Practice.Origin.PUBLIC, "actual", "3 + 4 + 3 + 3 = 13\n")), "actual");
        assertThat(evidence.path("muestraPública").path("salidaEsperada").asText())
                .isEqualTo("3 + 4 + 3 + 3 = 13\n");
    }

    private static Practice.Case sample(Practice.Origin origin, String version, String expected) {
        return new Practice.Case(UUID.randomUUID(), origin, "Muestra", "3433\n-1\n", expected, version,
                null, null, OffsetDateTime.now());
    }
}
