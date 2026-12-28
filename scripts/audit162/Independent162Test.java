package es.retolab;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpHeaders;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

/** Auditoría independiente #162: repite sondas #154 y añade escenarios adversariales sobre #156-#162. */
class Independent162Test {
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
        resetTables();
        server = new SimulatedJudgeServer();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
    }

    private void resetTables() {
        sql.update("DELETE FROM judge_submission_budget");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("DELETE FROM judge_intent_event");
        sql.update("DELETE FROM judge_intent");
        sql.update("DELETE FROM judge_profile");
        sql.update("UPDATE workspace SET generation = ?", gen);
    }

    // ---- Repetición de sondas #154 ----

    @Test
    void audit154_budgetAndBoundaryAndOrphan() throws Exception {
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
        assertNotNull(q.spend("457", now.plusMillis(299999), end));
        assertNull(q.spend("457", now.plusSeconds(300), end));

        UUID t = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> db.transaction(() -> {
            assertTrue(q.reserve(t, now, true));
            q.spend("58", now, now.plusSeconds(200).atOffset(ZoneOffset.UTC));
            throw new IllegalStateException("fault");
        }));
        assertEquals(2, sql.queryForObject("select count(*) from judge_submission_budget", Integer.class));
        assertTrue(q.reserve(t, now, true));
        assertFalse(new JudgeRequestQuota(db).reserve(UUID.randomUUID(), now.plusSeconds(86400), true));
        assertThrows(IllegalStateException.class, () -> q.finish(UUID.randomUUID(), now, gap, true));
        q.finish(t, now, gap, true);
        assertFalse(q.reserve(t, now.plusMillis(9999), true));
        assertTrue(q.reserve(t, now.plusSeconds(10), true));
    }

    @Test
    void audit154_scopeAndCatalogUnifiedAndNoProdOwnership() {
        var store = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var quota = new JudgeRequestQuota(db);
        store.recordScopeStop(429, now.plusSeconds(90), "a");
        store.recordScopeStop(429, now.plusSeconds(15), "b");
        assertTrue(store.scopeState(now.plusSeconds(89)).stopped());
        assertFalse(quota.reserve(UUID.randomUUID(), now.plusSeconds(89), true));
        assertFalse(store.scopeState(now.plusSeconds(90)).stopped());
        store.recordScopeStop(429, null, "c");
        store.recordScopeStop(403, null, "d");
        store.recordScopeStop(429, now.plusSeconds(30), "e");
        assertEquals(403, store.scopeState(now.plusSeconds(86400)).httpStatus());
        boolean admitted = quota.reserve(UUID.randomUUID(), now, true);
        System.out.println("AUDIT162 scope=403 catalogReservation=" + admitted);
        assertFalse(admitted, "Con 403 persistente el catálogo ahora debe quedar bloqueado");

        assertFalse(store.hasOwnershipSource());
        var noProvider = new JudgeSubmissions(db, practice, learning, List.of(), true);
        assertFalse(noProvider.hasOwnershipSource());
        assertEquals(403, assertThrows(Api.class, () -> noProvider.updateProfile(gen, "42", true)).status);
        assertEquals(403, assertThrows(Api.class, () -> store.updateProfile(gen, "42", true)).status);
    }

    @Test
    void audit154_oldPairReplacementExpiryAndRevocation() {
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
        c.advance(Duration.ofMillis(89999));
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
    void audit154_accountReplacementDuringProofRead() {
        var change = new AtomicBoolean();
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var disabled = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            var snapshot = proof.get();
            if (change.getAndSet(false)) disabled.updateProfile(gen, "43");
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
        assertTrue(store.authorizedLanguage(task).isEmpty());
        System.out.println("AUDIT162 staleAuthorization=" + result.isPresent());
        assertTrue(result.isEmpty());
    }

    // ---- Escenarios adversariales independientes nuevos ----

    @Test
    void adversarial_retryAfterRfc9110EdgeCases() throws Exception {
        var jul1 = Clock.fixed(Instant.parse("2030-07-01T12:00:00Z"), ZoneOffset.UTC);
        var leap2032 = Clock.fixed(Instant.parse("2032-02-29T12:00:00Z"), ZoneOffset.UTC);
        var feb2030 = Clock.fixed(Instant.parse("2030-02-28T12:00:00Z"), ZoneOffset.UTC);

        // Válidos estrictos
        assertEquals(Duration.ofSeconds(1), JudgeWsClient.parseRetryAfter(hdr("1"), jul1));
        assertEquals(Duration.ofSeconds(60), JudgeWsClient.parseRetryAfter(hdr("0060"), jul1));
        assertEquals(Duration.ofSeconds(86400), JudgeWsClient.parseRetryAfter(hdr("86400"), jul1));
        assertEquals(Duration.ofSeconds(60), JudgeWsClient.parseRetryAfter(hdr(" \t60\t "), jul1));
        assertEquals(Duration.ofMinutes(5),
                JudgeWsClient.parseRetryAfter(hdr("Mon, 01 Jul 2030 12:05:00 GMT"), jul1));
        assertEquals(Duration.ofMinutes(5),
                JudgeWsClient.parseRetryAfter(hdr("Sun, 29 Feb 2032 12:05:00 GMT"), leap2032));

        // Inválidos o ambiguos => null (parada indefinida conservadora)
        List<List<String>> reject = List.of(
                List.of(""),
                List.of("   "),
                List.of("0"),
                List.of("0000"),
                List.of("+60"),
                List.of("-1"),
                List.of("86401"),
                List.of("9223372036854775808"),
                List.of("60", "60"),
                List.of("60", "3600"),
                List.of("", "60"),
                List.of("60, 3600"),
                List.of("٦٠"),
                List.of("\u00A060"),
                List.of("60\u00A0"),
                List.of("\u200060"),
                List.of("6\t0"),
                List.of("Tue, 01 Jul 2030 12:05:00 GMT"), // día de semana incorrecto (1 Jul 2030 es lunes)
                List.of("Mon, 1 Jul 2030 12:05:00 GMT"),  // 1 dígito (no es IMF-fixdate 2DIGIT)
                List.of("Mon, 01 Jul 2030 12:05:00 gmt"), // minúscula
                List.of("Mon, 01 Jul 2030 24:00:00 GMT"), // hora imposible
                List.of("Monday, 01-Jul-30 12:05:00 GMT"), // obs-date RFC 850
                List.of("Mon Jul  1 12:05:00 2030"),       // asctime
                List.of("Mon, 01 Jul 2030 12:00:00 GMT"),  // instante actual (delta 0)
                List.of("Mon, 01 Jul 2030 11:59:59 GMT"),  // pasado
                List.of("Tue, 02 Jul 2030 12:00:01 GMT")   // > 24h
        );
        for (var vals : reject) {
            assertNull(JudgeWsClient.parseRetryAfter(HttpHeaders.of(Map.of("Retry-After", vals), (k, v) -> true), jul1),
                    "Debe rechazar Retry-After=" + vals);
        }
        // 29 Feb en año no bisiesto (2030)
        assertNull(JudgeWsClient.parseRetryAfter(hdr("Fri, 29 Feb 2030 12:05:00 GMT"), feb2030));

        // 403 y 401 con Retry-After: 60 NO deben adjuntar delay al HttpStop
        var client = new JudgeWsClient(server.baseUri(), json, true, jul1);
        for (int status : List.of(401, 403)) {
            server.onRequest(req -> SimulatedJudgeServer.MockResponse.status(status, Map.of("Retry-After", List.of("60"))));
            var res = client.fetch("12345");
            assertEquals(new JudgeWsClient.FetchResult.HttpStop(status, null), res);
        }
        System.out.println("AUDIT162 retryAfterAdversarial=PASS cases=" + (reject.size() + 9));
    }

    @Test
    void adversarial_externalProofRevokedBetweenFirstAndSecondFindWithoutDbChange() {
        var calls = new AtomicInteger();
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            int n = calls.incrementAndGet();
            // Fase 1 de verifyOwnershipLocked (o admitBeforeTransport) ve la prueba, Fase 2 la ve revocada
            // SIN modificar judge_profile, workspace, judge_poll_scope ni judge_intent en BD.
            return n % 2 == 1 ? proof.get() : null;
        });
        var p = store.updateProfile(gen, "42", true);
        var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "701", 116, Language.JAVA);
        proof.set(valid);
        // Preparar en POLLING con store estable primero
        var stableStore = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> valid);
        stableStore.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "701"));
        var task = stableStore.reserveDispatch("w-ext", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();

        calls.set(0);
        var admitted = store.admitBeforeTransport(task, Instant.now());
        assertEquals(2, calls.get(), "Debe invocar ownership.find exactamente 2 veces (fase 1 y fase 2)");
        assertTrue(admitted.isEmpty(), "La revocación externa entre fase 1 y fase 2 sin cambios en BD debe rechazar admisión");
        System.out.println("AUDIT162 externalRevocationBetweenFinds=BLOCKED calls=" + calls.get());
    }

    @Test
    void adversarial_staleHttp200DiscardedIfAccountChangesDuringInFlightGet() throws Exception {
        var inHttp = new CountDownLatch(1);
        var releaseHttp = new CountDownLatch(1);
        server.onRequest(req -> {
            inHttp.countDown();
            try {
                assertTrue(releaseHttp.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return SimulatedJudgeServer.MockResponse.json(200, """
                    {"num":702,"user":{"id":42},"problem":{"num":116},"language":"JAVA","result":"AC",
                     "executionTime":0.01,"memoryUsed":1024,"ranking":1,"submissionDate":1893456000000}
                    """);
        });
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        var p = store.updateProfile(gen, "42", true);
        var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "702", 116, Language.JAVA));
        store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "702"));

        var client = new JudgeWsClient(server.baseUri(), json, true);
        var poller = new JudgePoller(store, client, true, Clock.systemUTC(), Duration.ofSeconds(10), "in-flight-worker");

        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<Boolean> fut = pool.submit(poller::pollOnce);
            assertTrue(inHttp.await(10, TimeUnit.SECONDS), "HTTP GET debe haber comenzado");
            // Cuenta cambia durante la ventana residual entre commit de admitBeforeTransport y retorno de HTTP.
            admin.updateProfile(gen, "99");
            releaseHttp.countDown();
            assertTrue(fut.get(15, TimeUnit.SECONDS));
        }

        String state = sql.queryForObject("SELECT state FROM judge_intent WHERE id = ?", String.class, i.id());
        String verdict = sql.queryForObject("SELECT remote_verdict FROM judge_intent WHERE id = ?", String.class, i.id());
        Integer officials = sql.queryForObject("SELECT count(*) FROM official_result", Integer.class);
        Integer obs = sql.queryForObject("SELECT count(*) FROM learning_observation", Integer.class);
        assertEquals("CANCELED", state);
        assertNull(verdict, "El 200 AC en vuelo de una cuenta sustituida no debe escribirse");
        assertEquals(0, officials);
        assertEquals(0, obs);
        System.out.println("AUDIT162 staleHttp200DuringAccountChange=DISCARDED state=" + state + " verdict=" + verdict);
    }

    @Test
    void adversarial_fourThreadDeadlockStressEmptyAndExistingScope() throws Exception {
        var proofs = new java.util.concurrent.ConcurrentHashMap<UUID, JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, proofs::get);
        var admin = new JudgeSubmissions(db, practice, learning, List.of(), false);
        for (int iter = 0; iter < 16; iter++) {
            final int round = iter;
            resetTables();
            var p = store.updateProfile(gen, "42", true);
            if (round % 2 == 1) {
                // Alternar tabla judge_poll_scope vacía vs con fila previa abierta.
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
                    if (round % 4 == 0) {
                        return admin.updateProfile(gen, "43");
                    }
                    return admin.profile();
                });
                f1.get(15, TimeUnit.SECONDS);
                f2.get(15, TimeUnit.SECONDS);
                f3.get(15, TimeUnit.SECONDS);
                f4.get(15, TimeUnit.SECONDS);
            }
        }
        System.out.println("AUDIT162 fourThreadDeadlockStress=PASS iterations=16 deadlocks=0");
    }

    private static HttpHeaders hdr(String value) {
        return HttpHeaders.of(Map.of("Retry-After", List.of(value)), (k, v) -> true);
    }
}
