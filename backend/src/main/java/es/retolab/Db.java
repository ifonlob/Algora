package es.retolab;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Db {
    final JdbcTemplate sql;
    final ObjectMapper json;
    private final TransactionTemplate transactions;

    Db(JdbcTemplate sql, ObjectMapper json, TransactionTemplate transactions) {
        this.sql = sql;
        this.json = json;
        this.transactions = transactions;
    }

    <T> T one(String query, RowMapper<T> mapper, Object... args) {
        List<T> rows = sql.query(query, mapper, args);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    <T> T transaction(Supplier<T> operation) {
        return transactions.execute(status -> operation.get());
    }

    <T> T readSnapshot(Supplier<T> operation) {
        return transaction(() -> {
            sql.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY");
            return operation.get();
        });
    }

    OffsetDateTime snapshotTime() {
        return sql.queryForObject("SELECT transaction_timestamp()", OffsetDateTime.class)
                .withOffsetSameInstant(ZoneOffset.UTC);
    }

    <T> T write(UUID generation, Supplier<T> operation) {
        return locked(generation, false, operation);
    }

    // afterCommit aún tiene asociados los recursos de la transacción ya terminada.
    // Publicar bajo FOR SHARE requiere una transacción independiente y corta.
    void withCommittedWorkspace(UUID generation, Runnable publish) {
        var fresh = new TransactionTemplate(transactions.getTransactionManager());
        fresh.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        fresh.executeWithoutResult(status -> {
            checkWorkspace(generation, false);
            publish.run();
        });
    }

    // Serializa el reemplazo o revocación de sesión del puente contra prepare/claim/observed.
    void withExclusiveWorkspace(UUID generation, Runnable operation) {
        var fresh = new TransactionTemplate(transactions.getTransactionManager());
        fresh.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        fresh.executeWithoutResult(status -> {
            checkWorkspace(generation, true);
            operation.run();
        });
    }

    <T> T replace(UUID generation, Supplier<T> operation) {
        return locked(generation, true, operation);
    }

    private <T> T locked(UUID generation, boolean exclusive, Supplier<T> operation) {
        return transaction(() -> {
            checkWorkspace(generation, exclusive);
            return operation.get();
        });
    }

    private void checkWorkspace(UUID generation, boolean exclusive) {
        UUID current = sql.queryForObject("SELECT generation FROM workspace" + (exclusive ? " FOR UPDATE" : " FOR SHARE"),
                UUID.class);
        if (generation != null && !generation.equals(current)) {
            throw new Api(409, "espacio_cambiado", "Los datos se han restaurado o borrado. Recarga antes de guardar.");
        }
    }

    JsonNode node(ResultSet row, String name) throws SQLException {
        String value = row.getString(name);
        return value == null ? null : parse(value);
    }

    JsonNode parse(String input) {
        try {
            return json.readTree(input);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON interno no válido", e);
        }
    }

    String encode(Object data) {
        try {
            return json.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo serializar el dato", e);
        }
    }

    static String checkedText(String value, int maxBytes, String label) {
        if (value != null && (value.indexOf('\0') >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
                || value.getBytes(StandardCharsets.UTF_8).length > maxBytes)) {
            throw Api.invalid(label + " debe ser texto UTF-8 de hasta " + maxBytes + " bytes, sin caracteres nulos.");
        }
        return value;
    }

    static String hash(String value) {
        return hash(value.getBytes(StandardCharsets.UTF_8));
    }

    static String hash(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
