package es.retolab;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpHeaders;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Auditoría diferencial independiente #167 sobre 6f6f2e88ec79b252a737bbe34ee7ebb2b0e8c1d3:
 * - A2-01: Importer.fetch / addOptionalMetadata sobre transporte HTTP simulado (incl. TCP reset,
 *          parada concurrente entre intento 0 e intento 1, dominancia 403/429, producción sin loopback).
 * - A2-03: Auditoría independiente de la redundancia de M7f (filas legacy NULL, Backup/Restore,
 *          expiración temporal real entre fase 1 y fase 2 + cierre en JudgePoller.pollOnce).
 * - No-regresión: producción hasOwnershipSource()==false, RFC 9110, Backup v6 sin tablas operativas.
 */
@Testcontainers
class Independent167Test {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("audit167")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate sql;
    private static ObjectMapper json;
    private static Db db;
    private static Practice practice;
    private static Learning learning;
    private static Backup backup;
    private static RetolabApplication.Settings settings;

    private SimulatedJudgeServer server;
    private UUID gen;

    @BeforeAll
    static void init() {
        postgres.start();
        var ds = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        sql = new JdbcTemplate(ds);
        json = new ObjectMapper().findAndRegisterModules();
        db = new Db(sql, json, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        practice = new Practice(db);
        learning = new Learning(db, new Catalog(db, practice), practice);
        backup = new Backup(db, learning);
        settings = new RetolabApplication.Settings("", "", "", "", "", false);
        sql.update("INSERT INTO problem(id,title,starter,personal_only) VALUES (116,'Hola mundo',true,false) ON CONFLICT DO NOTHING");
    }

    @AfterAll
    static void stop() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void reset() throws Exception {
        sql.update("DELETE FROM source_cache");
        sql.update("DELETE FROM judge_submission_budget");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("DELETE FROM judge_intent_event");
        sql.update("DELETE FROM judge_intent");
        sql.update("DELETE FROM judge_link");
        sql.update("DELETE FROM judge_profile");
        sql.update("DELETE FROM learning_observation");
        sql.update("DELETE FROM official_result");
        sql.update("DELETE FROM practice_session");
        sql.update("DELETE FROM revision");
        gen = UUID.randomUUID();
        sql.update("UPDATE workspace SET generation = ?, settings = '{}'", gen);
        server = new SimulatedJudgeServer();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
    }

    // ---- A2-01: Transporte HTTP simulado adversarial ----

    @Test
    void a201_attempt1AfterTransportIOExceptionPropagatesSourceLimitAndNoExtraRetry() throws Exception {
        // Servidor TCP crudo: intento 0 cierra socket sin respuesta (IOException real); intento 1 responde HTTP 429 Retry-After: 1
        var hits = new AtomicInteger();
        try (var ss = new ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread acceptThread = new Thread(() -> {
                for (int i = 0; i < 3; i++) {
                    try (Socket s = ss.accept()) {
                        int n = hits.incrementAndGet();
                        byte[] buf = new byte[1024];
                        s.getInputStream().read(buf);
                        if (n == 1) {
                            // Cierre abrupto -> IOException en Http.send() en attempt 0
                            s.setSoLinger(true, 0);
                            continue;
                        }
                        String resp = "HTTP/1.1 429 Too Many Requests\r\nRetry-After: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                        s.getOutputStream().write(resp.getBytes(StandardCharsets.US_ASCII));
                        s.getOutputStream().flush();
                    } catch (IOException ignored) {
                        break;
                    }
                }
            });
            acceptThread.setDaemon(true);
            acceptThread.start();

            URI base = URI.create("http://127.0.0.1:" + port);
            var importer = new Importer(db, settings, true, base, true);
            var ex = assertThrows(Importer.SourceLimit.class,
                    () -> importer.fetch(base.resolve("/problem/statement.php?id=116"), false, true));
            assertTrue(ex.getMessage().contains("429"));
            assertEquals(2, hits.get(), "Debe emitir intento 0 (reset) + intento 1 (429) y parar sin reintentar");

            var scope = new JudgeRequestQuota(db).activeScopeStop(Instant.now());
            assertTrue(scope.stopped());
            assertEquals(429, scope.httpStatus());
            assertNotNull(scope.blockedUntil());
            // Verificar que judge_request_gate quedó liberado (ticket IS NULL) y con next_catalog_at espaciado (shareWsInterval=true)
            Boolean busy = sql.queryForObject("SELECT ticket IS NOT NULL FROM judge_request_gate WHERE judge='ACEPTA_EL_RETO'", Boolean.class);
            assertEquals(Boolean.FALSE, busy);
            System.out.println("AUDIT167_A201_IOEX_THEN_429 hits=" + hits.get() + " stopped=true http=429 gateFree=true PASS");
        }
    }

    @Test
    void a201_concurrentScopeStopDuringSleepBetweenAttempt0And1AbortsWithoutSecondHttp() throws Exception {
        var hits = new AtomicInteger();
        var afterFirst500 = new CountDownLatch(1);
        server.onRequest(req -> {
            int n = hits.incrementAndGet();
            afterFirst500.countDown();
            return SimulatedJudgeServer.MockResponse.status(n == 1 ? 500 : 200, Map.of());
        });

        var importer = new Importer(db, settings, false, server.baseUri(), true);
        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<Throwable> fut = pool.submit(() -> {
                try {
                    importer.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true);
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            assertTrue(afterFirst500.await(5, TimeUnit.SECONDS));
            // Durante el sleep de 900 ms entre intento 0 e intento 1, otro worker registra un 403
            new JudgeRequestQuota(db).recordScopeStop(403, null, "WS 403 mid-retry");
            Throwable thrown = fut.get(10, TimeUnit.SECONDS);
            assertInstanceOf(Importer.SourceLimit.class, thrown);
            assertTrue(thrown.getMessage().contains("403"));
            assertEquals(1, hits.get(), "Intento 1 no debe salir a HTTP si se registró parada durante el sleep");
            System.out.println("AUDIT167_A201_MID_SLEEP_STOP hits=" + hits.get() + " PASS");
        }
    }

    @Test
    void a201_addOptionalMetadataShortCircuitsOnCreditsSourceLimitAndIgnoresNonLimit404() throws Exception {
        var creditsHits = new AtomicInteger();
        var catHits = new AtomicInteger();
        server.onRequest(req -> {
            if (req.path().startsWith("/problem/credits.php")) {
                creditsHits.incrementAndGet();
                return SimulatedJudgeServer.MockResponse.status(403, Map.of());
            }
            catHits.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.json(200, "{\"category\":[]}");
        });
        var importer = new Importer(db, settings, false, server.baseUri(), true);
        assertThrows(Importer.SourceLimit.class,
                () -> importer.addOptionalMetadata(116, json.createObjectNode(), true));
        assertEquals(1, creditsHits.get());
        assertEquals(0, catHits.get(), "Si credits.php lanza SourceLimit, /ws/problem/{id}/cat no debe consultarse");

        // Ahora credits.php devuelve 404 (IOException normal -> se ignora) y /cat devuelve 429 con Retry-After inválido -> SourceLimit + parada indefinida
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        creditsHits.set(0);
        catHits.set(0);
        server.onRequest(req -> {
            if (req.path().startsWith("/problem/credits.php")) {
                creditsHits.incrementAndGet();
                return SimulatedJudgeServer.MockResponse.status(404, Map.of());
            }
            catHits.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.status(429, Map.of("Retry-After", List.of("60", "120")));
        });
        assertThrows(Importer.SourceLimit.class,
                () -> importer.addOptionalMetadata(116, json.createObjectNode(), true));
        assertEquals(1, creditsHits.get());
        assertEquals(1, catHits.get());
        var scope = new JudgeRequestQuota(db).activeScopeStop(Instant.now().plusSeconds(86400));
        assertTrue(scope.stopped());
        assertEquals(429, scope.httpStatus());
        assertNull(scope.blockedUntil(), "Retry-After múltiple debe producir parada indefinida");
        System.out.println("AUDIT167_A201_OPTIONAL_METADATA shortCircuit=true nonLimit404Ignored=true multipleRetryAfterIndefinite=true PASS");
    }

    @Test
    void a201_productionConstructorRejectsLoopbackAndExternalMisuse() {
        var prodImporter = new Importer(db, settings, false);
        assertThrows(IOException.class,
                () -> prodImporter.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true));
        assertThrows(IllegalArgumentException.class,
                () -> new Importer(db, settings, false, URI.create("https://aceptaelreto.com"), true));
        var testImporter = new Importer(db, settings, false, server.baseUri(), true);
        assertThrows(IOException.class,
                () -> testImporter.fetch(URI.create("http://127.0.0.1:1/problem/statement.php?id=116"), false, true));
        System.out.println("AUDIT167_A201_LOOPBACK_GUARD PASS");
    }

    // ---- A2-03: Auditoría independiente de la demostración de redundancia de M7f ----

    @Test
    void a203_m7f_legacyNullPollExpiresAt_noPublicApiMutatesWithoutVersionBump() {
        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var store = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = store.updateProfile(gen, "42", true);
        var i = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "BRIDGE")).intent();
        proof.set(new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "8801", 116, Language.JAVA));
        var claimed = store.claimOne(gen, p.epoch(), i.id(), i.version()).orElseThrow();
        var obs = store.recordObserved(gen, p.epoch(), i.id(), "ev-1", claimed.version(), "8801", "UNCHANGED", "SUBMISSION_PAGE");
        assertEquals("POLLING", obs.state());

        // Simular fila legacy hipotética en POLLING con poll_expires_at = NULL
        sql.update("UPDATE judge_intent SET poll_expires_at = NULL WHERE id = ?", i.id());
        var task = store.reserveDispatch("w-legacy", Duration.ofSeconds(60), UUID.randomUUID(), Instant.now()).orElseThrow();
        assertNull(sql.queryForObject("SELECT poll_expires_at FROM judge_intent WHERE id = ?", OffsetDateTime.class, i.id()));

        // Ninguna API pública puede escribir poll_expires_at sobre una fila en POLLING sin cambiar state/version:
        // 1. reconcile rechaza POLLING con 409
        Api recErr = assertThrows(Api.class,
                () -> store.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(task.version(), "8801")));
        assertEquals(409, recErr.status);
        // 2. recordObserved ignora POLLING (accepted=false, version sin cambio)
        var obs2 = store.recordObserved(gen, p.epoch(), i.id(), "ev-2", task.version(), "8801", "UNCHANGED", "SUBMISSION_PAGE");
        assertFalse(obs2.applied());
        assertEquals("POLLING", obs2.state());
        assertEquals(task.version(), obs2.version());
        // 3. poll_expires_at sigue NULL tras los intentos por API pública
        assertNull(sql.queryForObject("SELECT poll_expires_at FROM judge_intent WHERE id = ?", OffsetDateTime.class, i.id()));
        System.out.println("AUDIT167_M7F_LEGACY_NULL_API_IMMUTABLE reconcile409=true recordObservedRejected=true PASS");
    }

    @Test
    void a203_m7f_backupV6PrivacyAndRestoreDeletesJudgeIntent() throws Exception {
        var store = new JudgeSubmissions(db, practice, learning, List.of(), false);
        store.updateProfile(gen, "42", false);
        var prep = store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        store.confirm(prep.id(), gen, new JudgeSubmissions.ConfirmRequest(
                prep.version(), UUID.randomUUID(), true, "77701", Practice.Verdict.AC,
                java.time.LocalDate.now(), "Ref audit 167", null, true, "", true, false, null));
        // Crear además un segundo intent abierto y una parada 403 operativa
        store.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main2 {}", Language.JAVA, null, "D_PLUS"));
        store.recordScopeStop(403, null, "stop-privacy-check");

        JsonNode exported = backup.export();
        assertEquals(6, exported.path("version").asInt());
        JsonNode tables = exported.path("tables");
        assertTrue(tables.has("judge_link"));
        assertEquals(1, tables.path("judge_link").size());
        // Ninguna tabla operativa ni secretos en el Backup v6
        for (String forbidden : List.of("judge_profile", "judge_intent", "judge_intent_event",
                "judge_poll_scope", "judge_request_gate", "judge_submission_budget")) {
            assertFalse(tables.has(forbidden), "Backup v6 no debe exportar tabla operativa " + forbidden);
        }

        // Vaciar y restaurar: verificar que judge_intent queda en 0, judge_link con imported_history=true y parada 403 preservada tras BORRAR
        UUID currentGen = sql.queryForObject("SELECT generation FROM workspace", UUID.class);
        backup.delete(currentGen, "BORRAR");
        assertEquals(0, sql.queryForObject("SELECT count(*) FROM judge_intent", Integer.class));
        assertTrue(new JudgeRequestQuota(db).activeScopeStop(Instant.now()).stopped(),
                "BORRAR no debe borrar judge_poll_scope");
        UUID genAfterDelete = sql.queryForObject("SELECT generation FROM workspace", UUID.class);
        backup.restore(genAfterDelete, exported);
        assertEquals(0, sql.queryForObject("SELECT count(*) FROM judge_intent", Integer.class),
                "La restauración JSON nunca debe inyectar filas en judge_intent");
        assertEquals(1, sql.queryForObject("SELECT count(*) FROM judge_link WHERE imported_history = true", Integer.class));
        System.out.println("AUDIT167_BACKUP_V6_PRIVACY_AND_NO_INTENT_IMPORT PASS");
    }

    @Test
    void a203_m7f_temporalExpirationDuringOwnershipFind_verifyFrozenCheckExpiryAtAndPollerGuard() {
        var t0 = Instant.now();
        var mutableNow = new AtomicReference<>(t0);
        Clock mutableClock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return mutableNow.get(); }
        };

        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.json(200, """
                    {"num":8802,"user":{"id":42},"problem":{"num":116},"language":"JAVA","result":"AC",
                     "executionTime":0.01,"memoryUsed":1024,"ranking":1,"submissionDate":1893456000000}
                    """);
        });

        var proof = new AtomicReference<JudgeOwnership.Proof>();
        var stable = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> proof.get());
        var p = stable.updateProfile(gen, "42", true);
        var i = stable.prepare(116, gen, new JudgeSubmissions.PrepareRequest(
                UUID.randomUUID(), null, "class Main {}", Language.JAVA, null, "D_PLUS")).intent();
        var valid = new JudgeOwnership.Proof(i.id(), gen, i.judge(), p.epoch(), "42", "8802", 116, Language.JAVA);
        proof.set(valid);
        stable.reconcile(i.id(), gen, new JudgeSubmissions.ReconcileRequest(i.version(), "8802"));

        // Fijar poll_expires_at a t0 + 2s (vigente en t0, vencido si el reloj avanza a t0 + 5s)
        OffsetDateTime expAt = t0.plusSeconds(2).atOffset(ZoneOffset.UTC);
        sql.update("UPDATE judge_intent SET poll_expires_at = ? WHERE id = ?", expAt, i.id());

        // Parte A: comprobar directamente que verifyOwnershipLocked usa checkExpiryAt congelado (t0)
        // Aunque el reloj del mundo avance a t0+5s durante ownership.find(), M7f compara con checkExpiryAt=t0 -> pasa fase 2
        var task = stable.reserveDispatch("w-time-a", Duration.ofSeconds(60), UUID.randomUUID(), t0).orElseThrow();
        var callsA = new AtomicInteger();
        var advancingStoreA = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            if (callsA.incrementAndGet() == 1) {
                mutableNow.set(t0.plusSeconds(5));
            }
            return valid;
        });
        boolean admitPassedWithFrozenT0 = advancingStoreA.admitBeforeTransport(task, t0).isPresent();
        assertTrue(admitPassedWithFrozenT0,
                "verifyOwnershipLocked usa el Instant checkExpiryAt inmutable recibido, no clock.instant() fresco");

        // Parte B: comprobar que JudgePoller.pollOnce() SÍ cierra esa ventana temporal antes de client.fetch()
        sql.update("DELETE FROM judge_submission_budget");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        sql.update("UPDATE judge_intent SET state='POLLING', lease_owner=NULL, lease_until=NULL, poll_count=0, next_poll_at=statement_timestamp()-interval '1 second', poll_expires_at=? WHERE id=?", expAt, i.id());
        mutableNow.set(t0);

        var callsB = new AtomicInteger();
        var advancingStoreB = new JudgeSubmissions(db, practice, learning, List.of(), true, id -> {
            int n = callsB.incrementAndGet();
            // Llamadas 1-2: reserveDispatch; llamada 3: admitBeforeTransport fase 1 -> el reloj vence poll_expires_at durante ownership.find()
            if (n == 3) {
                mutableNow.set(t0.plusSeconds(5));
            }
            return valid;
        });
        var client = new JudgeWsClient(server.baseUri(), json, true, mutableClock);
        var poller = new JudgePoller(advancingStoreB, client, true, mutableClock, Duration.ofSeconds(10), "w-time-b");
        assertTrue(poller.pollOnce());
        assertEquals(0, requests.get(), "JudgePoller.pollOnce() línea 132 debe abortar HTTP si el reloj venció durante admitBeforeTransport");
        assertEquals("RECONCILE", sql.queryForObject("SELECT state FROM judge_intent WHERE id = ?", String.class, i.id()));
        assertEquals("quota_exhausted", sql.queryForObject("SELECT remote_error_code FROM judge_intent WHERE id = ?", String.class, i.id()));
        System.out.println("AUDIT167_M7F_TEMPORAL_EXPIRATION frozenParamPassedPhase2=" + admitPassedWithFrozenT0
                + " pollerBlockedHttp=true requests=" + requests.get() + " PASS");
    }

    @Test
    void nonRegression_productionHasOwnershipSourceFalseAndRejectsLookupEnable() {
        var prodStore = new JudgeSubmissions(db, practice, learning, List.of(), true, null);
        assertFalse(prodStore.hasOwnershipSource(), "Sin proveedor de producción JudgeOwnership, hasOwnershipSource() debe ser false");
        Api err = assertThrows(Api.class, () -> prodStore.updateProfile(gen, "42", true));
        assertEquals(403, err.status);
        assertEquals("consulta_desactivada", err.code);
        var poller = new JudgePoller(prodStore, new JudgeWsClient(json), true, Clock.systemUTC(), Duration.ofSeconds(10), "prod-check");
        assertFalse(poller.contribute().lookup(), "GET /services debe reportar lookup=false sin proveedor JudgeOwnership");
        System.out.println("AUDIT167_NONREG_NO_OWNERSHIP_PROVIDER_FAIL_CLOSED PASS");
    }
}
