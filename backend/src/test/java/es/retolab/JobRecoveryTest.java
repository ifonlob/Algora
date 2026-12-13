package es.retolab;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class JobRecoveryTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17");

    @Test
    void reconcilesPersistedJobsBeforeWorkersStart(CapturedOutput output) {
        try (var first = application().run(settings())) {
            assertThat(first.getBean(JdbcTemplate.class)
                    .queryForObject("SELECT count(*) FROM problem WHERE starter", Integer.class)).isPositive();
        }
        // The first context closed its pool; seed the exact durable states left by a crash.
        var sql = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        sql.update("UPDATE problem SET checked_at=now() WHERE starter");
        UUID revision = sql.queryForObject("""
                INSERT INTO revision(problem_id,code,name,kind,language)
                VALUES (595,'codigo_sintetico','Prueba','RUN','C') RETURNING id
                """, UUID.class);
        UUID test = sql.queryForObject("""
                INSERT INTO test_case(problem_id,origin,name,stdin)
                VALUES (595,'PERSONAL','Prueba','entrada_sintetica') RETURNING id
                """, UUID.class);
        UUID compiling = execution(sql, revision, "COMPILING");
        UUID running = execution(sql, revision, "RUNNING");
        UUID canceled = execution(sql, revision, "CANCELING");
        UUID done = execution(sql, revision, "DONE");
        UUID expired = execution(sql, revision, "QUEUED");
        sql.update("UPDATE execution SET created_at=now()-interval '31 minutes' WHERE id=?", expired);
        sql.update("""
                INSERT INTO execution_case(problem_id, execution_id, test_id, position, result)
                VALUES (595,?,?,0,'{"outcome":"OBSERVED"}')
                """, running, test);
        UUID queuedReview = review(sql, revision, "QUEUED");
        UUID runningReview = review(sql, revision, "RUNNING");
        UUID importing = sql.queryForObject("""
                INSERT INTO import_job(mode,state) VALUES ('STARTER','RUNNING') RETURNING id
                """, UUID.class);

        ApplicationListener<ApplicationStartedEvent> checkRecovery = event -> {
            var db = event.getApplicationContext().getBean(JdbcTemplate.class);
            assertThat(executionState(db, compiling)).isEqualTo("FAILED");
            assertThat(executionState(db, running)).isEqualTo("FAILED");
            assertThat(executionState(db, canceled)).isEqualTo("CANCELED");
            assertThat(executionState(db, done)).isEqualTo("DONE");
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM execution WHERE id IN (?,?,?) AND finished_at IS NOT NULL AND failure IS NOT NULL
                    """, Integer.class, compiling, running, canceled)).isEqualTo(3);
            assertThat(db.queryForObject("""
                    SELECT r.code='codigo_sintetico' AND r.language='C'
                           AND e.profile->>'file'='solution.c' AND ec.result->>'outcome'='OBSERVED'
                    FROM execution e JOIN execution_case ec ON ec.execution_id=e.id
                    JOIN revision r ON r.id=e.revision_id
                    WHERE e.id=? AND ec.test_id=? AND r.id=? AND e.comparator=?
                    """, Boolean.class, running, test, revision, Comparison.VERSION)).isTrue();
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM tutoring WHERE id IN (?,?) AND state='FAILED'
                      AND failure LIKE '%reinició%' AND answer IS NULL
                    """, Integer.class, queuedReview, runningReview)).isEqualTo(2);
        };
        try (var restarted = application().listeners(checkRecovery).run(settings())) {
            JdbcTemplate db = restarted.getBean(JdbcTemplate.class);
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                assertThat(importState(db, importing)).isEqualTo("DONE");
                assertThat(executionState(db, expired)).isEqualTo("FAILED");
                assertThat(db.queryForObject("SELECT failure FROM execution WHERE id=?", String.class, expired))
                        .contains("expiró en la cola");
            });
        }
        assertThat(output.getOut())
                .contains("ejecucion=" + running + " evento=reinicio estado=FAILED",
                          "consulta=" + queuedReview + " evento=reinicio estado=FAILED",
                          "importacion=" + importing + " evento=reinicio estado=QUEUED")
                .doesNotContain("codigo_sintetico", "entrada_sintetica", "nota_sintetica");
    }

    private SpringApplicationBuilder application() {
        return new SpringApplicationBuilder(RetolabApplication.class).web(WebApplicationType.NONE);
    }

    private String[] settings() {
        return new String[] {"--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=" + postgres.getUsername(),
                "--spring.datasource.password=" + postgres.getPassword(), "--retolab.load-samples=false",
                "--retolab.ai-key=", "--retolab.ai-model=", "--retolab.runner-token="};
    }

    private static UUID execution(JdbcTemplate sql, UUID revision, String state) {
        UUID id = UUID.randomUUID();
        sql.update("""
                INSERT INTO execution(id,problem_id,revision_id,request_hash,state,comparator,profile)
                VALUES (?,595,?,'fixture',?,?,'{"file":"solution.c"}')
                """, id, revision, state, Comparison.VERSION);
        return id;
    }

    private static UUID review(JdbcTemplate sql, UUID revision, String state) {
        return sql.queryForObject("""
                INSERT INTO tutoring(problem_id,revision_id,action,level,instructions,provider,model,prompt_version,state)
                VALUES (595,?,'REVIEW',3,'nota_sintetica','fixture','fixture','fixture',?) RETURNING id
                """, UUID.class, revision, state);
    }

    private static String executionState(JdbcTemplate sql, UUID id) {
        return sql.queryForObject("SELECT state FROM execution WHERE id=?", String.class, id);
    }

    private static String importState(JdbcTemplate sql, UUID id) {
        return sql.queryForObject("SELECT state FROM import_job WHERE id=?", String.class, id);
    }
}
