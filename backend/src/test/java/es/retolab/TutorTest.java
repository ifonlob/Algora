package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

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

    @Test
    void attachesTheHistoricalRunsSourceEvenWhenTheCurrentStatementHasChanged() {
        var db = spy(new Db(mock(JdbcTemplate.class), new ObjectMapper(), null));
        var practice = mock(Practice.class);
        var catalog = mock(Catalog.class);
        var runs = mock(Runs.class);
        var learning = mock(Learning.class);
        var provider = mock(AIProvider.class);
        UUID generation = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        UUID revisionId = UUID.randomUUID();
        UUID providerVersion = UUID.randomUUID();
        doAnswer(call -> call.<Supplier<?>>getArgument(1).get()).when(db).write(eq(generation), any());
        var current = mock(Catalog.Detail.class);
        when(current.sourceVersion()).thenReturn("nueva");
        when(catalog.detail(595)).thenReturn(current);
        when(runs.run(runId)).thenReturn(new Runs.Run(runId, 595, revisionId, "anterior",
                "DONE", Comparison.VERSION, null, null, null, null, Language.JAVA));
        when(practice.revision(595, revisionId)).thenReturn(
                new Practice.Revision(revisionId, "class solution {}", "Ejecución", "RUN", null, null, Language.JAVA));
        when(provider.info()).thenReturn(new AIProvider.Info(
                true, "Prueba", "modelo", null, true, providerVersion, false, null));
        when(learning.workspace()).thenReturn(new Learning.Workspace(generation, UUID.randomUUID(),
                new Learning.Preferences("", 25, List.of(), List.of(2), true, List.of(), "hibrido-v2"), List.of()));

        new Tutor(db, practice, catalog, runs, learning, provider).ask(595, generation,
                new Tutor.Ask(Tutor.Action.REVIEW, 3, "", null, revisionId, runId, true,
                        false, Language.JAVA, providerVersion));

        var values = ArgumentCaptor.forClass(Object[].class);
        verify(db).one(startsWith("INSERT INTO tutoring"), any(), values.capture());
        assertThat(values.getValue()).startsWith(595, revisionId, "anterior", runId);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sharesOnlyPublicStatementContextFromTheCapturedSource(boolean sameSource) throws Exception {
        var json = new ObjectMapper();
        var db = spy(new Db(mock(JdbcTemplate.class), json, null));
        var practice = mock(Practice.class);
        var catalog = mock(Catalog.class);
        var learning = mock(Learning.class);
        var provider = mock(AIProvider.class);
        UUID revisionId = UUID.randomUUID();
        UUID providerVersion = UUID.randomUUID();
        String code = "class solution {}";
        var review = new Tutor.Review(UUID.randomUUID(), 595, revisionId, sameSource ? "actual" : "anterior",
                null, Tutor.Action.REVIEW, 3, "Practicar el formato", "Prueba", "modelo", "prueba", "RUNNING",
                null, null, OffsetDateTime.now(), providerVersion);
        doReturn(review).when(db).write(isNull(), any());
        when(practice.revision(595, revisionId)).thenReturn(
                new Practice.Revision(revisionId, code, "Consulta", "TUTOR", null, OffsetDateTime.now(), Language.JAVA));
        when(learning.workspace()).thenReturn(new Learning.Workspace(
                UUID.randomUUID(), UUID.randomUUID(), Learning.Preferences.defaults(), List.of()));
        var problem = mock(Catalog.Problem.class);
        when(problem.title()).thenReturn("Título del catálogo");
        var study = mock(Practice.Study.class);
        when(study.privateStatement()).thenReturn("Enunciado privado sintético");
        when(study.notes()).thenReturn("Nota privada sintética");
        var source = json.createObjectNode().put("title", "Título público").put("limits", "Un segundo");
        when(catalog.detail(595)).thenReturn(new Catalog.Detail(problem, source,
                json.createObjectNode().put("summary", "Resumen público"), null, "actual", null, null, Map.of(),
                study, List.of(sample(Practice.Origin.PUBLIC, "actual", "1\n"))));

        new Tutor(db, practice, catalog, mock(Runs.class), learning, provider).work();

        var captured = ArgumentCaptor.forClass(JsonNode.class);
        verify(provider).explain(eq(providerVersion), anyString(), captured.capture(), eq(false), any());
        var context = captured.getValue();
        assertThat(context.path("código").asText()).isEqualTo(code);
        assertThat(context.path("preferencias").asText()).isEqualTo("Practicar el formato");
        assertThat(context.toString()).doesNotContain("Enunciado privado sintético", "Nota privada sintética");
        assertThat(context.has("objetivo")).isFalse();
        if (sameSource) {
            assertThat(context.path("título").asText()).isEqualTo("Título público");
            assertThat(context.path("ficha").path("summary").asText()).isEqualTo("Resumen público");
            assertThat(context.path("límites").asText()).isEqualTo("Un segundo");
            assertThat(context.path("muestraPública").path("salidaEsperada").asText()).isEqualTo("1\n");
        } else {
            assertThat(context.has("título") || context.has("ficha") || context.has("límites") ||
                    context.has("muestraPública")).isFalse();
        }
    }

    private static Practice.Case sample(Practice.Origin origin, String version, String expected) {
        return new Practice.Case(UUID.randomUUID(), origin, "Muestra", "3433\n-1\n", expected, version,
                null, null, OffsetDateTime.now());
    }
}
