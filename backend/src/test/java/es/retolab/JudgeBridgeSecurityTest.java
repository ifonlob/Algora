package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** T07, T10–T12, T14–T15: seguridad, TTLs, carreras, cubos aislados y nonces de J-06. */
@Testcontainers
class JudgeBridgeSecurityTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static final String EXT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String EXT_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    private static final int PORT = 8741;

    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Catalog catalog;
    private static Learning learning;

    private MutableClock clock;
    @TempDir
    Path g1FixtureDir;

    static final class MutableClock extends Clock {
        private Instant current;
        private final ZoneId zone;

        MutableClock(Instant initial, ZoneId zone) {
            this.current = initial;
            this.zone = zone;
        }

        void advance(Duration duration) {
            current = current.plus(duration);
        }

        @Override public ZoneId getZone() { return zone; }
        @Override public Clock withZone(ZoneId zone) { return new MutableClock(current, zone); }
        @Override public Instant instant() { return current; }
    }

    @BeforeAll
    static void setupDatabase() {
        postgres.start();
        var ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        jdbc = new JdbcTemplate(ds);
        json = new ObjectMapper().findAndRegisterModules();
        var tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        org.flywaydb.core.Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        db = new Db(jdbc, json, tx);
        practice = new Practice(db);
        catalog = new Catalog(db, practice);
        learning = new Learning(db, catalog, practice);
    }

    @AfterAll
    static void teardown() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void reset() {
        clock = new MutableClock(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC);
        jdbc.update("DELETE FROM judge_intent_event");
        jdbc.update("DELETE FROM judge_intent");
        jdbc.update("DELETE FROM judge_profile");
    }

    private UUID generation() {
        return jdbc.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    static Path writeSyntheticG1Fixture(Path dir, Clock clock, Set<String> extensionIds) {
        try {
            LocalDate received = clock.instant().atZone(ZoneOffset.UTC).toLocalDate();
            LocalDate validUntil = received.plusDays(30);
            String extList = extensionIds.isEmpty()
                    ? ""
                    : ",\n  \"allowedExtensionIds\": ["
                    + extensionIds.stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(", "))
                    + "]";
            String jsonBody = """
                    {
                      "schemaVersion": 1,
                      "gate": "G1",
                      "status": "ACTIVE",
                      "revoked": false,
                      "revokedAt": null,
                      "mode": "G2_A_EXPERIMENTAL",
                      "operator": "aceptaelreto.com",
                      "provenance": "https://aceptaelreto.com/doc/contact.php",
                      "receivedDate": "%s",
                      "validUntil": "%s",
                      "manualSubmitOnly": true,
                      "lookupAllowed": false,
                      "scopes": ["form_autofill", "passive_submission_id", "local_private_storage", "direct_ce_only"],
                      "browsers": ["chrome", "chromium", "brave"],
                      "languages": ["JAVA", "C", "CPP"]%s
                    }
                    """.formatted(received, validUntil, extList);
            Path target = dir.resolve("synthetic-g1-" + UUID.randomUUID() + ".json");
            Files.writeString(target, jsonBody);
            return target;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private JudgeBridgeSecurity enabledSecurity(Set<String> ids) {
        Path fixture = writeSyntheticG1Fixture(g1FixtureDir, clock, ids);
        return new JudgeBridgeSecurity(db, true, ids, clock, PORT, fixture);
    }

    @Test
    void desktopRejectsReplacementEvenWhenBothManifestsAreValid() throws Exception {
        Path file = writeSyntheticG1Fixture(g1FixtureDir, clock, Set.of(EXT_A));
        String hash = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, file,
                false, false, false, hash);
        var code = security.startPairing(generation(), EXT_A);
        security.completePairing(code.code(), EXT_A, PORT);
        assertThat(security.status().paired()).isTrue();
        String original = Files.readString(file);
        Files.writeString(file, original + "\n");
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, file).isEnabled()).isTrue();
        assertThat(security.isEnabled()).isFalse();
        Files.writeString(file, original);
        assertThat(security.isEnabled()).isTrue();
        assertThat(security.status().paired()).isFalse();
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, file,
                false, false, false, "   ").isEnabled()).isFalse();
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, file,
                false, false, false, hash.toUpperCase(java.util.Locale.ROOT)).isEnabled()).isFalse();
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, file,
                false, false, false, "0".repeat(64)).isEnabled()).isFalse();
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, file,
                false, false, false, null).isEnabled()).isTrue();
    }

    @Test
    void failClosedWhenEnabledWithoutG1AuthFile() {
        var noFile = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT);
        assertThat(noFile.isStaticallyConfigured()).isFalse();
        assertThat(noFile.isEnabled()).isFalse();
        assertThat(noFile.contribute().assist()).isFalse();
        assertThat(noFile.contribute().lookup()).isFalse();
        assertThat(noFile.status().enabled()).isFalse();
        assertThatThrownBy(() -> noFile.startPairing(generation(), EXT_A))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");

        var emptyProp = new JudgeBridgeSecurity(db, true, EXT_A, PORT, "");
        assertThat(emptyProp.isStaticallyConfigured()).isFalse();
        assertThat(emptyProp.isEnabled()).isFalse();
        assertThatThrownBy(() -> emptyProp.startPairing(generation(), EXT_A))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");

        var blankProp = new JudgeBridgeSecurity(db, true, EXT_A, PORT, "   ");
        assertThat(blankProp.isStaticallyConfigured()).isFalse();
        assertThat(blankProp.isEnabled()).isFalse();
        assertThatThrownBy(() -> blankProp.startPairing(generation(), EXT_A))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");
    }

    @Test
    void failClosedWhenDisabledOrNoValidExtensionIds() {
        var disabled = new JudgeBridgeSecurity(db, false, Set.of(EXT_A), clock, PORT);
        assertThat(disabled.isEnabled()).isFalse();
        assertThat(disabled.contribute().assist()).isFalse();
        assertThat(disabled.contribute().lookup()).isFalse();
        assertThat(disabled.contribute().receipt()).isFalse();
        assertThat(disabled.contribute().reason()).contains("G1");
        assertThatThrownBy(() -> disabled.startPairing(generation(), EXT_A))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403);

        var emptyIds = enabledSecurity(Set.of());
        assertThat(emptyIds.isEnabled()).isFalse();
        assertThat(emptyIds.contribute().assist()).isFalse();

        var invalidOnly = enabledSecurity(Set.of("INVALID", "qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqq", "aaaa"));
        assertThat(invalidOnly.isEnabled()).isFalse();
        assertThat(invalidOnly.allowedExtensionIds()).isEmpty();

        var parsed = JudgeBridgeSecurity.parseExtensionIds(" " + EXT_A + " , bad-id , " + EXT_B + " , qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqq ");
        assertThat(parsed).containsExactlyInAnyOrder(EXT_A, EXT_B);

        var active = enabledSecurity(Set.of(EXT_A));
        assertThat(active.isEnabled()).isTrue();
        assertThat(active.contribute().assist()).isTrue();
        assertThat(active.contribute().reason()).isNull();
    }

    @Test
    void pairingTtlIs90SecondsAndSingleUse() {
        var security = enabledSecurity(Set.of(EXT_A, EXT_B));
        UUID gen = generation();

        var issued = security.startPairing(gen, EXT_A);
        assertThat(issued.code()).matches("^[A-Za-z0-9_-]{43}$");
        assertThat(security.status().pendingChallengeId()).isNotNull().isEqualTo(issued.challengeId());
        assertThatThrownBy(() -> security.completePairing(issued.challengeId().toString(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        assertThat(issued.port()).isEqualTo(PORT);
        assertThat(issued.expiresAt().toInstant()).isEqualTo(clock.instant().plusSeconds(90));

        // Extensión o puerto erróneo rechazan sin consumir el reto.
        assertThatThrownBy(() -> security.completePairing(issued.code(), EXT_B, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        assertThatThrownBy(() -> security.completePairing(issued.code(), EXT_A, PORT + 1))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        assertThatThrownBy(() -> security.completePairing("wrong-code", EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // Un solo uso exitoso.
        assertThat(security.status().pendingChallengeId()).isEqualTo(issued.challengeId());
        var session = security.completePairing(issued.code(), EXT_A, PORT);
        assertThat(security.status().pendingChallengeId()).isNull();
        assertThat(session.token()).matches("^[A-Za-z0-9_-]{43}$");
        assertThatThrownBy(() -> security.completePairing(issued.code(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // Caducidad exacta a los 90 segundos.
        var replaced = security.startPairing(gen, EXT_A);
        var expiring = security.startPairing(gen, EXT_A);
        assertThat(security.status().paired()).isTrue();
        assertThat(security.status().pendingChallengeId()).isEqualTo(expiring.challengeId())
                .isNotEqualTo(replaced.challengeId());
        clock.advance(Duration.ofSeconds(90));
        assertThat(security.status().pendingChallengeId()).isNull();
        assertThatThrownBy(() -> security.completePairing(expiring.code(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
    }

    @Test
    void completePairingConcurrentRaceAllowsExactlyOneWinner() throws Exception {
        var security = enabledSecurity(Set.of(EXT_A));
        var issued = security.startPairing(generation(), EXT_A);

        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        var successes = new AtomicInteger();
        var failures = new AtomicInteger();

        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        security.completePairing(issued.code(), EXT_A, PORT);
                        successes.incrementAndGet();
                    } catch (Api api) {
                        if (api.status == 401) failures.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(successes.get()).isEqualTo(1);
        assertThat(failures.get()).isEqualTo(1);
    }

    @Test
    void sessionIdle10mAndAbsolute30mTtlNotExtendedByFailuresOrOptions() {
        var security = enabledSecurity(Set.of(EXT_A));
        Instant t0 = clock.instant();
        var issued = security.startPairing(generation(), EXT_A);
        var session = security.completePairing(issued.code(), EXT_A, PORT);
        String bearer = "Bearer " + session.token();

        assertThat(session.idleExpiresAt().toInstant()).isEqualTo(t0.plus(Duration.ofMinutes(10)));
        assertThat(session.expiresAt().toInstant()).isEqualTo(t0.plus(Duration.ofMinutes(30)));

        // Petición válida a +5m desliza inactivo a +15m, pero no absoluto (+30m).
        clock.advance(Duration.ofMinutes(5));
        var view = security.authenticate(bearer, EXT_A, PORT);
        assertThat(view.idleExpiresAt()).isEqualTo(t0.plus(Duration.ofMinutes(15)));
        assertThat(view.expiresAt()).isEqualTo(t0.plus(Duration.ofMinutes(30)));

        // Fallos y OPTIONS a +13m NO extienden TTL.
        clock.advance(Duration.ofMinutes(8));
        assertThatThrownBy(() -> security.authenticate("Bearer invalid-token", EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        assertThat(security.allowOptionsRequest()).isTrue();
        assertThat(security.status().idleExpiresAt().toInstant()).isEqualTo(t0.plus(Duration.ofMinutes(15)));

        // A +15m 1s ya caducó por inactividad.
        clock.advance(Duration.ofMinutes(2).plusSeconds(1));
        assertThatThrownBy(() -> security.authenticate(bearer, EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        assertThat(security.status().paired()).isFalse();

        // Nueva sesión: el deslizamiento jamás supera createdAt + 30m.
        Instant t1 = clock.instant();
        var second = security.completePairing(security.startPairing(generation(), EXT_A).code(), EXT_A, PORT);
        String bearer2 = "Bearer " + second.token();
        clock.advance(Duration.ofMinutes(8));
        security.authenticate(bearer2, EXT_A, PORT);
        clock.advance(Duration.ofMinutes(8));
        security.authenticate(bearer2, EXT_A, PORT);
        clock.advance(Duration.ofMinutes(8)); // t1 + 24m
        var nearEnd = security.authenticate(bearer2, EXT_A, PORT);
        assertThat(nearEnd.idleExpiresAt()).isEqualTo(t1.plus(Duration.ofMinutes(30)));
        assertThat(nearEnd.expiresAt()).isEqualTo(t1.plus(Duration.ofMinutes(30)));

        clock.advance(Duration.ofMinutes(6)); // t1 + 30m exacto
        assertThatThrownBy(() -> security.authenticate(bearer2, EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
    }

    @Test
    void anonymousFailuresNeverRevokeOrThrottleLegitimatePair() {
        var security = enabledSecurity(Set.of(EXT_A));
        var issued = security.startPairing(generation(), EXT_A);
        var session = security.completePairing(issued.code(), EXT_A, PORT);
        String validBearer = "Bearer " + session.token();

        int count401 = 0;
        int count429 = 0;
        for (int i = 0; i < 15; i++) {
            try {
                security.authenticate("Bearer bad-" + i, EXT_A, PORT);
            } catch (Api api) {
                if (api.status == 401) count401++;
                else if (api.status == 429) count429++;
            }
        }
        assertThat(count401).isEqualTo(10);
        assertThat(count429).isEqualTo(5);

        // El par legítimo sigue activo y su cubo no se vio afectado.
        var authenticated = security.authenticate(validBearer, EXT_A, PORT);
        assertThat(authenticated.extensionId()).isEqualTo(EXT_A);
        assertThat(security.status().paired()).isTrue();
    }

    @Test
    void tenAnonymousBearerFailuresDoNotBlockValidCompletePairing() {
        var security = enabledSecurity(Set.of(EXT_A));
        UUID gen = generation();

        for (int i = 0; i < 10; i++) {
            String bad = "Bearer bad-" + i;
            assertThatThrownBy(() -> security.authenticate(bad, EXT_A, PORT))
                    .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        }
        assertThatThrownBy(() -> security.authenticate("Bearer bad-overflow", EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 429);

        // El cubo de emparejamiento es independiente: un completePairing legítimo sigue funcionando.
        var issued = security.startPairing(gen, EXT_A);
        var session = security.completePairing(issued.code(), EXT_A, PORT);
        assertThat(session.token()).matches("^[A-Za-z0-9_-]{43}$");
        assertThat(security.status().paired()).isTrue();
    }

    @Test
    void noncesAreSingleUseAndHardCappedAt2048PerPair() {
        var security = enabledSecurity(Set.of(EXT_A));
        var session = security.completePairing(security.startPairing(generation(), EXT_A).code(), EXT_A, PORT);
        var view = security.authenticate("Bearer " + session.token(), EXT_A, PORT);

        assertThatThrownBy(() -> security.consumeNonce(view, "short"))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 400);
        assertThatThrownBy(() -> security.consumeNonce(view, "bad nonce with space"))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 400);
        assertThatThrownBy(() -> security.consumeNonce(view, "a".repeat(65)))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 400);

        security.consumeNonce(view, "nonce_0000");
        assertThatThrownBy(() -> security.consumeNonce(view, "nonce_0000"))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 409);

        for (int i = 1; i < 2048; i++) {
            security.consumeNonce(view, "nonce_" + String.format("%04d", i));
        }
        assertThatThrownBy(() -> security.consumeNonce(view, "nonce_overflow"))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 429);

        // Tras revocar y volver a emparejar, los nonces se purgan.
        security.revoke(generation());
        var second = security.completePairing(security.startPairing(generation(), EXT_A).code(), EXT_A, PORT);
        var view2 = security.authenticate("Bearer " + second.token(), EXT_A, PORT);
        security.consumeNonce(view2, "nonce_0000");
    }

    @Test
    void secretDtosRedactToStringAndHideWriteOnlyFields() throws Exception {
        var security = enabledSecurity(Set.of(EXT_A));
        var pairing = security.startPairing(generation(), EXT_A);
        assertThat(pairing.toString()).doesNotContain(pairing.code());

        var completeReq = new JudgeBridgeSecurity.CompletePairingRequest(pairing.code());
        assertThat(completeReq.toString()).doesNotContain(pairing.code());
        assertThat(json.writeValueAsString(completeReq)).doesNotContain(pairing.code());

        var session = security.completePairing(pairing.code(), EXT_A, PORT);
        assertThat(session.toString()).doesNotContain(session.token());

        String secretCode = "public class Main { /* SECRET_SENTINEL */ }";
        var claim = new JudgeBridgeApi.ClaimResponse(
                UUID.randomUUID(), 116, UUID.randomUUID(), Language.JAVA,
                secretCode, secretCode.length(), "a".repeat(64), 1L, 2L);
        assertThat(claim.toString()).doesNotContain("SECRET_SENTINEL");

        String statusJson = json.writeValueAsString(security.status());
        assertThat(statusJson).doesNotContain(pairing.code());
        assertThat(statusJson).doesNotContain(session.token());
        assertThat(statusJson).doesNotContain("Hash");
    }

    @Test
    void revokesOnHookAndRejectsMidPairingEpochOrWorkspaceChange() {
        var security = enabledSecurity(Set.of(EXT_A));
        var judge = new JudgeSubmissions(db, practice, learning, java.util.List.of(security));
        UUID gen = generation();

        var session = security.completePairing(security.startPairing(gen, EXT_A).code(), EXT_A, PORT);
        security.onWorkspaceReplaced(gen);
        security.onWorkspaceReplaced(gen); // idempotente
        assertThat(security.status().paired()).isFalse();
        assertThatThrownBy(() -> security.authenticate("Bearer " + session.token(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // Cambio de perfil vía servicio revoca el reto inmediatamente vía hook (401).
        var pairingHook = security.startPairing(gen, EXT_A);
        judge.updateProfile(gen, "12345");
        assertThatThrownBy(() -> security.completePairing(pairingHook.code(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // Cambio de época en BD sin hook (carrera TOCTOU) rechaza en withCommittedWorkspace con 409.
        var pairingEpoch = security.startPairing(gen, EXT_A);
        jdbc.update("UPDATE judge_profile SET epoch = epoch + 1 WHERE id = 1");
        assertThatThrownBy(() -> security.completePairing(pairingEpoch.code(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 409);

        // Cambio de generación de espacio en BD sin hook rechaza en withCommittedWorkspace con 409.
        var pairingGen = security.startPairing(gen, EXT_A);
        jdbc.update("UPDATE workspace SET generation = gen_random_uuid()");
        assertThatThrownBy(() -> security.completePairing(pairingGen.code(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 409);
    }

    private static String validG1Json(String status, boolean revoked, String validUntil,
                                      boolean lookupAllowed, String scopesJson) {
        return """
                {
                  "schemaVersion": 1,
                  "gate": "G1",
                  "status": "%s",
                  "revoked": %s,
                  "revokedAt": %s,
                  "mode": "G2_A_EXPERIMENTAL",
                  "operator": "aceptaelreto.com",
                  "provenance": "https://aceptaelreto.com/doc/contact.php",
                  "receivedDate": "2026-12-28",
                  "validUntil": "%s",
                  "manualSubmitOnly": true,
                  "lookupAllowed": %s,
                  "scopes": %s,
                  "browsers": ["chrome", "chromium", "brave"],
                  "languages": ["JAVA", "C", "CPP"],
                  "allowedExtensionIds": ["%s"]
                }
                """.formatted(
                status,
                revoked,
                revoked ? "\"2026-12-29T00:00:00Z\"" : "null",
                validUntil,
                lookupAllowed,
                scopesJson,
                EXT_A);
    }

    @Test
    void g1ExpirationDuringActiveSessionImmediatelyBlocksAndRevokesWithoutManualStatus(@TempDir Path tempDir)
            throws Exception {
        Path authFile = tempDir.resolve("g1-auth.json");
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes));
        clock = new MutableClock(Instant.parse("2027-03-28T23:59:59Z"), ZoneOffset.UTC);

        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile);
        UUID gen = generation();
        var pairing = security.startPairing(gen, EXT_A);
        var session = security.completePairing(pairing.code(), EXT_A, PORT);
        String bearer = "Bearer " + session.token();

        assertThat(security.authenticate(bearer, EXT_A, PORT).extensionId()).isEqualTo(EXT_A);
        assertThat(security.allowsCorsOrigin(EXT_A)).isTrue();
        assertThat(security.contribute().assist()).isTrue();
        assertThat(security.contribute().lookup()).isFalse();

        // Avanzar exactamente 1 segundo: G1 expira en caliente sin llamar manualmente a status().
        clock.advance(Duration.ofSeconds(1));
        assertThatThrownBy(() -> security.authenticate(bearer, EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");
        assertThatThrownBy(() -> security.startPairing(gen, EXT_A))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");
        assertThat(security.allowsCorsOrigin(EXT_A)).isFalse();
        assertThat(security.contribute().assist()).isFalse();
        assertThat(security.contribute().lookup()).isFalse();
        var st = security.status();
        assertThat(st.enabled()).isFalse();
        assertThat(st.paired()).isFalse();
    }

    @Test
    void g1RevocationOrCorruptionOnDiskImmediatelyBlocksActiveSession(@TempDir Path tempDir)
            throws Exception {
        Path authFile = tempDir.resolve("g1-auth.json");
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes));
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);

        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile);
        UUID gen = generation();
        var session = security.completePairing(security.startPairing(gen, EXT_A).code(), EXT_A, PORT);
        String bearer = "Bearer " + session.token();
        assertThat(security.authenticate(bearer, EXT_A, PORT).extensionId()).isEqualTo(EXT_A);

        // 1) Revocación en disco durante sesión activa.
        Files.writeString(authFile, validG1Json("REVOKED", true, "2027-03-28", false, defaultScopes));
        assertThatThrownBy(() -> security.authenticate(bearer, EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");

        // Restaurar el archivo NO debe resucitar la sesión revocada (debe devolver 401).
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes));
        assertThatThrownBy(() -> security.authenticate(bearer, EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 401);

        // 2) Archivo borrado, lookupAllowed=true, alcance desconocido y symlink bloquean fail-closed.
        var s2 = security.completePairing(security.startPairing(gen, EXT_A).code(), EXT_A, PORT);
        Files.delete(authFile);
        assertThatThrownBy(() -> security.authenticate("Bearer " + s2.token(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403);

        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", true, defaultScopes));
        assertThat(security.isEnabled()).isFalse();

        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false,
                "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\",\"ws_lookup\"]"));
        assertThat(security.isEnabled()).isFalse();

        Path target = tempDir.resolve("real-g1.json");
        Files.writeString(target, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes));
        Path link = tempDir.resolve("link-g1.json");
        Files.createSymbolicLink(link, target);
        var symSecurity = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, link);
        assertThat(symSecurity.isEnabled()).isFalse();

        // 3) Endurecimiento auditado: overflow entero en schemaVersion, browsers/languages, PII y claves duplicadas.
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes)
                .replace("\"schemaVersion\": 1", "\"schemaVersion\": 4294967297"));
        assertThat(security.isEnabled()).isFalse();

        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes)
                .replace("\"chrome\", \"chromium\", \"brave\"", "\"firefox\""));
        assertThat(security.isEnabled()).isFalse();

        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes)
                .replace("\"JAVA\", \"C\", \"CPP\"", "\"PYTHON\""));
        assertThat(security.isEnabled()).isFalse();

        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes)
                .replace("\"gate\": \"G1\",", "\"gate\": \"G1\", \"email\": \"a@b.org\","));
        assertThat(security.isEnabled()).isFalse();

        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes)
                .replace("\"revoked\": false,", "\"revoked\": true, \"revoked\": false,"));
        assertThat(security.isEnabled()).isFalse();
    }

    @Test
    void g1RevocationDuringCompletePairingRacePreventsSessionCreation(@TempDir Path tempDir)
            throws Exception {
        Path authFile = tempDir.resolve("g1-race.json");
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes));
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);

        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile);
        UUID gen = generation();
        var pairing = security.startPairing(gen, EXT_A);

        // Revocar G1 en disco justo antes de completePairing: no debe crear sesión ni devolver bearer.
        Files.writeString(authFile, validG1Json("REVOKED", true, "2027-03-28", false, defaultScopes));
        assertThatThrownBy(() -> security.completePairing(pairing.code(), EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");
        assertThat(security.status().paired()).isFalse();
        assertThat(security.status().enabled()).isFalse();

        // Restaurar el archivo no debe permitir consumir el reto invalidado.
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-28", false, defaultScopes));
        assertThatThrownBy(() -> security.completePairing(pairing.code(), EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 401);
        assertThat(security.status().paired()).isFalse();
    }

    @Test
    void autoPairDisabledByDefaultAndFailClosedOnG1AndExtensionRules() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-autopair-rules.json");
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, defaultScopes));

        var disabledAuto = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile);
        assertThatThrownBy(() -> disabledAuto.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "auto_pair_desactivado");

        Path multiAuthFile = writeSyntheticG1Fixture(
                g1FixtureDir, clock, Set.of(EXT_A, EXT_B));
        var multiExt = new JudgeBridgeSecurity(db, true, Set.of(EXT_A, EXT_B), clock, PORT, multiAuthFile,
                false, false, false, "", true);
        assertThatThrownBy(() -> multiExt.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "extension_no_autorizada");

        var enabled = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true);
        assertThatThrownBy(() -> enabled.autoPair(EXT_B, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "extension_no_autorizada");
        assertThatThrownBy(() -> enabled.autoPair(EXT_A, PORT + 1))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "extension_no_autorizada");

        Files.writeString(authFile, validG1Json("REVOKED", true, "2027-03-20", false, defaultScopes));
        assertThatThrownBy(() -> enabled.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "puente_desactivado");
        assertThat(enabled.status().paired()).isFalse();
    }



    @Test
    void profileChallengeAndRenewGatesFailClosed() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-profile-gates.json");
        String scopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, scopes));
        UUID gen = generation();
        String anyProfile = UUID.randomUUID().toString();
        String anyPub = "A".repeat(43);
        String anySig = "A".repeat(86);

        var disabled = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", false);
        assertThatThrownBy(() -> disabled.issueProfileChallenge(anyProfile, EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "auto_pair_desactivado");
        assertThatThrownBy(() -> disabled.autoPairWithProof(EXT_A, PORT, anyProfile, "AAAAAAAA", anyPub, anySig))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "auto_pair_desactivado");

        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true);
        ProfileProofTestSupport.enroll(security, gen, EXT_A, PORT);
        var state = ProfileProofTestSupport.stateFor(security);
        assertThatThrownBy(() -> security.issueProfileChallenge(state.profileId().toString(), EXT_B, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "extension_no_autorizada");
        assertThatThrownBy(() -> security.issueProfileChallenge(state.profileId().toString(), EXT_A, PORT + 1))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "extension_no_autorizada");
        clock.advance(JudgeBridgeSecurity.SESSION_ABSOLUTE_TTL.plusSeconds(1));
        assertThatThrownBy(() -> security.autoPairWithProof(EXT_A, PORT + 1, state.profileId().toString(),
                "AAAAAAAA", anyPub, anySig))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "extension_no_autorizada");
        assertThatThrownBy(() -> security.autoPairWithProof(EXT_B, PORT, state.profileId().toString(),
                "AAAAAAAA", anyPub, anySig))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "extension_no_autorizada");
    }

    @Test
    void profileProofRejectsTamperReplayCloneAndWrongKey() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-profile-proof.json");
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false,
                "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]"));
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true);
        UUID gen = generation();
        var state = ProfileProofTestSupport.freshState();
        String pub = ProfileProofTestSupport.publicKeyOf(state.keys());

        // Firma manipulada en el alta: se rechaza y no nace sesión.
        var code1 = security.startPairing(gen, EXT_A).code();
        String badSig = ProfileProofTestSupport.signMessage(state.keys(), "mensaje-distinto");
        assertThatThrownBy(() -> security.completePairing(code1, EXT_A, PORT,
                state.profileId().toString(), pub, badSig))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        assertThat(security.status().paired()).isFalse();

        // Alta válida con prueba.
        var code2 = security.startPairing(gen, EXT_A).code();
        String enrollMsg = String.join("\n", "algora-profile-v1", "enroll", EXT_A, String.valueOf(PORT),
                state.profileId().toString(), code2, pub);
        var enrolled = security.completePairing(code2, EXT_A, PORT, state.profileId().toString(), pub,
                ProfileProofTestSupport.signMessage(state.keys(), enrollMsg));
        assertThat(enrolled.profileBound()).isTrue();

        // Reto consumido aunque la firma sea incorrecta: la repetición ya no vale.
        clock.advance(JudgeBridgeSecurity.SESSION_ABSOLUTE_TTL.plusSeconds(1));
        var challenge = security.issueProfileChallenge(state.profileId().toString(), EXT_A, PORT);
        var rotated = ProfileProofTestSupport.freshState();
        String rotatedPub = ProfileProofTestSupport.publicKeyOf(rotated.keys());
        String renewMsg = String.join("\n", "algora-profile-v1", "renew", EXT_A, String.valueOf(PORT),
                state.profileId().toString(), challenge.challenge(), rotatedPub);
        String badRenewSig = ProfileProofTestSupport.signMessage(state.keys(), "otro-mensaje");
        assertThatThrownBy(() -> security.autoPairWithProof(EXT_A, PORT, state.profileId().toString(),
                challenge.challenge(), rotatedPub, badRenewSig))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        String goodSig = ProfileProofTestSupport.signMessage(state.keys(), renewMsg);
        assertThatThrownBy(() -> security.autoPairWithProof(EXT_A, PORT, state.profileId().toString(),
                challenge.challenge(), rotatedPub, goodSig))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // Clon: mismo profileId con otro par de claves no supera la verificación.
        var challenge2 = security.issueProfileChallenge(state.profileId().toString(), EXT_A, PORT);
        var attacker = ProfileProofTestSupport.freshState();
        String attackerPub = ProfileProofTestSupport.publicKeyOf(attacker.keys());
        String attackerMsg = String.join("\n", "algora-profile-v1", "renew", EXT_A, String.valueOf(PORT),
                state.profileId().toString(), challenge2.challenge(), attackerPub);
        assertThatThrownBy(() -> security.autoPairWithProof(EXT_A, PORT, state.profileId().toString(),
                challenge2.challenge(), attackerPub,
                ProfileProofTestSupport.signMessage(attacker.keys(), attackerMsg)))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // Otro profileId no recibe reto.
        assertThatThrownBy(() -> security.issueProfileChallenge(UUID.randomUUID().toString(), EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // Renovación legítima sigue funcionando.
        var renewed = ProfileProofTestSupport.renew(security,
                new ProfileProofTestSupport.State(state.profileId(), state.keys()), EXT_A, PORT);
        assertThat(renewed.profileBound()).isTrue();
        assertThat(renewed.token()).isNotEqualTo(enrolled.token());
    }

    @Test
    void profileBindingPersistsAcrossRestartAndCorruptionFailsClosed() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-profile-persist.json");
        Path cfgDir = g1FixtureDir.resolve("profile-cfg");
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false,
                "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]"));
        UUID gen = generation();
        var s1 = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, null);
        ProfileProofTestSupport.enroll(s1, gen, EXT_A, PORT);
        Path profileFile = cfgDir.resolve(JudgeBridgeSecurity.BRIDGE_PROFILE_FILE_NAME);
        assertThat(profileFile).exists();
        assertThat(java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(profileFile))).isEqualTo("rw-------");

        var s2 = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, null);
        var renewed = ProfileProofTestSupport.renew(s2, ProfileProofTestSupport.stateFor(s1), EXT_A, PORT);
        assertThat(renewed.profileBound()).isTrue();

        Files.writeString(profileFile, "{corrupto");
        Files.setPosixFilePermissions(profileFile,
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        var s3 = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, null);
        var state3 = ProfileProofTestSupport.stateFor(s1);
        assertThatThrownBy(() -> ProfileProofTestSupport.renew(s3, state3, EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);

        // La corrupción no restaura nada sola, pero un alta manual expresa puede revincular.
        var reenrolled = ProfileProofTestSupport.enroll(s3, gen, EXT_A, PORT);
        assertThat(reenrolled.profileBound()).isTrue();
    }

    @Test
    void legacyManualPairingDoesNotBindProfile() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-profile-legacy.json");
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false,
                "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]"));
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true);
        var manual = security.completePairing(
                security.startPairing(generation(), EXT_A).code(), EXT_A, PORT);
        assertThat(manual.profileBound()).isFalse();
        assertThat(security.status().paired()).isTrue();
    }

    @Test
    void extensionIdAloneCannotEnrollOrRenewEvenWithValidG1() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path auth = g1FixtureDir.resolve("profile-g1.json");
        Files.writeString(auth, validG1Json("ACTIVE", false, "2027-03-20", false,
                "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]"));
        var cfg = g1FixtureDir.resolve("profile");
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, auth,
                false, false, false, "", true, cfg, null);
        assertThat(security.isEnabled()).isTrue();
        assertThatThrownBy(() -> security.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class).hasFieldOrPropertyWithValue("status", 401);
        assertThat(security.status().paired()).isFalse();
    }

    @Test
    void autoPairLifecycleActiveConflictExpiryAndManualRevokeBlock() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-autopair-lifecycle.json");
        String scopes = "[\"form_autofill\",\"passive_submission_id\",\"passive_submission_verdict\",\"local_private_storage\",\"direct_ce_only\",\"user_initiated_auto_submit\",\"background_submission_tab\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, scopes));
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                true, true, true, "", true);
        UUID gen = generation();

        var first = ProfileProofTestSupport.enroll(security, gen, EXT_A, PORT);
        assertThat(first.profileBound()).isTrue();
        assertThat(first.token()).isNotBlank();
        assertThat(security.status().paired()).isTrue();
        assertThat(security.authenticate("Bearer " + first.token(), EXT_A, PORT).extensionId()).isEqualTo(EXT_A);

        // Segunda llamada mientras la sesión está activa debe rechazarse con 409.
        assertThatThrownBy(() -> security.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 409)
                .hasFieldOrPropertyWithValue("code", "sesion_activa");

        // Tras caducar la sesión, autoPair renueva limpiamente y revoca el token previo.
        clock.advance(JudgeBridgeSecurity.SESSION_ABSOLUTE_TTL.plusSeconds(1));
        var renewed = ProfileProofTestSupport.autoPair(security, gen, EXT_A, PORT);
        assertThat(renewed.profileBound()).isTrue();
        assertThat(renewed.token()).isNotEqualTo(first.token());
        assertThatThrownBy(() -> security.authenticate("Bearer " + first.token(), EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 401);

        // Tras desvinculación manual (revoke), autoPair queda bloqueado hasta un emparejamiento manual.
        security.revoke(gen);
        assertThat(security.status().manuallyRevoked()).isTrue();
        assertThatThrownBy(() -> security.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "desvinculada_manualmente");

        var manual = security.startPairing(gen, EXT_A);
        var manualSession = security.completePairing(manual.code(), EXT_A, PORT);
        assertThat(security.status().manuallyRevoked()).isFalse();
        assertThat(manualSession.token()).isNotBlank();
        clock.advance(JudgeBridgeSecurity.SESSION_IDLE_TTL.plusSeconds(1));
        var afterManualExpiry = ProfileProofTestSupport.enroll(security, gen, EXT_A, PORT);
        assertThat(afterManualExpiry.token()).isNotEqualTo(manualSession.token());
    }

    @Test
    void autoPairBlockedAfterExtensionUnlink() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-autopair-unlink.json");
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, defaultScopes));
        var security = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true);

        var session = ProfileProofTestSupport.enroll(security, generation(), EXT_A, PORT);
        var view = security.authenticate("Bearer " + session.token(), EXT_A, PORT);
        security.revokeIfCurrentAndIsolate(view.pairId(), view.workspaceGeneration());
        assertThat(security.status().manuallyRevoked()).isTrue();

        assertThatThrownBy(() -> security.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 403)
                .hasFieldOrPropertyWithValue("code", "desvinculada_manualmente");
    }

    @Test
    void manualRevocationPersistsAcrossRestartAndTamperedStateFailsClosed() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-persist-revoke.json");
        Path cfgDir = g1FixtureDir.resolve("desktop-cfg");
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, defaultScopes));
        java.util.List<String> events = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        BridgeControlNotifier notifier = new BridgeControlNotifier() {
            @Override public void notifySessionRevoked(String reason) { events.add("REVOKED:" + reason); }
            @Override public void notifySessionExpired() { events.add("EXPIRED"); }
        };

        // 1. Revocación desde UI persiste bridge-state.json (0600) y sobrevive al reinicio JVM.
        var s1 = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier);
        UUID gen = generation();
        ProfileProofTestSupport.enroll(s1, gen, EXT_A, PORT);
        s1.revoke(gen);
        assertThat(events).contains("REVOKED:manual_revoke");
        Path stateFile = cfgDir.resolve(JudgeBridgeSecurity.BRIDGE_STATE_FILE_NAME);
        assertThat(stateFile).exists();
        assertThat(java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(stateFile))).isEqualTo("rw-------");

        var s2 = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier);
        assertThat(s2.status().manuallyRevoked()).isTrue();
        assertThatThrownBy(() -> s2.autoPair(EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("code", "desvinculada_manualmente");

        // 2. Emparejamiento manual limpia el bloqueo persistido.
        var challenge = s2.startPairing(gen, EXT_A);
        s2.completePairing(challenge.code(), EXT_A, PORT);
        var s3 = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier);
        assertThat(s3.status().manuallyRevoked()).isFalse();

        // 3. Archivo manipulado (0666 o JSON corrupto o symlink) falla cerrado a manuallyRevoked=true.
        Files.writeString(stateFile, "{\"manuallyRevoked\":false}");
        Files.setPosixFilePermissions(stateFile,
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-rw-rw-"));
        var sWorldWritable = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier);
        assertThat(sWorldWritable.status().manuallyRevoked()).isTrue();

        Files.writeString(stateFile, "{broken-json");
        Files.setPosixFilePermissions(stateFile,
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        var sCorrupt = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier);
        assertThat(sCorrupt.status().manuallyRevoked()).isTrue();

        // 4. Expiración notifica al plano de control tanto desde status() como desde authenticate().
        var sess = ProfileProofTestSupport.enroll(s3, gen, EXT_A, PORT);
        assertThat(sess.token()).isNotBlank();
        clock.advance(JudgeBridgeSecurity.SESSION_ABSOLUTE_TTL.plusSeconds(1));
        assertThat(s3.status().paired()).isFalse();
        assertThat(events).contains("EXPIRED");

        events.clear();
        var sess2 = ProfileProofTestSupport.autoPair(s3, gen, EXT_A, PORT);
        clock.advance(JudgeBridgeSecurity.SESSION_IDLE_TTL.plusSeconds(1));
        assertThatThrownBy(() -> s3.authenticate("Bearer " + sess2.token(), EXT_A, PORT))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 401);
        assertThat(events).contains("EXPIRED");

        // 5. Directorio de configuración inseguro (0777) o archivo symlink/hardlink/clave duplicada fallan cerrados.
        Files.writeString(stateFile, "{\"manuallyRevoked\":false,\"manuallyRevoked\":false}");
        Files.setPosixFilePermissions(stateFile,
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier).status().manuallyRevoked()).isTrue();

        Path hardLink = cfgDir.resolve("bridge-state-hard.json");
        Files.writeString(stateFile, "{\"manuallyRevoked\":false}");
        Files.setPosixFilePermissions(stateFile,
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        Files.createLink(hardLink, stateFile);
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier).status().manuallyRevoked()).isTrue();
        Files.delete(hardLink);

        Files.setPosixFilePermissions(cfgDir,
                java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwxrwx"));
        assertThat(new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier).status().manuallyRevoked()).isTrue();
        Files.setPosixFilePermissions(cfgDir,
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));

        // 6. Carrera concurrente completePairing vs revoke mantiene coherencia entre memoria y disco.
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var exec = Executors.newFixedThreadPool(2);
        try {
            var ch = s3.startPairing(gen, EXT_A);
            var f1 = exec.submit(() -> {
                try { barrier.await(5, TimeUnit.SECONDS); } catch (Exception e) { throw new RuntimeException(e); }
                try { s3.completePairing(ch.code(), EXT_A, PORT); } catch (Api ignored) {}
            });
            var f2 = exec.submit(() -> {
                try { barrier.await(5, TimeUnit.SECONDS); } catch (Exception e) { throw new RuntimeException(e); }
                s3.revoke(gen);
            });
            f1.get(10, TimeUnit.SECONDS);
            f2.get(10, TimeUnit.SECONDS);
        } finally {
            exec.shutdownNow();
        }
        var reloaded = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier);
        assertThat(reloaded.status().manuallyRevoked()).isEqualTo(s3.status().manuallyRevoked());
    }

    @Test
    void activePairIdExpiryAndEpochChangeNotifyControlPlane() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-active-pair-notify.json");
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, defaultScopes));
        java.util.List<String> events = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        BridgeControlNotifier notifier = new BridgeControlNotifier() {
            @Override public void notifySessionRevoked(String reason) { events.add("REVOKED:" + reason); }
            @Override public void notifySessionExpired() { events.add("EXPIRED"); }
        };
        var sec = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, null, notifier);
        UUID gen = generation();

        ProfileProofTestSupport.autoPair(sec, gen, EXT_A, PORT);
        clock.advance(JudgeBridgeSecurity.SESSION_IDLE_TTL.plusSeconds(1));
        assertThat(sec.activePairId(gen)).isEmpty();
        assertThat(events).contains("EXPIRED");

        events.clear();
        ProfileProofTestSupport.autoPair(sec, gen, EXT_A, PORT);
        jdbc.update("""
                INSERT INTO judge_profile(id, judge, account_id, epoch, lookup_enabled, updated_at)
                VALUES (1, 'ACEPTA_EL_RETO', '4242', 1, false, now())
                """);
        assertThat(sec.activePairId(gen)).isEmpty();
        assertThat(events).contains("REVOKED:judge_epoch_changed");
    }

    @Test
    void revokeAndUnlinkFailClosedWhenBridgeStateCannotBePersisted() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-persist-fail.json");
        Path cfgDir = g1FixtureDir.resolve("desktop-cfg-fail");
        Files.createDirectories(cfgDir);
        Files.setPosixFilePermissions(cfgDir,
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, defaultScopes));
        java.util.List<String> events = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        BridgeControlNotifier notifier = new BridgeControlNotifier() {
            @Override public void notifySessionRevoked(String reason) { events.add("REVOKED:" + reason); }
            @Override public void notifySessionExpired() { events.add("EXPIRED"); }
        };

        var sec = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, notifier);
        UUID gen = generation();

        // 1. Symlink bridge-state.json: revoke() falla cerrado (500 persistencia_revocacion),
        //    revoca en memoria y notifica al plano de control.
        Path stateFile = cfgDir.resolve(JudgeBridgeSecurity.BRIDGE_STATE_FILE_NAME);
        Path target = g1FixtureDir.resolve("symlink-target.json");
        Files.writeString(target, "{\"manuallyRevoked\":false}");
        Files.createSymbolicLink(stateFile, target);

        ProfileProofTestSupport.enroll(sec, gen, EXT_A, PORT);
        assertThatThrownBy(() -> sec.revoke(gen))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 500)
                .hasFieldOrPropertyWithValue("code", "persistencia_revocacion");
        assertThat(sec.status().paired()).isFalse();
        assertThat(sec.status().manuallyRevoked()).isTrue();
        assertThat(events).contains("REVOKED:manual_revoke");

        // Re-emparejar manualmente limpia el estado en memoria para probar revokeIfCurrentAndIsolate.
        var ch = sec.startPairing(gen, EXT_A);
        var s = sec.completePairing(ch.code(), EXT_A, PORT);
        var view = sec.authenticate("Bearer " + s.token(), EXT_A, PORT);
        events.clear();
        assertThatThrownBy(() -> sec.revokeIfCurrentAndIsolate(view.pairId(), view.workspaceGeneration()))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 500)
                .hasFieldOrPropertyWithValue("code", "persistencia_revocacion");
        assertThat(sec.status().paired()).isFalse();
        assertThat(sec.status().manuallyRevoked()).isTrue();
        assertThat(events).contains("REVOKED:extension_unlink");

        // 2. Fallo real de IOException al mover (bridge-state.json es un directorio no vacío): también falla cerrado.
        Files.delete(stateFile);
        Files.createDirectories(stateFile.resolve("blocker"));
        try {
            var ch2 = sec.startPairing(gen, EXT_A);
            sec.completePairing(ch2.code(), EXT_A, PORT);
            events.clear();
            assertThatThrownBy(() -> sec.revoke(gen))
                    .isInstanceOf(Api.class)
                    .hasFieldOrPropertyWithValue("status", 500)
                    .hasFieldOrPropertyWithValue("code", "persistencia_revocacion");
            assertThat(sec.status().paired()).isFalse();
            assertThat(sec.status().manuallyRevoked()).isTrue();
            assertThat(events).contains("REVOKED:manual_revoke");

            var ch3 = sec.startPairing(gen, EXT_A);
            var s3 = sec.completePairing(ch3.code(), EXT_A, PORT);
            var view3 = sec.authenticate("Bearer " + s3.token(), EXT_A, PORT);
            events.clear();
            assertThatThrownBy(() -> sec.revokeIfCurrentAndIsolate(view3.pairId(), view3.workspaceGeneration()))
                    .isInstanceOf(Api.class)
                    .hasFieldOrPropertyWithValue("status", 500)
                    .hasFieldOrPropertyWithValue("code", "persistencia_revocacion");
            assertThat(sec.status().paired()).isFalse();
            assertThat(sec.status().manuallyRevoked()).isTrue();
            assertThat(events).contains("REVOKED:extension_unlink");
        } finally {
            Files.deleteIfExists(stateFile.resolve("blocker"));
            Files.deleteIfExists(stateFile);
        }

        // 3. desktopConfigDir es symlink: también falla cerrado en revoke().
        Path realCfgDir = g1FixtureDir.resolve("real-cfg-dir");
        Path linkCfgDir = g1FixtureDir.resolve("link-cfg-dir");
        Files.createDirectories(realCfgDir);
        Files.createSymbolicLink(linkCfgDir, realCfgDir);
        var secLinkDir = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, linkCfgDir, notifier);
        events.clear();
        var chLink = secLinkDir.startPairing(gen, EXT_A);
        secLinkDir.completePairing(chLink.code(), EXT_A, PORT);
        assertThatThrownBy(() -> secLinkDir.revoke(gen))
                .isInstanceOf(Api.class)
                .hasFieldOrPropertyWithValue("status", 500)
                .hasFieldOrPropertyWithValue("code", "persistencia_revocacion");
        assertThat(secLinkDir.status().paired()).isFalse();
        assertThat(secLinkDir.status().manuallyRevoked()).isTrue();
        assertThat(events).contains("REVOKED:manual_revoke");
    }

    @Test
    void completePairingPersistenceFailureRestoresManualRevokeAndSession() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-29T12:00:00Z"), ZoneOffset.UTC);
        Path authFile = g1FixtureDir.resolve("g1-profile-persist-fail.json");
        Path cfgDir = g1FixtureDir.resolve("desktop-cfg-profile-fail");
        Files.createDirectories(cfgDir);
        Files.setPosixFilePermissions(cfgDir,
                java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        String defaultScopes = "[\"form_autofill\",\"passive_submission_id\",\"local_private_storage\",\"direct_ce_only\"]";
        Files.writeString(authFile, validG1Json("ACTIVE", false, "2027-03-20", false, defaultScopes));
        var sec = new JudgeBridgeSecurity(db, true, Set.of(EXT_A), clock, PORT, authFile,
                false, false, false, "", true, cfgDir, null);
        UUID gen = generation();

        // Alta y revocación manual previa: manuallyRevoked = true.
        ProfileProofTestSupport.enroll(sec, gen, EXT_A, PORT);
        var state = ProfileProofTestSupport.stateFor(sec);
        sec.revoke(gen);
        assertThat(sec.status().manuallyRevoked()).isTrue();

        // Bloquear escritura de bridge-profile.json con un directorio no vacío.
        Path profileFile = cfgDir.resolve(JudgeBridgeSecurity.BRIDGE_PROFILE_FILE_NAME);
        Files.createDirectories(profileFile.resolve("blocker"));
        try {
            var ch = sec.startPairing(gen, EXT_A);
            String pub = ProfileProofTestSupport.publicKeyOf(state.keys());
            String msg = String.join("\n", "algora-profile-v1", "enroll", EXT_A,
                    String.valueOf(PORT), state.profileId().toString(), ch.code(), pub);
            String sig = ProfileProofTestSupport.signMessage(state.keys(), msg);
            assertThatThrownBy(() -> sec.completePairing(
                    ch.code(), EXT_A, PORT, state.profileId().toString(), pub, sig))
                    .isInstanceOf(Api.class)
                    .hasFieldOrPropertyWithValue("status", 500)
                    .hasFieldOrPropertyWithValue("code", "persistencia_revocacion");

            // La revocación manual y la ausencia de sesión deben conservarse tras fallar la persistencia.
            assertThat(sec.status().paired()).isFalse();
            assertThat(sec.status().manuallyRevoked()).isTrue();
            assertThatThrownBy(() -> sec.issueProfileChallenge(state.profileId().toString(), EXT_A, PORT))
                    .isInstanceOf(Api.class)
                    .hasFieldOrPropertyWithValue("status", 403)
                    .hasFieldOrPropertyWithValue("code", "desvinculada_manualmente");
        } finally {
            Files.deleteIfExists(profileFile.resolve("blocker"));
            Files.deleteIfExists(profileFile);
        }
    }
}
