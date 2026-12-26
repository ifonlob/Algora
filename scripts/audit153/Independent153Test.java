package es.retolab;

import static org.junit.jupiter.api.Assertions.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;

// Sin servidor de aplicación, cliente HTTP ni planificador. Solo PG en Testcontainers.
class Independent153Test {
    static final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17");
    static Db db;
    static JdbcTemplate sql;
    static UUID gen;
    static Practice practice;
    static Learning learning;
    final Instant now = Instant.parse("2030-01-01T00:00:00Z");
    final Duration gap = Duration.ofSeconds(10);
    static final String ext = "a".repeat(32);

    @BeforeAll static void start() {
        pg.start();
        var ds = new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());
        org.flywaydb.core.Flyway.configure().dataSource(ds).load().migrate();
        sql = new JdbcTemplate(ds);
        db = new Db(sql,new ObjectMapper().findAndRegisterModules(),
            new TransactionTemplate(new DataSourceTransactionManager(ds)));
        practice = new Practice(db);
        learning = new Learning(db,new Catalog(db,practice),practice);
        gen = sql.queryForObject("SELECT generation FROM workspace",UUID.class);
    }
    @AfterAll static void stop() { pg.stop(); }
    @BeforeEach void reset() {
        sql.update("DELETE FROM judge_submission_budget");
        sql.update("UPDATE judge_request_gate SET ticket=null,reserved_at=null,next_catalog_at='-infinity',next_ws_at='-infinity'");
        sql.update("DELETE FROM judge_poll_scope");
        sql.update("DELETE FROM judge_intent_event");
        sql.update("DELETE FROM judge_intent");
        sql.update("DELETE FROM judge_profile");
    }
    @Test void simultaneousBudgetAndBoundary() throws Exception {
        var barrier = new CyclicBarrier(16);
        var end = now.plusSeconds(600).atOffset(ZoneOffset.UTC);
        try (var pool = Executors.newFixedThreadPool(16)) {
            var results = new ArrayList<Future<JudgeRequestQuota.Budget>>();
            for(int i=0;i<16;i++) results.add(pool.submit(() -> {
                barrier.await(10,TimeUnit.SECONDS);
                return new JudgeRequestQuota(db).spend("456",now,end);
            }));
            Set<Integer> numbers = new TreeSet<>();
            int wins=0;
            for(var f:results) {
                var b=f.get(10,TimeUnit.SECONDS);
                if(b!=null) {
                    wins++;
                    assertEquals(now.plusSeconds(300),b.expiresAt().toInstant());
                    numbers.add(b.used());
                }
            }
            assertEquals(8,wins);
            assertEquals(Set.of(1,2,3,4,5,6,7,8),numbers);
        }
        var q = new JudgeRequestQuota(db);
        assertNotNull(q.spend("457",now,end));
        assertNotNull(q.spend("457",now.plusMillis(299999),end));
        assertNull(q.spend("457",now.plusSeconds(300),end));
    }
    @Test void abortCommitAndOrphan() {
        var q = new JudgeRequestQuota(db);
        UUID t = UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> db.transaction(() -> {
            assertTrue(q.reserve(t,now,true));
            q.spend("58",now,now.plusSeconds(200).atOffset(ZoneOffset.UTC));
            throw new IllegalStateException("fault");
        }));
        assertEquals(0,sql.queryForObject("select count(*) from judge_submission_budget",Integer.class));
        assertTrue(q.reserve(t,now,true));
        assertFalse(new JudgeRequestQuota(db).reserve(UUID.randomUUID(),now.plusSeconds(86400),true));
        assertThrows(IllegalStateException.class,()->q.finish(UUID.randomUUID(),now,gap,true));
        q.finish(t,now,gap,true);
        assertFalse(q.reserve(t,now.plusMillis(9999),true));
        assertTrue(q.reserve(t,now.plusSeconds(10),true));
    }
    @Test void scopeAndCatalogueAreDistinct() {
        var store=new JudgeSubmissions(db,practice,learning,List.of(),false);
        store.recordScopeStop(429,now.plusSeconds(90),"a");
        store.recordScopeStop(429,now.plusSeconds(15),"b");
        assertTrue(store.scopeState(now.plusSeconds(89)).stopped());
        assertFalse(store.scopeState(now.plusSeconds(90)).stopped());
        store.recordScopeStop(429,null,"c");
        store.recordScopeStop(403,null,"d");
        store.recordScopeStop(429,now.plusSeconds(30),"e");
        assertEquals(403,store.scopeState(now.plusSeconds(86400)).httpStatus());
        // Caracterización: no confundir un bloqueo del WS con uno de todo el origen.
        boolean admitted = new JudgeRequestQuota(db).reserve(UUID.randomUUID(),now,true);
        System.out.println("AUDIT scope=403 catalogReservation="+admitted);
        assertTrue(admitted);
        assertFalse(store.hasOwnershipSource());
        var noProvider=new JudgeSubmissions(db,practice,learning,List.of(),true);
        assertFalse(noProvider.hasOwnershipSource());
        assertEquals(403,assertThrows(Api.class,()->noProvider.updateProfile(gen,"42",true)).status);
        assertEquals(403,assertThrows(Api.class,()->store.updateProfile(gen,"42",true)).status);
    }
    @Test void retryAfterRequiresUnambiguousDeltaSeconds() throws Exception {
        var parser=JudgeWsClient.class.getDeclaredMethod("parseRetryAfter",java.net.http.HttpHeaders.class);
        parser.setAccessible(true);
        var mismatches=new ArrayList<String>();
        for(var values:List.of(List.of("60"),List.of("86401"),List.of("+60"),List.of("60","3600"))) {
            var headers=java.net.http.HttpHeaders.of(Map.of("Retry-After",values),(k,v)->true);
            var parsed=(Duration)parser.invoke(null,headers);
            var expected=values.equals(List.of("60")) ? Duration.ofMinutes(1) : null;
            if (!Objects.equals(expected,parsed)) mismatches.add(values+" => "+parsed);
        }
        System.out.println("AUDIT Retry-After unexpected bounded delays="+mismatches);
        assertTrue(mismatches.isEmpty(),"Espera inválida o ambigua debe detener hasta revisión");
    }
    @Test void oldPairReplacementExpiryAndRevocation() {
        var c=new JudgeBridgeSecurityTest.MutableClock(now,ZoneOffset.UTC);
        var bridge=new JudgeBridgeSecurity(db,true,Set.of(ext),c,8741);
        var first=bridge.startPairing(gen,ext);
        bridge.completePairing(first.code(),ext,8741);
        var stale=bridge.startPairing(gen,ext);
        var current=bridge.startPairing(gen,ext);
        assertTrue(bridge.status().paired());
        assertEquals(current.challengeId(),bridge.status().pendingChallengeId());
        var err=assertThrows(Api.class,()->bridge.completePairing(stale.code(),ext,8741));
        assertEquals(401,err.status);
        assertEquals("no_autorizado",err.code);
        c.advance(Duration.ofMillis(89999));
        assertEquals(current.challengeId(),bridge.status().pendingChallengeId());
        c.advance(Duration.ofMillis(1));
        assertNull(bridge.status().pendingChallengeId());
        assertTrue(bridge.status().paired());
        assertEquals(401,assertThrows(Api.class,()->bridge.completePairing(current.code(),ext,8741)).status);
        var last=bridge.startPairing(gen,ext);
        bridge.revoke(gen);
        assertFalse(bridge.status().paired());
        assertNull(bridge.status().pendingChallengeId());
        assertEquals(401,assertThrows(Api.class,()->bridge.completePairing(last.code(),ext,8741)).status);
    }
    @Test void accountReplacementDuringProofRead() {
        sql.update("insert into problem(id,title,personal_only,reviewed_source,pedagogy) values (116,'A',false,?,'{}')","a".repeat(64));
        var change=new AtomicBoolean();
        var proof=new AtomicReference<JudgeOwnership.Proof>();
        var disabled=new JudgeSubmissions(db,practice,learning,List.of(),false);
        // Doble de almacén aislado; nunca se construye un poller ni un transporte.
        var store=new JudgeSubmissions(db,practice,learning,List.of(),true,id->{
            var snapshot=proof.get();
            if(change.getAndSet(false)) disabled.updateProfile(gen,"43");
            return snapshot;
        });
        var p=store.updateProfile(gen,"42",true);
        var i=store.prepare(116,gen,new JudgeSubmissions.PrepareRequest(
            UUID.randomUUID(),null,"class Main {}",Language.JAVA,null,"D_PLUS")).intent();
        proof.set(new JudgeOwnership.Proof(i.id(),gen,i.judge(),p.epoch(),"42","512",116,Language.JAVA));
        store.reconcile(i.id(),gen,new JudgeSubmissions.ReconcileRequest(i.version(),"512"));
        var task=store.reserveDispatch("unit",Duration.ofSeconds(60),UUID.randomUUID(),Instant.now()).orElseThrow();
        change.set(true);
        var result=store.authorizedLanguage(task);
        assertEquals("43",store.profile().accountId());
        assertTrue(store.authorizedLanguage(task).isEmpty());
        System.out.println("AUDIT staleAuthorization="+result.isPresent()+" freshAuthorization=false transport=absent");
        assertTrue(result.isEmpty(),"No debe aceptarse una prueba si el perfil cambió durante find");
    }
}
