package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
 * Regresión permanente A2-01 (#163): verifica sobre transporte HTTP simulado real en loopback
 * que Importer.fetch y addOptionalMetadata propagan SourceLimit en 403/429 en ambos intentos,
 * no emiten reintentos indebidos y persisten la parada antes de liberar judge_request_gate.
 */
@Testcontainers
class ImporterSourceLimitTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("testdb")
            .withUsername("test")
            .withPassword("test");

    private static JdbcTemplate sql;
    private static ObjectMapper json;
    private static Db db;
    private static RetolabApplication.Settings settings;

    private SimulatedJudgeServer server;
    private Importer importer;

    @BeforeAll
    static void startDb() {
        postgres.start();
        var ds = new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        sql = new JdbcTemplate(ds);
        json = new ObjectMapper().findAndRegisterModules();
        db = new Db(sql, json, new TransactionTemplate(new DataSourceTransactionManager(ds)));
        settings = new RetolabApplication.Settings("", "", "", "", "", false);
    }

    @AfterAll
    static void stopDb() {
        if (postgres != null) postgres.stop();
    }

    @BeforeEach
    void setUp() throws Exception {
        sql.update("DELETE FROM source_cache");
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        server = new SimulatedJudgeServer();
        importer = new Importer(db, settings, false, server.baseUri(), true);
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.close();
    }

    @Test
    void attempt0Http403PropagatesSourceLimitWithoutRetryAndPersistsIndefiniteStop() {
        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.status(403, Map.of("Retry-After", List.of("60")));
        });

        long started = System.nanoTime();
        assertThatThrownBy(() -> importer.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true))
                .isInstanceOf(Importer.SourceLimit.class)
                .hasMessageContaining("403");
        long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

        assertThat(requests.get()).isEqualTo(1);
        // Sin captura indebida en attempt 0, nunca se duerme los 900 ms del segundo intento.
        assertThat(elapsedMs).isLessThan(900);
        var scope = new JudgeRequestQuota(db).activeScopeStop(Instant.now());
        assertThat(scope.stopped()).isTrue();
        assertThat(scope.httpStatus()).isEqualTo(403);
        assertThat(scope.blockedUntil()).isNull();
    }

    @Test
    void attempt0Http429RetryAfterOneSecondDoesNotRetryAfterSleep() {
        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.status(429, Map.of("Retry-After", List.of("1")));
        });

        long started = System.nanoTime();
        assertThatThrownBy(() -> importer.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true))
                .isInstanceOf(Importer.SourceLimit.class)
                .hasMessageContaining("429");
        long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

        assertThat(requests.get()).as("429 con Retry-After: 1 no debe emitir un segundo GET").isEqualTo(1);
        assertThat(elapsedMs).isLessThan(900);
        var scope = new JudgeRequestQuota(db).activeScopeStop(Instant.now());
        assertThat(scope.stopped()).isTrue();
        assertThat(scope.httpStatus()).isEqualTo(429);
        assertThat(scope.blockedUntil()).isNotNull();
    }

    @Test
    void attempt0Http429WithInvalidRetryAfterPersistsIndefiniteStopWithoutRetry() {
        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.status(429, Map.of("Retry-After", List.of("+60")));
        });

        assertThatThrownBy(() -> importer.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true))
                .isInstanceOf(Importer.SourceLimit.class);
        assertThat(requests.get()).isEqualTo(1);
        var scope = new JudgeRequestQuota(db).activeScopeStop(Instant.now().plusSeconds(86400));
        assertThat(scope.stopped()).isTrue();
        assertThat(scope.httpStatus()).isEqualTo(429);
        assertThat(scope.blockedUntil()).isNull();
    }

    @Test
    void attempt1Http403And429AfterTransient500StillPropagateSourceLimit() {
        for (int status : List.of(403, 429)) {
            sql.update("DELETE FROM judge_poll_scope");
            sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
            var requests = new AtomicInteger();
            server.onRequest(req -> {
                int n = requests.incrementAndGet();
                if (n == 1) {
                    return SimulatedJudgeServer.MockResponse.status(500, Map.of());
                }
                Map<String, List<String>> hdrs = status == 429 ? Map.of("Retry-After", List.of("120")) : Map.of();
                return SimulatedJudgeServer.MockResponse.status(status, hdrs);
            });

            assertThatThrownBy(() -> importer.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true))
                    .as("HTTP %d en attempt 1 debe lanzar SourceLimit, no IOException genérica", status)
                    .isInstanceOf(Importer.SourceLimit.class)
                    .hasMessageContaining(String.valueOf(status));

            assertThat(requests.get()).isEqualTo(2);
            var scope = new JudgeRequestQuota(db).activeScopeStop(Instant.now());
            assertThat(scope.stopped()).isTrue();
            assertThat(scope.httpStatus()).isEqualTo(status);
        }
    }

    @Test
    void addOptionalMetadataPropagatesSourceLimitOnAttempt0AndAttempt1ForBothEndpoints() {
        // 1. credits.php devuelve 500 en attempt 0 y 403 en attempt 1 -> debe propagar SourceLimit (no ignorar IOException).
        var creditsHits = new AtomicInteger();
        server.onRequest(req -> {
            if (req.path().startsWith("/problem/credits.php")) {
                return creditsHits.incrementAndGet() == 1
                        ? SimulatedJudgeServer.MockResponse.status(500, Map.of())
                        : SimulatedJudgeServer.MockResponse.status(403, Map.of());
            }
            return SimulatedJudgeServer.MockResponse.json(200, "{\"category\":[]}");
        });
        assertThatThrownBy(() -> importer.addOptionalMetadata(116, json.createObjectNode(), true))
                .isInstanceOf(Importer.SourceLimit.class)
                .hasMessageContaining("403");
        assertThat(creditsHits.get()).isEqualTo(2);

        // 2. credits.php OK, /ws/problem/116/cat devuelve 500 en attempt 0 y 429 en attempt 1 -> debe propagar SourceLimit.
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        var catHits = new AtomicInteger();
        server.onRequest(req -> {
            if (req.path().startsWith("/problem/credits.php")) {
                return SimulatedJudgeServer.MockResponse.raw(200, "text/html",
                        "<div id=\"credits\"></div>".getBytes(java.nio.charset.StandardCharsets.UTF_8), Map.of());
            }
            return catHits.incrementAndGet() == 1
                    ? SimulatedJudgeServer.MockResponse.status(500, Map.of())
                    : SimulatedJudgeServer.MockResponse.status(429, Map.of("Retry-After", List.of("60")));
        });
        assertThatThrownBy(() -> importer.addOptionalMetadata(116, json.createObjectNode(), true))
                .isInstanceOf(Importer.SourceLimit.class)
                .hasMessageContaining("429");
        assertThat(catHits.get()).isEqualTo(2);
    }

    @Test
    void existingScopeStopBlocksImporterWithZeroHttpRequestsAndStopCommitsBeforeGateRelease() throws Exception {
        var requests = new AtomicInteger();
        server.onRequest(req -> {
            requests.incrementAndGet();
            return SimulatedJudgeServer.MockResponse.raw(200, "text/html",
                    "ok".getBytes(java.nio.charset.StandardCharsets.UTF_8), Map.of());
        });
        new JudgeRequestQuota(db).recordScopeStop(403, null, "WS 403");

        assertThatThrownBy(() -> importer.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true))
                .isInstanceOf(Importer.SourceLimit.class);
        assertThat(requests.get()).isZero();

        // Verificar que recordScopeStop se confirma ANTES de liberar judge_request_gate:
        // mientras fetch recibe 403, un hilo concurrente intentando reservar para catálogo nunca consigue turno.
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        var inHttp = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        server.onRequest(req -> {
            inHttp.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return SimulatedJudgeServer.MockResponse.status(403, Map.of());
        });

        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<?> fetchFut = pool.submit(() -> {
                assertThatThrownBy(() -> importer.fetch(server.baseUri().resolve("/problem/statement.php?id=116"), false, true))
                        .isInstanceOf(Importer.SourceLimit.class);
                return null;
            });
            assertThat(inHttp.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Boolean> competitor = pool.submit(() -> {
                var q = new JudgeRequestQuota(db);
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (System.nanoTime() < end) {
                    if (q.reserve(UUID.randomUUID(), Instant.now(), true)) {
                        return true;
                    }
                    if (q.activeScopeStop(Instant.now()).stopped()) {
                        return false;
                    }
                    Thread.sleep(5);
                }
                return false;
            });
            release.countDown();
            fetchFut.get(10, TimeUnit.SECONDS);
            assertThat(competitor.get(10, TimeUnit.SECONDS))
                    .as("Ningún competidor debe obtener ticket antes de persistirse el 403")
                    .isFalse();
        }
    }
}
