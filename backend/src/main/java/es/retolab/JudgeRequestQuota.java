package es.retolab;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** Exclusión compartida entre procesos. Nunca mantiene una transacción abierta durante HTTP. */
final class JudgeRequestQuota {
    private final Db db;

    JudgeRequestQuota(Db db) {
        this.db = db;
    }

    boolean reserve(UUID ticket, Instant now, boolean catalog) {
        var at = now.atOffset(ZoneOffset.UTC);
        return db.sql.update("""
                UPDATE judge_request_gate
                SET ticket = ?, reserved_at = ?
                WHERE judge = 'ACEPTA_EL_RETO' AND ticket IS NULL
                  AND (CASE WHEN ? THEN next_catalog_at ELSE next_ws_at END) <= ?
                  AND (? OR EXISTS (
                      SELECT 1 FROM judge_intent
                      WHERE state = 'POLLING' AND next_poll_at <= statement_timestamp()
                        AND (lease_until IS NULL OR lease_until <= statement_timestamp())
                  ))
                """, ticket, at, catalog, at, catalog) == 1;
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
                FROM judge_request_gate WHERE judge = 'ACEPTA_EL_RETO'
                ON CONFLICT (submission_key) DO UPDATE SET used = b.used + 1
                WHERE b.used < 8 AND b.expires_at > ?
                RETURNING used, expires_at
                """, (row, n) -> new Budget(row.getInt(1), row.getObject(2, OffsetDateTime.class)),
                remoteId, at.plusMinutes(5), intentDeadline, at);
    }
}
