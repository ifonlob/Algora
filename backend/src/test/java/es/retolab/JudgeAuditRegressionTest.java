package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Regresiones permanentes derivadas de la auditoría independiente #154:
 * cuotas/límites, emparejamiento, y carreras de titularidad/revocación hasta el transporte.
 */
class JudgeAuditRegressionTest {
    static final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17");
    static Db db;
    static JdbcTemplate sql;
    static UUID gen;
    static Practice practice;
    static Learning learning;
    static ObjectMapper json;
    final Instant now = Instant.parse("2030-01-01T00:00:00Z");
    final Duration gap = Duration.ofSeconds(10);
    static final String EXT = "a".repeat(32);

    private SimulatedJudgeServer server;

    @BeforeAll
    static void start() {
        pg.start();
        var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        org.flywaydb.core.Flyway.configure().dataSource(ds).load().migrate();
        sql = new JdbcTemplate(ds);
        json = new ObjectMapper().findAndRegisterModules();
        db = new Db(sql, json, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        practice = new Practice(db);
        learning = new Learning(db, new Catalog(db, practice), practice);
        gen = sql.queryForObject("SELECT generation FROM workspace", UUID.class);
        sql.update(
                "INSERT INTO problem(id,title,personal_only,reviewed_source,pedagogy) VALUES (116,'A',false,?,'{}') "
                        + "ON CONFLICT (id) DO NOTHING",
                "a".repeat(64));
    }

    @AfterAll
    static void stop() {
        pg.stop();
    }

    @BeforeEach
    void reset() throws Exception {
        sql.update("DELETE FROM judge_submission_budget");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("DELETE FROM judge_intent_event");
        sql.update("DELETE FROM judge_intent");
        sql.update("DELETE FROM judge_profile");
        sql.update("UPDATE workspace SET generation = ?", gen);
        server = new SimulatedJudgeServer();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void simultaneousBudgetAndBoundary() throws Exception {
        var barrier = new CyclicBarrier(16);
        var end = now.plusSeconds(600).atOffset(ZoneOffset.UTC);
        try (var pool = Executors.newFixedThreadPool(16)) {
            var results = new ArrayList<Future<JudgeRequestQuota.Budget>>();
            for (int i = 0; i < 16; i++) {
                results.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return new JudgeRequestQuota(db).spend("456", now, end);
                }));
            }
            Set<Integer> numbers = new TreeSet<>();
            int wins = 0;
            for (var f : results) {
                var b = f.get(10, TimeUnit.SECONDS);
                if (b != null) {
                    wins++;
                    assertEquals(now.plusSeconds(300), b.expiresAt().toInstant());
                    numbers.add(b.used());
                }
            }
            assertEquals(8, wins);
            assertEquals(Set.of(1, 2, 3, 4, 5, 6, 7, 8), numbers);
        }
        var q = new JudgeRequestQuota(db);
        assertNotNull(q.spend("457", now, end));
        assertNotNull(q.spend("457", now.plusMillis(299_999), end));
        assertNull(q.spend("457", now.plusSeconds(300), end));
    }

    @Test
    void abortCommitAndOrphan() {
        var q = new JudgeRequestQuota(db);
        UUID t = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> db.transaction(() -> {
            assertTrue(q.reserve(t, now, true));
            q.spend("58", now, now.plusSeconds(200).atOffset(ZoneOffset.UTC));
            throw new IllegalStateException("fault");
        }));
        assertEquals(0, sql.queryForObject("SELECT count(*) FROM judge_submission_budget", Integer.class));
        assertTrue(q.reserve(t, now, true));
        assertFalse(new JudgeRequestQuota(db).reserve(UUID.randomUUID(), now.plusSeconds(86400), true));
        assertThrows(IllegalStateException.class, () -> q.finish(UUID.randomUUID(), now, gap, true));
        q.finish(t, now, gap, true);
        assertFalse(q.reserve(t, now.plusMillis(9999), true));
        assertTrue(q.reserve(t, now.plusSeconds(10), true));
    }

    @Test
    void oldPairReplacementExpiryAndRevocation() throws Exception {
        var c = new JudgeBridgeSecurityTest.MutableClock(now, ZoneOffset.UTC);
        Path dir = Files.createTempDirectory("algora-audit-g1-");
        Path g1Fixture = JudgeBridgeSecurityTest.writeSyntheticG1Fixture(dir, c, Set.of(EXT));
        try {
            var bridge = new JudgeBridgeSecurity(db, true, Set.of(EXT), c, 8741, g1Fixture);
            var first = bridge.startPairing(gen, EXT);
            bridge.completePairing(first.code(), EXT, 8741);
            var stale = bridge.startPairing(gen, EXT);
            var current = bridge.startPairing(gen, EXT);
            assertTrue(bridge.status().paired());
            assertEquals(current.challengeId(), bridge.status().pendingChallengeId());
            var err = assertThrows(Api.class, () -> bridge.completePairing(stale.code(), EXT, 8741));
            assertEquals(401, err.status);
            assertEquals("no_autorizado", err.code);
            c.advance(Duration.ofMillis(89_999));
            assertEquals(current.challengeId(), bridge.status().pendingChallengeId());
            c.advance(Duration.ofMillis(1));
            assertNull(bridge.status().pendingChallengeId());
            assertTrue(bridge.status().paired());
            assertEquals(401, assertThrows(Api.class, () -> bridge.completePairing(current.code(), EXT, 8741)).status);
            var last = bridge.startPairing(gen, EXT);
            bridge.revoke(gen);
            assertFalse(bridge.status().paired());
            assertNull(bridge.status().pendingChallengeId());
            assertEquals(401, assertThrows(Api.class, () -> bridge.completePairing(last.code(), EXT, 8741)).status);
        } finally {
            Files.deleteIfExists(g1Fixture);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    void accountReplacementDuringProofReadNeverAuthorizes() {
        var change = new AtomicBoolean();
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var disabled = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            var snapshot = proof.get();
            if (change.getAndSet(false)) {
                disabled.updateProfile(gen, "43");
            }
            return snapshot;
        });
        var p = store.updateProfile(gen, "42", true);
        var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "512", 116, Language.JAVA));
        store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "512"));
        var task = store.reserveDispatch("unit", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();

        change.set(true);
        var result = store.authorizedLanguage(task);
        assertEquals("43", store.profile().accountId());
        assertTrue(result.isEmpty(), "No debe aceptarse una prueba si el perfil cambió durante ownership.find");
        assertTrue(store.authorizedLanguage(task).isEmpty());
    }

    @Test
    void scopeStopOrRevocationDuringProofReadBlocksTransportAndClosesCleanly() {
        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.status(503, java.util.Map.of());
        });

        var triggerMode = new AtomicReference<String>("");
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            var snapshot = proof.get();
            String mode = triggerMode.getAndSet("");
            if ("scope403".equals(mode)) {
                admin.recordScopeStop(403, null, "Stop durante lectura");
            } else if ("deleteProfile".equals(mode)) {
                admin.deleteProfile(gen);
            } else if ("revokeProof".equals(mode)) {
                proof.set(null);
                return snapshot;
            }
            return snapshot;
        });

        for (String mode : List.of("scope403", "deleteProfile", "revokeProof")) {
            resetDbState();
            var p = store.updateProfile(gen, "42", true);
            var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
            proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "612", 116, Language.JAVA));
            store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "612"));

            var client = new JudgeWsClient(server.baseUri(), json, true);
            var poller = new JudgePoller(store, client, true, Clock.systemUTC(), Duration.ofSeconds(10), "race-" + mode);
            triggerMode.set(mode);
            poller.pollOnce();
            assertEquals(0, requests.get(), "Cero peticiones HTTP ante " + mode + " durante la lectura de prueba");
        }
    }

    @Test
    void validOwnershipProofDispatchesSingleGetOutsideSqlTransaction() {
        var requests = new AtomicInteger();
        var txActiveDuringHttp = new AtomicBoolean(false);
        server.onRequest(req -> {
            requests.incrementAndGet();
            txActiveDuringHttp.set(TransactionSynchronizationManager.isActualTransactionActive());
            return SimulatedJudgeServer.MockResponse.status(503, java.util.Map.of());
        });

        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = store.updateProfile(gen, "42", true);
        var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "712", 116, Language.JAVA));
        store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "712"));

        var client = new JudgeWsClient(server.baseUri(), json, true);
        var poller = new JudgePoller(store, client, true, Clock.systemUTC(), Duration.ofSeconds(10), "ok-worker");
        assertTrue(poller.pollOnce());
        assertEquals(1, requests.get(), "Prueba vigente exacta debe permitir exactamente 1 GET");
        assertFalse(txActiveDuringHttp.get(), "No debe haber ninguna transacción SQL abierta durante HTTP");
    }

    @Test
    void concurrentAccountChangeVsPollDispatchNeverDeadlocksOrSendsStale() throws Exception {
        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.status(503, java.util.Map.of());
        });
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = store.updateProfile(gen, "42", true);
        var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "812", 116, Language.JAVA));
        store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "812"));

        var client = new JudgeWsClient(server.baseUri(), json, true);
        var poller = new JudgePoller(store, client, true, Clock.systemUTC(), Duration.ofSeconds(10), "conc-worker");
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> pollFuture = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return poller.pollOnce();
            });
            Future<Void> changeFuture = pool.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                admin.updateProfile(gen, "99");
                return null;
            });
            pollFuture.get(15, TimeUnit.SECONDS);
            changeFuture.get(15, TimeUnit.SECONDS);
        }
        assertThat(requests.get()).isLessThanOrEqualTo(1);
        assertEquals("99", store.profile().accountId());
    }

    @Test
    void retryAfterRequiresUnambiguousDeltaSeconds() throws Exception {
        var parser = JudgeWsClient.class.getDeclaredMethod("parseRetryAfter", java.net.http.HttpHeaders.class);
        parser.setAccessible(true);
        var mismatches = new ArrayList<String>();
        for (var values : List.of(
                List.of("60"),
                List.of("86401"),
                List.of("+60"),
                List.of("60", "3600"))) {
            var headers = java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", values), (k, v) -> true);
            var parsed = (Duration) parser.invoke(null, headers);
            var expected = values.equals(List.of("60")) ? Duration.ofMinutes(1) : null;
            if (!java.util.Objects.equals(expected, parsed)) {
                mismatches.add(values + " => " + parsed);
            }
        }
        assertTrue(mismatches.isEmpty(), "Espera inválida o ambigua debe detener hasta revisión: " + mismatches);
    }

    @Test
    void scopeStopBlocksCatalogAndPrecedenceIsShared() {
        var store = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var quota = new JudgeRequestQuota(db);

        // Parada 429 acotada: bloquea catálogo hasta blockedUntil y abre exactamente en el borde.
        store.recordScopeStop(429, now.plusSeconds(90), "a");
        store.recordScopeStop(429, now.plusSeconds(15), "b");
        assertTrue(store.scopeState(now.plusSeconds(89)).stopped());
        assertTrue(quota.activeScopeStop(now.plusSeconds(89)).stopped());
        assertFalse(quota.activeScopeStop(now.plusSeconds(90)).stopped());
        assertFalse(quota.reserve(UUID.randomUUID(), now.plusSeconds(89), true),
                "El catálogo debe respetar parada 429 vigente");
        UUID okTicket = UUID.randomUUID();
        assertTrue(quota.reserve(okTicket, now.plusSeconds(90), true),
                "Al vencer 429 acotado debe reabrirse el turno del catálogo");
        quota.cancelBeforeSend(okTicket);

        // Parada 403 (indefinida): prevalece sobre 429 acotado y bloquea catálogo incluso +24h.
        store.recordScopeStop(403, null, "d");
        store.recordScopeStop(429, now.plusSeconds(30), "e");
        assertEquals(403, store.scopeState(now.plusSeconds(86400)).httpStatus());
        assertFalse(quota.reserve(UUID.randomUUID(), now.plusSeconds(86400), true),
                "El catálogo debe detenerse ante 403 persistente");

        // Propagación inversa: parada registrada vía cuota (catálogo) detiene también al WS.
        sql.update("DELETE FROM judge_poll_scope");
        var ambiguous = java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", List.of("+60")), (k, v) -> true);
        assertNull(JudgeWsClient.parseRetryAfter(ambiguous));
        quota.recordScopeStop(429, null, "El catálogo recibió HTTP 429 del origen oficial.");
        var wsScope = store.scopeState(now.plusSeconds(86400));
        assertTrue(wsScope.stopped());
        assertEquals(429, wsScope.httpStatus());
        assertNull(wsScope.blockedUntil());

        // Precedencia creciente: 15s -> 90s (GREATEST) -> NULL (indefinida domina sobre acotada).
        sql.update("DELETE FROM judge_poll_scope");
        quota.recordScopeStop(429, now.plusSeconds(15), "corta");
        quota.recordScopeStop(429, now.plusSeconds(90), "larga");
        assertEquals(now.plusSeconds(90), store.scopeState(now).blockedUntil());
        quota.recordScopeStop(429, null, "ambigua");
        assertNull(store.scopeState(now.plusSeconds(86400)).blockedUntil());
    }

    @Test
    void concurrentReserveDispatchVsRecordScopeStopNeverDeadlocks() throws Exception {
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        for (int iter = 0; iter < 10; iter++) {
            resetDbState();
            var p = store.updateProfile(gen, "42", true);
            var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
            String remoteId = String.valueOf(900 + iter);
            proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", remoteId, 116, Language.JAVA));
            store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), remoteId));

            var barrier = new CyclicBarrier(2);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var dispatch = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return store.reserveDispatch("w-" + UUID.randomUUID().toString().substring(0, 8),
                            Duration.ofSeconds(30), UUID.randomUUID(), Instant.now());
                });
                var stop = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return admin.recordScopeStop(403, null, "stop-test");
                });
                dispatch.get(15, TimeUnit.SECONDS);
                var scope = stop.get(15, TimeUnit.SECONDS);
                assertTrue(scope.stopped());
                assertEquals(403, scope.httpStatus());
            }
        }
    }

    @Test
    void concurrentReconcileNeverUpgradeDeadlocksOnScope() throws Exception {
        var proofs = new java.util.concurrent.ConcurrentHashMap<UUID, JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, proofs::get);
        for (int iter = 0; iter < 10; iter++) {
            resetDbState();
            var p = store.updateProfile(gen, "42", true);
            store.recordScopeStop(429, now.minusSeconds(1), "expired");
            var i1 = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
            var i2 = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class Main { int x; }", Language.JAVA, null, "D_PLUS")).intent();
            proofs.put(i1.id(), new JudgeOwnership.Proof(i1.id(), gen, i1.judge(), p.epoch(), "42", "910", 116, Language.JAVA));
            proofs.put(i2.id(), new JudgeOwnership.Proof(i2.id(), gen, i2.judge(), p.epoch(), "42", "911", 116, Language.JAVA));

            var barrier = new CyclicBarrier(2);
            try (var pool = Executors.newFixedThreadPool(2)) {
                var f1 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return store.reconcile(i1.id(), gen, new JudgeSubmissions.ReconcileRequest(i1.version(), "910"));
                });
                var f2 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return store.reconcile(i2.id(), gen, new JudgeSubmissions.ReconcileRequest(i2.version(), "911"));
                });
                assertNotNull(f1.get(15, TimeUnit.SECONDS));
                assertNotNull(f2.get(15, TimeUnit.SECONDS));
            }
        }
    }

    // ---- A2-03 (#163): aislamiento individual de defensas M7a, M7b, M7c, M7d, M7e y M7g ----
    // Nota formal sobre M7f (pollExpiresAt en fase 2): checkExpiryAt es inmutable y poll_expires_at es
    // write-once (COALESCE en reconcile/recordObserved) al entrar en POLLING; la comprobación de fase 1
    // ya garantiza el mismo predicado, por lo que M7f es formalmente redundante bajo transiciones normales.

    @Test
    void phase2IsolatesExternalProofRevocationWithoutDbChange() {
        var calls = new AtomicInteger();
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var stable = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = stable.updateProfile(gen, "42", true);
        var i = stable.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "701", 116, Language.JAVA);
        proof.set(valid);
        stable.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "701"));
        var task = stable.reserveDispatch("w-m7a", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();

        var revoking = new JudgeSubmissions(db, practice, learning, List.of(), true,
                id -> calls.incrementAndGet() == 1 ? valid : null);
        assertTrue(revoking.admitBeforeTransport(task, Instant.now()).isEmpty());
        assertEquals(2, calls.get(), "Debe invocar ownership.find dos veces (fase 1 y fase 2)");
    }

    @Test
    void phase2IsolatesWorkspaceGenerationFlipDuringProofRead() {
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var stable = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = stable.updateProfile(gen, "42", true);
        var i = stable.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "702", 116, Language.JAVA);
        proof.set(valid);
        stable.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "702"));
        var task = stable.reserveDispatch("w-m7b", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();

        var flipped = new AtomicBoolean();
        var flippingStore = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            if (flipped.compareAndSet(false, true)) {
                // Solo cambia workspace.generation entre fase 1 y fase 2 (perfil, ámbito, intento y second intactos).
                sql.update("UPDATE workspace SET generation = ?", UUID.randomUUID());
            }
            return valid;
        });
        assertTrue(flippingStore.admitBeforeTransport(task, Instant.now()).isEmpty(),
                "lockedGen en fase 2 debe rechazar un cambio de workspace.generation");
    }

    @Test
    void phase2IsolatesProfileLookupDisableDuringProofRead() {
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var stable = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = stable.updateProfile(gen, "42", true);
        var i = stable.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "703", 116, Language.JAVA);
        proof.set(valid);
        stable.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "703"));
        var task = stable.reserveDispatch("w-m7c", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();

        var mutated = new AtomicBoolean();
        var profileStore = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            if (mutated.compareAndSet(false, true)) {
                // Solo cambia judge_profile.lookup_enabled entre fase 1 y fase 2 (intento, generación, ámbito y second intactos).
                sql.update("UPDATE judge_profile SET lookup_enabled = false WHERE id = 1");
            }
            return valid;
        });
        assertTrue(profileStore.admitBeforeTransport(task, Instant.now()).isEmpty(),
                "lockedProfile en fase 2 debe rechazar lookup_enabled=false");
    }

    @Test
    void phase2IsolatesScopeStopWithoutIntentMutationDuringProofRead() {
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var stable = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = stable.updateProfile(gen, "42", true);
        var i = stable.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "704", 116, Language.JAVA);
        proof.set(valid);
        stable.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "704"));
        var task = stable.reserveDispatch("w-m7d", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();

        var stopped = new AtomicBoolean();
        var scopeStore = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            if (stopped.compareAndSet(false, true)) {
                // Solo inserta parada en judge_poll_scope entre fase 1 y fase 2 (intento, perfil, generación y second intactos).
                sql.update("""
                        INSERT INTO judge_poll_scope(judge, stopped, http_status, blocked_until, reason, updated_at)
                        VALUES ('ACEPTA_EL_RETO', true, 403, NULL, 'isolated-m7d', statement_timestamp())
                        ON CONFLICT (judge) DO UPDATE SET stopped = true, http_status = 403, blocked_until = NULL
                        """);
            }
            return valid;
        });
        assertTrue(scopeStore.admitBeforeTransport(task, Instant.now()).isEmpty(),
                "lockedScope en fase 2 debe rechazar una parada de ámbito activa");
    }

    @Test
    void phase2IsolatesIntentCancellationViaPublicApiDuringProofRead() {
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var stable = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var p = stable.updateProfile(gen, "42", true);
        var i = stable.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "705", 116, Language.JAVA);
        proof.set(valid);
        stable.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "705"));
        var task = stable.reserveDispatch("w-m7e", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();

        var canceled = new AtomicBoolean();
        var intentStore = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            if (canceled.compareAndSet(false, true)) {
                // API pública cancel(): solo muta judge_intent (perfil, generación, ámbito y second intactos).
                admin.cancel(i.id(), gen);
            }
            return valid;
        });
        assertTrue(intentStore.admitBeforeTransport(task, Instant.now()).isEmpty(),
                "lockedIntent en fase 2 debe rechazar un intento cancelado");
    }

    @Test
    void pollerAdmitBeforeTransportBlocksHttpWhenProofRevokedAfterReservation() {
        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.status(503, java.util.Map.of());
        });
        var calls = new AtomicInteger();
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var stable = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = stable.updateProfile(gen, "42", true);
        var i = stable.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "706", 116, Language.JAVA);
        proof.set(valid);
        stable.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "706"));

        // Las 2 primeras llamadas son fase 1 + fase 2 dentro de reserveDispatch (pasan);
        // a partir de la 3.ª (admitBeforeTransport en JudgePoller.pollOnce antes de HTTP) la prueba ya fue revocada.
        var pollerStore = new JudgeSubmissions(db, practice, learning, List.of(), true,
                id -> calls.incrementAndGet() <= 2 ? valid : null);
        var client = new JudgeWsClient(server.baseUri(), json, true);
        var poller = new JudgePoller(pollerStore, client, true, Clock.systemUTC(), Duration.ofSeconds(10), "m7g-worker");

        assertTrue(poller.pollOnce());
        assertEquals(0, requests.get(), "Revocar la prueba tras reserveDispatch debe impedir el GET");
        assertEquals("RECONCILE",
                sql.queryForObject("SELECT state FROM judge_intent WHERE id = ?", String.class, i.id()));
    }

    // ---- Regresiones permanentes de auditoría independiente #163 ----

    @Test
    void retryAfterAdversarialRfc9110EdgeCases() throws Exception {
        var jul1 = Clock.fixed(Instant.parse("2030-07-01T12:00:00Z"), ZoneOffset.UTC);
        var leap2032 = Clock.fixed(Instant.parse("2032-02-29T12:00:00Z"), ZoneOffset.UTC);
        var feb2030 = Clock.fixed(Instant.parse("2030-02-28T12:00:00Z"), ZoneOffset.UTC);

        assertEquals(Duration.ofSeconds(1),
                JudgeWsClient.parseRetryAfter(java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", List.of("1")), (k, v) -> true), jul1));
        assertEquals(Duration.ofSeconds(60),
                JudgeWsClient.parseRetryAfter(java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", List.of("0060")), (k, v) -> true), jul1));
        assertEquals(Duration.ofMinutes(5),
                JudgeWsClient.parseRetryAfter(java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", List.of("Mon, 01 Jul 2030 12:05:00 GMT")), (k, v) -> true), jul1));
        assertEquals(Duration.ofMinutes(5),
                JudgeWsClient.parseRetryAfter(java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", List.of("Sun, 29 Feb 2032 12:05:00 GMT")), (k, v) -> true), leap2032));

        for (var vals : List.of(
                List.of("0000"),
                List.of("9223372036854775808"),
                List.of("\u00A060"),
                List.of("60\u00A0"),
                List.of("\u200060"),
                List.of("6\t0"),
                List.of("Tue, 01 Jul 2030 12:05:00 GMT"),
                List.of("Mon, 1 Jul 2030 12:05:00 GMT"),
                List.of("Mon, 01 Jul 2030 12:05:00 gmt"),
                List.of("Mon, 01 Jul 2030 24:00:00 GMT"),
                List.of("Monday, 01-Jul-30 12:05:00 GMT"),
                List.of("Mon Jul  1 12:05:00 2030"))) {
            assertNull(JudgeWsClient.parseRetryAfter(
                    java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", vals), (k, v) -> true), jul1),
                    "Debe rechazar Retry-After=" + vals);
        }
        assertNull(JudgeWsClient.parseRetryAfter(
                java.net.http.HttpHeaders.of(java.util.Map.of("Retry-After", List.of("Fri, 29 Feb 2030 12:05:00 GMT")), (k, v) -> true), feb2030));

        var client = new JudgeWsClient(server.baseUri(), json, true, jul1);
        for (int status : List.of(401, 403)) {
            server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(status, java.util.Map.of("Retry-After", List.of("60"))));
            assertEquals(new JudgeWsClient.FetchResult.HttpStop(status, null), client.fetch("12345"));
        }
    }

    @Test
    void staleHttp200DiscardedIfAccountChangesDuringInFlightGet() throws Exception {
        var inHttp = new java.util.concurrent.CountDownLatch(1);
        var releaseHttp = new java.util.concurrent.CountDownLatch(1);
        server.onRequest(req -> {
            inHttp.countDown();
            try {
                assertTrue(releaseHttp.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return SimulatedJudgeServer.MockResponse.json(200, """
                    {"num":709,"user":{"id":42},"problem":{"num":116},"language":"JAVA","result":"AC",
                     "executionTime":0.01,"memoryUsed":1024,"ranking":1,"submissionDate":1893456000000}
                    """);
        });
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var p = store.updateProfile(gen, "42", true);
        var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "709", 116, Language.JAVA));
        store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "709"));

        var client = new JudgeWsClient(server.baseUri(), json, true);
        var poller = new JudgePoller(store, client, true, Clock.systemUTC(), Duration.ofSeconds(10), "in-flight-worker");

        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<Boolean> fut = pool.submit(poller::pollOnce);
            assertTrue(inHttp.await(10, TimeUnit.SECONDS));
            admin.updateProfile(gen, "99");
            releaseHttp.countDown();
            assertTrue(fut.get(15, TimeUnit.SECONDS));
        }

        assertEquals("CANCELED", sql.queryForObject("SELECT state FROM judge_intent WHERE id = ?", String.class, i.id()));
        assertNull(sql.queryForObject("SELECT remote_verdict FROM judge_intent WHERE id = ?", String.class, i.id()));
        assertEquals(0, sql.queryForObject("SELECT count(*) FROM official_result", Integer.class));
        assertEquals(0, sql.queryForObject("SELECT count(*) FROM learning_observation", Integer.class));
    }

    @Test
    void fourThreadDeadlockStressEmptyAndExistingScope() throws Exception {
        var proofs = new java.util.concurrent.ConcurrentHashMap<UUID, JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, proofs::get);
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        for (int iter = 0; iter < 16; iter++) {
            final int round = iter;
            resetDbState();
            var p = store.updateProfile(gen, "42", true);
            if (round % 2 == 1) {
                store.recordScopeStop(429, now.minusSeconds(1), "expired");
                store.scopeState(Instant.now());
            }
            var i1 = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class A {}", Language.JAVA, null, "D_PLUS")).intent();
            var i2 = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                    UUID.randomUUID(), null, "class B {}", Language.JAVA, null, "D_PLUS")).intent();
            String r1 = String.valueOf(1000 + round * 2);
            String r2 = String.valueOf(1001 + round * 2);
            proofs.put(i1.id(), new JudgeOwnership.Proof(i1.id(), gen, i1.judge(), p.epoch(), "42", r1, 116, Language.JAVA));
            proofs.put(i2.id(), new JudgeOwnership.Proof(i2.id(), gen, i2.judge(), p.epoch(), "42", r2, 116, Language.JAVA));
            store.reconcile(i1.id(), gen, new JudgeSubmissions.ReconcileRequest(i1.version(), r1));

            var barrier = new CyclicBarrier(4);
            try (var pool = Executors.newFixedThreadPool(4)) {
                var f1 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return store.reserveDispatch("w-" + UUID.randomUUID().toString().substring(0, 8),
                            Duration.ofSeconds(30), UUID.randomUUID(), Instant.now());
                });
                var f2 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return admin.recordScopeStop(round % 3 == 0 ? 403 : 429,
                            round % 3 == 0 ? null : Instant.now().plusSeconds(60), "stress");
                });
                var f3 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    try {
                        return store.reconcile(i2.id(), gen, new JudgeSubmissions.ReconcileRequest(i2.version(), r2));
                    } catch (Api conflict) {
                        assertEquals(409, conflict.status);
                        return null;
                    }
                });
                var f4 = pool.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return round % 4 == 0 ? admin.updateProfile(gen, "43") : admin.profile();
                });
                f1.get(15, TimeUnit.SECONDS);
                f2.get(15, TimeUnit.SECONDS);
                f3.get(15, TimeUnit.SECONDS);
                f4.get(15, TimeUnit.SECONDS);
            }
        }
    }

    private void resetDbState() {
        sql.update("DELETE FROM judge_submission_budget");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("DELETE FROM judge_intent_event");
        sql.update("DELETE FROM judge_intent");
        sql.update("DELETE FROM judge_profile");
        sql.update("UPDATE workspace SET generation = ?", gen);
    }
}
