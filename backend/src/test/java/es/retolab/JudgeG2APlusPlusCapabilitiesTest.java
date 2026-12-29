package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** TDD de capacidades G2-A++: autoSubmit y backgroundTab fail-closed por defecto y doble compuerta G1. */
@Testcontainers
class JudgeG2APlusPlusCapabilitiesTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "liokkefmgjlcllmdpdggpofhofifmbho";
    private static final int API_PORT = 8741;

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;

    @TempDir
    Path tempDir;

    private Path g1File;
    private JudgeBridgeSecurityTest.MutableClock clock;
    private UUID workspaceGen;

    @BeforeAll
    static void setupDb() {
        postgres.start();
        var ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        json = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        db = new Db(jdbc, json, tx);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void setup() {
        clock = new JudgeBridgeSecurityTest.MutableClock(
                Instant.now().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
        workspaceGen = jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
        g1File = tempDir.resolve("g1-auth.json");
    }

    private void writeG1(List<String> scopes, LocalDate validUntil, boolean revoked) throws IOException {
        LocalDate received = clock.instant().atZone(ZoneOffset.UTC).toLocalDate();
        String scopesJson = json.writeValueAsString(scopes);
        Files.writeString(g1File, """
                {
                  "schemaVersion": 1,
                  "gate": "G1",
                  "status": "%s",
                  "revoked": %s,
                  "revokedAt": %s,
                  "mode": "G2_A_EXPERIMENTAL",
                  "operator": "aceptaelreto.com",
                  "provenance": "https://aceptaelreto.com/doc/contact.php",
                  "receivedDate": "%s",
                  "validUntil": "%sT23:00:00Z",
                  "manualSubmitOnly": true,
                  "lookupAllowed": false,
                  "scopes": %s,
                  "browsers": ["chrome", "chromium", "brave"],
                  "languages": ["JAVA", "C", "CPP"],
                  "allowedExtensionIds": ["%s"]
                }
                """.formatted(
                revoked ? "REVOKED" : "ACTIVE",
                revoked,
                revoked ? "\"2026-12-29T00:00:00Z\"" : "null",
                received,
                validUntil,
                scopesJson,
                EXT_A), StandardCharsets.UTF_8);
    }

    private static List<String> scopesG2APlus() {
        return List.of("form_autofill", "passive_submission_id", "passive_submission_verdict",
                "local_private_storage", "direct_ce_only");
    }

    private static List<String> scopesG2APlusPlus() {
        return List.of("form_autofill", "passive_submission_id", "passive_submission_verdict",
                "local_private_storage", "direct_ce_only",
                "user_initiated_auto_submit", "background_submission_tab");
    }

    @Test
    void autoSubmitAndBackgroundTabDisabledByDefaultAndRequireDoubleGateAndDependencies() throws Exception {
        LocalDate until = clock.instant().atZone(ZoneOffset.UTC).toLocalDate().plusDays(89);
        writeG1(scopesG2APlusPlus(), until, false);

        // 1) Flags apagados por defecto aunque el manifiesto tenga los 7 alcances
        var flagsOff = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, true, false, false);
        assertThat(flagsOff.isEnabled()).isTrue();
        assertThat(flagsOff.isVerdictObserveEnabled()).isTrue();
        assertThat(flagsOff.isBackgroundTabEnabled()).isFalse();
        assertThat(flagsOff.isAutoSubmitEnabled()).isFalse();
        assertThat(flagsOff.status().autoSubmit()).isFalse();
        assertThat(flagsOff.status().backgroundTab()).isFalse();

        // 2) autoSubmit=true sin backgroundTab=true o sin verdictObserve=true falla cerrado
        var noBg = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, true, true, false);
        assertThat(noBg.isBackgroundTabEnabled()).isFalse();
        assertThat(noBg.isAutoSubmitEnabled()).isFalse();

        var noVerdict = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, false, true, true);
        assertThat(noVerdict.isBackgroundTabEnabled()).isTrue();
        assertThat(noVerdict.isAutoSubmitEnabled()).isFalse();

        // 3) Todos los flags encendidos + manifiesto solo G2-A+ (5 alcances) -> autoSubmit/backgroundTab=false
        writeG1(scopesG2APlus(), until, false);
        var missingScopes = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, true, true, true);
        assertThat(missingScopes.isVerdictObserveEnabled()).isTrue();
        assertThat(missingScopes.isBackgroundTabEnabled()).isFalse();
        assertThat(missingScopes.isAutoSubmitEnabled()).isFalse();

        // 4) Manifiesto con 7 alcances + todos los flags -> habilita G2-A++ y mantiene lookup/receipt=false
        writeG1(scopesG2APlusPlus(), until, false);
        var enabled = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, true, true, true);
        assertThat(enabled.isEnabled()).isTrue();
        assertThat(enabled.isVerdictObserveEnabled()).isTrue();
        assertThat(enabled.isBackgroundTabEnabled()).isTrue();
        assertThat(enabled.isAutoSubmitEnabled()).isTrue();
        assertThat(enabled.contribute().lookup()).isFalse();
        assertThat(enabled.contribute().receipt()).isFalse();
        assertThat(enabled.status().autoSubmit()).isTrue();
        assertThat(enabled.status().backgroundTab()).isTrue();

        var issued = enabled.startPairing(workspaceGen, EXT_A);
        var session = enabled.completePairing(issued.code(), EXT_A, API_PORT);
        assertThat(session.verdictObserve()).isTrue();
        assertThat(session.autoSubmit()).isTrue();
        assertThat(session.backgroundTab()).isTrue();

        // 5) Exposición coherente en /api/v1/services
        AIProvider aiStub = new AIProvider() {
            @Override public Info info() {
                return new Info(false, "", "", null, true, null, false, null);
            }
            @Override public Answer explain(UUID v, String i, com.fasterxml.jackson.databind.JsonNode c,
                                            boolean a, java.util.function.BooleanSupplier x) {
                throw new UnsupportedOperationException();
            }
        };
        CodeRunner runnerStub = new CodeRunner() {
            @Override public java.util.Map<Language, Profile> profiles() { return java.util.Map.of(); }
            @Override public Result execute(UUID a, Language l, String c, String s,
                                            java.util.function.Consumer<String> p,
                                            java.util.function.BooleanSupplier x) {
                throw new UnsupportedOperationException();
            }
        };
        var wsApi = new WorkspaceApi(null, null, null, null, null,
                new Tutor(db, null, null, null, null, aiStub), null,
                runnerStub, null, null, null, null, null, null,
                null, null, null, List.of(enabled));
        var mvc = MockMvcBuilders.standaloneSetup(wsApi).build();
        mvc.perform(get("/api/v1/services"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.judge.manual").value(true))
                .andExpect(jsonPath("$.judge.assist").value(true))
                .andExpect(jsonPath("$.judge.verdictObserve").value(true))
                .andExpect(jsonPath("$.judge.autoSubmit").value(true))
                .andExpect(jsonPath("$.judge.backgroundTab").value(true))
                .andExpect(jsonPath("$.judge.lookup").value(false))
                .andExpect(jsonPath("$.judge.receipt").value(false));

        // 6) Revocación o expiración en caliente desactiva inmediatamente autoSubmit y backgroundTab
        writeG1(scopesG2APlusPlus(), until, true);
        assertThat(enabled.isAutoSubmitEnabled()).isFalse();
        assertThat(enabled.isBackgroundTabEnabled()).isFalse();
        assertThat(enabled.status().paired()).isFalse();
    }

    @Test
    void rejectsOver90DaysAndPartialUnapprovedG2APlusPlusScopes() throws Exception {
        LocalDate over90 = clock.instant().atZone(ZoneOffset.UTC).toLocalDate().plusDays(91);
        writeG1(scopesG2APlusPlus(), over90, false);
        var sec = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, API_PORT,
                g1File, true, true, true);
        assertThat(sec.isEnabled()).isFalse();
        assertThat(sec.isAutoSubmitEnabled()).isFalse();
        assertThat(sec.isBackgroundTabEnabled()).isFalse();

        // Alcance prohibido 'auto_submit' genérico nunca se acepta
        LocalDate until = clock.instant().atZone(ZoneOffset.UTC).toLocalDate().plusDays(30);
        writeG1(List.of("form_autofill", "passive_submission_id", "passive_submission_verdict",
                "local_private_storage", "direct_ce_only", "auto_submit", "background_submission_tab"),
                until, false);
        assertThat(sec.isEnabled()).isFalse();
        assertThat(sec.isAutoSubmitEnabled()).isFalse();

        // Combinaciones parciales de alcances G2-A++ siempre rechazadas fail-closed
        for (List<String> partial : List.of(
                List.of("form_autofill", "passive_submission_id", "passive_submission_verdict",
                        "local_private_storage", "direct_ce_only", "background_submission_tab"),
                List.of("form_autofill", "passive_submission_id", "passive_submission_verdict",
                        "local_private_storage", "direct_ce_only", "user_initiated_auto_submit"),
                List.of("form_autofill", "passive_submission_id", "local_private_storage", "direct_ce_only",
                        "user_initiated_auto_submit", "background_submission_tab")
        )) {
            writeG1(partial, until, false);
            assertThat(sec.isEnabled()).isFalse();
            assertThat(sec.isBackgroundTabEnabled()).isFalse();
            assertThat(sec.isAutoSubmitEnabled()).isFalse();
        }
    }
}
