package es.retolab;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;

@Service
class AdaptiveDecisions {
    enum Source { BASELINE, HYBRID }
    enum Outcome { PENDING, UNKNOWN, POSITIVE, NEGATIVE }
    record Capture(UUID id, JsonNode report) {}
    record Selection(String family, Source source, int problemId) {}
    record FollowUp(UUID sessionId, UUID observationId, Outcome outcome, String witness) {}
    private record Choice(UUID sessionId, Selection selection) {}

    // Origen de la captura en model_versions.capture. La evaluación separa la
    // oferta mostrada del dashboard (:shown) de la comparativa explícita PUT
    // (:explicit); filas legadas sin sufijo u otro valor cuentan como explícitas.
    static final String CAPTURE_EXPLICIT = "decisiones-adaptativas-v1:explicit";
    static final String CAPTURE_SHOWN = "decisiones-adaptativas-v1:shown";

    private final Db db;
    private final Learning learning;
    private final HybridShadow hybrid;

    AdaptiveDecisions(Db db, Learning learning, HybridShadow hybrid) {
        this.db = db;
        this.learning = learning;
        this.hybrid = hybrid;
    }

    Capture capture(UUID generation, UUID id) {
        try {
            return captureOnce(generation, id);
        } catch (ConcurrencyFailureException issue) {
            var existing = db.write(generation, () -> stored(id, false));
            if (existing != null) return existing;
            return captureOnce(generation, id);
        }
    }

    private Capture captureOnce(UUID generation, UUID id) {
        var existing = db.write(generation, () -> stored(id, false));
        if (existing != null) return existing;
        var now = db.sql.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class)
                .withOffsetSameInstant(ZoneOffset.UTC);
        var report = hybrid.shadow(now);
        var versions = Map.of("hybrid", report.policyVersion(), "baseline", Learning.SUGGESTION_POLICY,
                "bkt", Bkt.VERSION, "elo", Elo.VERSION, "fsrs", FsrsShadow.VERSION,
                "graph", Taxonomy.VERSION, "observations", Learning.OBSERVATION_POLICY,
                "capture", CAPTURE_EXPLICIT);
        return db.write(generation, () -> {
            db.sql.update("""
                    INSERT INTO adaptive_decision(id,decided_at,model_versions,report)
                    VALUES (?,?,?::jsonb,?::jsonb) ON CONFLICT DO NOTHING
                    """,
                    id, report.computedAt(), db.encode(versions), db.encode(report));
            var saved = stored(id, false);
            if (saved != null) return saved;
            throw new org.springframework.dao.CannotAcquireLockException("Captura concurrente en curso");
        });
    }

    Capture captureReport(UUID generation, UUID id, HybridShadow.ShadowReport report) {
        try {
            return captureReportOnce(generation, id, report);
        } catch (org.springframework.dao.ConcurrencyFailureException issue) {
            var existing = db.write(generation, () -> stored(id, false));
            if (existing != null) return existing;
            return captureReportOnce(generation, id, report);
        }
    }

    private Capture captureReportOnce(UUID generation, UUID id, HybridShadow.ShadowReport report) {
        var existing = db.write(generation, () -> stored(id, false));
        if (existing != null) return existing;
        var versions = Map.of("hybrid", report.policyVersion(), "baseline", Learning.SUGGESTION_POLICY,
                "bkt", Bkt.VERSION, "elo", Elo.VERSION, "fsrs", FsrsShadow.VERSION,
                "graph", Taxonomy.VERSION, "observations", Learning.OBSERVATION_POLICY,
                "capture", CAPTURE_SHOWN);
        return db.write(generation, () -> {
            db.sql.update("""
                    INSERT INTO adaptive_decision(id,decided_at,model_versions,report)
                    VALUES (?,?,?::jsonb,?::jsonb) ON CONFLICT DO NOTHING
                    """,
                    id, report.computedAt(), db.encode(versions), db.encode(report));
            var saved = stored(id, false);
            if (saved != null) return saved;
            throw new org.springframework.dao.CannotAcquireLockException("Captura concurrente en curso");
        });
    }

    private Capture stored(UUID id, boolean lock) {
        return db.one("SELECT report FROM adaptive_decision WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new Capture(id, db.node(rs, "report")), id);
    }

    boolean linked(UUID decision, UUID session) {
        return Boolean.TRUE.equals(db.sql.queryForObject(
                "SELECT EXISTS(SELECT FROM adaptive_choice WHERE decision_id=? AND session_id=?)",
                Boolean.class, decision, session));
    }

    Learning.Session start(UUID generation, UUID id, Selection selection) {
        return db.write(generation, () -> {
            var capture = stored(id, true);
            if (capture == null) throw Api.missing("No existe esa comparativa guardada.");
            var existing = db.one("""
                    SELECT c.session_id,c.family,c.source,s.problem_id FROM adaptive_choice c
                    JOIN practice_session s ON s.id=c.session_id WHERE c.decision_id=?
                    """, (rs, n) -> new Choice(rs.getObject(1, UUID.class),
                    new Selection(rs.getString(2), Source.valueOf(rs.getString(3)), rs.getInt(4))), id);
            if (existing != null) {
                if (!selection.equals(existing.selection())) throw Api.conflict("Ya elegiste otro reto de esta lista. Elige de nuevo en la lista actualizada.");
                var session = learning.lockSession(existing.sessionId());
                if (session.finishedAt() != null) throw Api.conflict("Esa comparativa ya se practicó en una sesión cerrada.");
                if (session.pausedAt() != null) throw Api.conflict("Esta sesión está en pausa. Reanúdala para continuar.");
                return session;
            }
            var family = capture.report().path("families").valueStream()
                    .filter(f -> f.path("family").asText().equals(selection.family())).findFirst();
            boolean offered = family.isPresent() && switch (selection.source()) {
                case BASELINE -> family.get().path("v2Suggestion").path("problemId").asInt() == selection.problemId();
                case HYBRID -> family.get().path("hybrid").valueStream()
                        .anyMatch(c -> c.path("problemId").asInt() == selection.problemId());
            };
            if (!offered) throw Api.invalid("El reto no pertenece a esa opción de la comparativa.");
            var prefs = learning.workspace().preferences();
            var session = learning.startSession(generation, new Learning.StartSession(selection.problemId(),
                    prefs.goal(), prefs.minutes(), "REVIEW".equals(selection.family())));
            db.sql.update("INSERT INTO adaptive_choice(decision_id,session_id,family,source) VALUES (?,?,?,?)",
                    id, session.id(), selection.family(), selection.source().name());
            return session;
        });
    }

    FollowUp followUp(UUID id) {
        var result = db.one("""
                SELECT s.id session_id, o.id observation_id,
                    CASE WHEN s.finished_at IS NULL THEN 'PENDING'
                         WHEN s.review AND s.review_rating='AGAIN' THEN 'NEGATIVE'
                         WHEN s.review AND s.review_rating IN ('HARD','GOOD','EASY') THEN 'POSITIVE'
                         WHEN NOT s.review AND (%s) THEN 'POSITIVE'
                         ELSE 'UNKNOWN' END outcome,
                    CASE WHEN s.review AND s.review_rating IS NOT NULL THEN 'DECLARED_RECALL'
                         WHEN NOT s.review AND (%s) THEN 'ELIGIBLE_SOLVE' END witness
                FROM adaptive_decision d LEFT JOIN adaptive_choice c ON c.decision_id=d.id
                LEFT JOIN practice_session s ON s.id=c.session_id
                LEFT JOIN learning_observation o ON o.session_id=s.id AND o.problem_id=s.problem_id
                    AND o.finished_at=s.finished_at AND o.started_at=s.started_at
                WHERE d.id=?
                """.formatted(BktShadow.ELIGIBLE, BktShadow.ELIGIBLE), (rs, n) -> new FollowUp(rs.getObject("session_id", UUID.class),
                "ELIGIBLE_SOLVE".equals(rs.getString("witness")) ? rs.getObject("observation_id", UUID.class) : null,
                Outcome.valueOf(rs.getString("outcome")), rs.getString("witness")), id);
        if (result == null) throw Api.missing("No existe esa comparativa guardada.");
        return result;
    }

    List<RankingEvaluation.Result> evaluate(OffsetDateTime from, OffsetDateTime until) {
        var window = new TemporalEvaluation.Window(TemporalEvaluation.Origin.REAL, from.toInstant(), until.toInstant());
        var decisions = new ArrayList<RankingEvaluation.Decision>();
        var outcomes = new ArrayList<RankingEvaluation.FollowUp>();
        db.sql.query("""
                SELECT d.id,d.decided_at,d.report,d.model_versions,c.family,c.chosen_at,s.problem_id FROM adaptive_decision d
                LEFT JOIN adaptive_choice c ON c.decision_id=d.id LEFT JOIN practice_session s ON s.id=c.session_id
                WHERE d.decided_at>=? AND d.decided_at<? ORDER BY d.decided_at,d.id
                """, rs -> {
            String id = rs.getString("id");
            var report = db.node(rs, "report");
            var versions = db.node(rs, "model_versions");
            var savedBaseline = versions.path("baseline").asText();
            String baselinePolicy = savedBaseline.isBlank() ? Learning.SUGGESTION_POLICY : savedBaseline;
            boolean shownCapture = CAPTURE_SHOWN.equals(versions.path("capture").asText());
            // K3: la cohorte incluye la versión de observaciones guardada;
            // sin valor persistido se declara «sin-registrar», nunca la vigente.
            var savedObservations = versions.path("observations").asText();
            String observationsPolicy = savedObservations.isBlank() ? "sin-registrar" : savedObservations;
            var at = rs.getObject("decided_at", OffsetDateTime.class).toInstant();
            for (var family : report.path("families")) {
                String name = family.path("family").asText();
                String key = id + ":" + name;
                String policy = report.path("policyVersion").asText()
                        + (family.path("coldStart").asBoolean(false) ? ":cold-start" : "")
                        + (shownCapture ? ":shown" : "")
                        + ":obs=" + observationsPolicy;
                var candidates = family.path("hybrid").valueStream().map(c -> new RankingEvaluation.Candidate(
                        c.path("problemId").asInt(), c.path("primaryConcept").asText())).toList();
                var baseline = family.path("v2Suggestion").path("problemId");
                decisions.add(new RankingEvaluation.Decision(key, at, policy, baselinePolicy, name,
                        baseline.isIntegralNumber() ? baseline.asInt() : null, candidates));
                if (name.equals(rs.getString("family"))) {
                    outcomes.add(new RankingEvaluation.FollowUp(key,
                            rs.getObject("chosen_at", OffsetDateTime.class).toInstant(), rs.getInt("problem_id")));
                }
            }
        }, from, until);
        return RankingEvaluation.evaluate(window, decisions, outcomes);
    }
}
