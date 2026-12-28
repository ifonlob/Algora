package es.retolab;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Exclusión compartida entre procesos y coordinación de paradas 403/429. Nunca mantiene transacciones durante HTTP. */
final class JudgeRequestQuota {
    static final String JUDGE = "ACEPTA_EL_RETO";
    private final Db db;

    JudgeRequestQuota(Db db) {
        this.db = db;
    }

    boolean reserve(UUID ticket, Instant now, boolean catalog) {
        var at = now.atOffset(ZoneOffset.UTC);
        return db.sql.update("""
                UPDATE judge_request_gate
                SET ticket = ?, reserved_at = ?
                WHERE judge = ? AND ticket IS NULL
                  AND (CASE WHEN ? THEN next_catalog_at ELSE next_ws_at END) <= ?
                  AND NOT EXISTS (
                      SELECT 1 FROM judge_poll_scope s
                      WHERE s.judge = judge_request_gate.judge
                        AND s.stopped
                        AND (s.blocked_until IS NULL OR s.blocked_until > ?)
                  )
                  AND (? OR EXISTS (
                      SELECT 1 FROM judge_intent
                      WHERE state = 'POLLING' AND next_poll_at <= statement_timestamp()
                        AND (lease_until IS NULL OR lease_until <= statement_timestamp())
                  ))
                """, ticket, at, JUDGE, catalog, at, at, catalog) == 1;
    }

    JudgePollStore.PollScopeState activeScopeStop(Instant now) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        JudgePollStore.PollScopeState row = db.one("""
                SELECT stopped, http_status, blocked_until, reason
                FROM judge_poll_scope WHERE judge = ?
                """, (rs, ignored) -> {
            boolean stopped = rs.getBoolean("stopped");
            Integer status = rs.getObject("http_status", Integer.class);
            OffsetDateTime until = rs.getObject("blocked_until", OffsetDateTime.class);
            return new JudgePollStore.PollScopeState(
                    stopped, status, until == null ? null : until.toInstant(), rs.getString("reason"));
        }, JUDGE);
        if (row == null || !row.stopped()) {
            return JudgePollStore.PollScopeState.open();
        }
        if (row.httpStatus() != null && row.httpStatus() == 429
                && row.blockedUntil() != null && !effectiveNow.isBefore(row.blockedUntil())) {
            return JudgePollStore.PollScopeState.open();
        }
        return row;
    }

    JudgePollStore.PollScopeState recordScopeStop(int httpStatus, Instant blockedUntil, String reason) {
        if (httpStatus != 403 && httpStatus != 429) {
            throw Api.invalid("Estado HTTP no válido para detener el ámbito de sondeo.");
        }
        String sanitizedReason = reason == null ? null : reason.length() <= 300 ? reason : reason.substring(0, 300);
        Instant candidateUntil = httpStatus == 403 ? null : blockedUntil;
        return db.transaction(() -> {
            // Asegurar fila presente antes de FOR UPDATE para serializar escrituras concurrentes.
            db.sql.update("""
                    INSERT INTO judge_poll_scope(judge, stopped, http_status, blocked_until, reason, updated_at)
                    VALUES (?, false, NULL, NULL, NULL, statement_timestamp())
                    ON CONFLICT (judge) DO NOTHING
                    """, JUDGE);
            JudgePollStore.PollScopeState current = db.one("""
                    SELECT stopped, http_status, blocked_until, reason
                    FROM judge_poll_scope WHERE judge = ? FOR UPDATE
                    """, (rs, ignored) -> {
                boolean stopped = rs.getBoolean("stopped");
                Integer status = rs.getObject("http_status", Integer.class);
                OffsetDateTime until = rs.getObject("blocked_until", OffsetDateTime.class);
                return new JudgePollStore.PollScopeState(
                        stopped, status, until == null ? null : until.toInstant(), rs.getString("reason"));
            }, JUDGE);

            int nextStatus;
            Instant nextUntil;
            String nextReason;
            if (current != null && current.stopped()) {
                if ((current.httpStatus() != null && current.httpStatus() == 403) || httpStatus == 403) {
                    nextStatus = 403;
                    nextUntil = null;
                    nextReason = httpStatus == 403 ? sanitizedReason : current.reason();
                } else {
                    nextStatus = 429;
                    if (current.blockedUntil() == null || candidateUntil == null) {
                        nextUntil = null;
                        nextReason = candidateUntil == null ? sanitizedReason : current.reason();
                    } else if (candidateUntil.isAfter(current.blockedUntil())) {
                        nextUntil = candidateUntil;
                        nextReason = sanitizedReason;
                    } else {
                        nextUntil = current.blockedUntil();
                        nextReason = current.reason();
                    }
                }
            } else {
                nextStatus = httpStatus;
                nextUntil = candidateUntil;
                nextReason = sanitizedReason;
            }

            OffsetDateTime nextUntilParam = nextUntil == null ? null : nextUntil.atOffset(ZoneOffset.UTC);
            db.sql.update("""
                    UPDATE judge_poll_scope
                    SET stopped = true, http_status = ?, blocked_until = ?, reason = ?,
                        updated_at = statement_timestamp()
                    WHERE judge = ?
                    """, nextStatus, nextUntilParam, nextReason, JUDGE);
            // Pasar cualquier otro intento POLLING activo del mismo juez a RECONCILE.
            db.sql.update("""
                    UPDATE judge_intent
                    SET state = 'RECONCILE', lease_owner = NULL, lease_until = NULL,
                        next_poll_at = NULL,
                        remote_error_code = ?,
                        remote_error_message = ?,
                        version = version + 1,
                        updated_at = statement_timestamp()
                    WHERE judge = ? AND state = 'POLLING'
                    """, "http_" + nextStatus,
                    nextReason != null ? nextReason : "El juez detuvo las consultas automáticas.",
                    JUDGE);
            return new JudgePollStore.PollScopeState(true, nextStatus, nextUntil, nextReason);
        });
    }

    void finish(UUID ticket, Instant now, Duration interval, boolean spaceCatalog) {
        var deadline = now.plus(interval).atOffset(ZoneOffset.UTC);
        // Contar desde el cierre es conservador incluso si DNS o el transporte se demoran.
        int changed = db.sql.update("""
                UPDATE judge_request_gate
                SET ticket = NULL, reserved_at = NULL,
                    next_ws_at = greatest(next_ws_at, ?),
                    next_catalog_at = CASE WHEN ? THEN greatest(next_catalog_at, ?) ELSE next_catalog_at END
                WHERE ticket = ?
                """, deadline, spaceCatalog, deadline, ticket);
        if (changed != 1) throw new IllegalStateException("Reserva de consulta no reconocida.");
    }

    void cancelBeforeSend(UUID ticket) {
        db.sql.update("UPDATE judge_request_gate SET ticket = NULL, reserved_at = NULL WHERE ticket = ?", ticket);
    }

    record Budget(int used, OffsetDateTime expiresAt) {}

    Budget spend(String remoteId, Instant now, OffsetDateTime intentDeadline) {
        var at = now.atOffset(ZoneOffset.UTC);
        return db.one("""
                INSERT INTO judge_submission_budget AS b(submission_key, used, expires_at)
                SELECT sha256(convert_to(salt::text || ':' || ?, 'UTF8')), 1, least(?, ?)
                FROM judge_request_gate WHERE judge = ?
                ON CONFLICT (submission_key) DO UPDATE SET used = b.used + 1
                WHERE b.used < 8 AND b.expires_at > ?
                RETURNING used, expires_at
                """, (row, n) -> new Budget(row.getInt(1), row.getObject(2, OffsetDateTime.class)),
                remoteId, at.plusMinutes(5), intentDeadline, JUDGE, at);
    }
}
