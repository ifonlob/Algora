package es.retolab;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Almacén en memoria (sin red ni persistencia en Backup v6) de pruebas de titularidad verificadas
 * mediante recibos criptográficos firmados Ed25519.
 * <p>
 * Permanece <strong>desactivado por defecto</strong> ({@code retolab.judge.receipt.enabled=false})
 * hasta que el operador de ¡Acepta el reto! acuerde e implante el contrato técnico.
 */
@Service
@ConditionalOnProperty(name = "retolab.judge.receipt.enabled", havingValue = "true", matchIfMissing = false)
class JudgeReceiptOwnershipStore implements JudgeOwnership, WorkspaceResetHook, JudgeCapabilityContributor {
    private static final int MAX_REPLAY_ENTRIES = 4096;

    record StoredProof(Proof proof, String kid, String jti, Instant expiresAt) {
        @Override
        public String toString() {
            return "StoredProof[kid=" + kid + ", jti=<REDACTED>, expiresAt=" + expiresAt + "]";
        }
    }

    private final JudgeReceiptVerifier verifier;
    private final Clock clock;
    private final Object lock = new Object();
    private final Map<UUID, StoredProof> proofsByIntent = new ConcurrentHashMap<>();
    private final Map<String, Instant> consumedJtis = new ConcurrentHashMap<>();

    @Autowired
    JudgeReceiptOwnershipStore(ObjectMapper json,
                               @Value("${retolab.judge.receipt.keyset-file:}") String keysetFilePath) {
        this(new JudgeReceiptVerifier(
                        json,
                        keysetFilePath == null || keysetFilePath.isBlank() ? null : Path.of(keysetFilePath.trim()),
                        Clock.systemUTC()),
                Clock.systemUTC());
    }

    JudgeReceiptOwnershipStore(JudgeReceiptVerifier verifier, Clock clock) {
        this.verifier = Objects.requireNonNull(verifier, "verifier");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    boolean isActive() {
        return verifier.isConfigured();
    }

    StoredProof registerVerifiedReceipt(JudgeSubmissions.Intent intent,
                                        JudgeSubmissions.Profile profile,
                                        String rawReceipt) {
        Objects.requireNonNull(intent, "intent");
        if (profile == null) {
            throw new Api(409, "perfil_requerido",
                    "Se requiere una cuenta declarada que coincida con el recibo firmado.");
        }
        if (intent.observedRemoteId() == null) {
            throw new Api(409, "envio_sin_id",
                    "El intento todavía no tiene un identificador remoto observado.");
        }

        JudgeReceiptVerifier.VerifiedReceipt verified = verifier.verify(rawReceipt);

        if (!Objects.equals(verified.accountId(), profile.accountId())) {
            throw new Api(409, "recibo_discrepancia",
                    "La cuenta del recibo firmado no coincide con el perfil activo.");
        }
        if (intent.expectedAccount() != null && !Objects.equals(verified.accountId(), intent.expectedAccount())) {
            throw new Api(409, "recibo_discrepancia",
                    "La cuenta del recibo firmado no coincide con la cuenta esperada del intento.");
        }
        if (!Objects.equals(verified.remoteId(), intent.observedRemoteId())) {
            throw new Api(409, "recibo_discrepancia",
                    "El identificador de envío del recibo no coincide con el envío observado.");
        }
        if (verified.problemId() != intent.problemId()) {
            throw new Api(409, "recibo_discrepancia",
                    "El problema del recibo firmado no coincide con este intento.");
        }
        if (verified.language() != intent.language()) {
            throw new Api(409, "recibo_discrepancia",
                    "El lenguaje del recibo firmado no coincide con este intento.");
        }

        String replayKey = verified.issuer() + "|" + verified.jti();
        Instant now = clock.instant();
        synchronized (lock) {
            pruneExpiredLocked(now);
            Instant existingExpiry = consumedJtis.get(replayKey);
            if (existingExpiry != null && existingExpiry.isAfter(now)) {
                throw new Api(409, "recibo_repetido",
                        "Este recibo de titularidad ya ha sido utilizado.");
            }
            if (consumedJtis.size() >= MAX_REPLAY_ENTRIES) {
                throw new Api(429, "demasiados_recibos",
                        "Se alcanzó el límite temporal de recibos activos. Espera a que caduquen.");
            }
            consumedJtis.put(replayKey, verified.expiresAt());
            Proof proof = new Proof(
                    intent.id(),
                    intent.generation(),
                    intent.judge(),
                    profile.epoch(),
                    profile.accountId(),
                    verified.remoteId(),
                    intent.problemId(),
                    intent.language());
            StoredProof stored = new StoredProof(proof, verified.kid(), verified.jti(), verified.expiresAt());
            proofsByIntent.put(intent.id(), stored);
            return stored;
        }
    }

    @Override
    public Proof find(UUID intentId) {
        if (intentId == null) {
            return null;
        }
        StoredProof stored = proofsByIntent.get(intentId);
        if (stored == null) {
            return null;
        }
        Instant now = clock.instant();
        if (!now.isBefore(stored.expiresAt()) || !verifier.isKeyActive(stored.kid())) {
            proofsByIntent.remove(intentId, stored);
            return null;
        }
        return stored.proof();
    }

    void revokeIntent(UUID intentId) {
        if (intentId != null) {
            proofsByIntent.remove(intentId);
        }
    }

    void revokeIntent(UUID intentId, StoredProof expected) {
        if (intentId != null && expected != null) {
            proofsByIntent.remove(intentId, expected);
        }
    }

    @Override
    public void onWorkspaceReplaced(UUID previousGeneration) {
        synchronized (lock) {
            if (previousGeneration == null) {
                proofsByIntent.clear();
                return;
            }
            proofsByIntent.entrySet().removeIf(entry ->
                    previousGeneration.equals(entry.getValue().proof().generation()));
        }
    }

    @Override
    public JudgeCapabilities contribute() {
        return new JudgeCapabilities(false, false, isActive(), null, null);
    }

    private void pruneExpiredLocked(Instant now) {
        Iterator<Map.Entry<String, Instant>> jtiIt = consumedJtis.entrySet().iterator();
        while (jtiIt.hasNext()) {
            if (!jtiIt.next().getValue().isAfter(now)) {
                jtiIt.remove();
            }
        }
        proofsByIntent.entrySet().removeIf(entry -> !now.isBefore(entry.getValue().expiresAt()));
    }
}
