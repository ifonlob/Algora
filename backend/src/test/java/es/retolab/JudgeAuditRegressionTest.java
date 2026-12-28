package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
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
    void oldPairReplacementExpiryAndRevocation() {
        var c = new JudgeBridgeSecurityTest.MutableClock(now, ZoneOffset.UTC);
        var bridge = new JudgeBridgeSecurity(db, true, Set.of(EXT), c, 8741);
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
