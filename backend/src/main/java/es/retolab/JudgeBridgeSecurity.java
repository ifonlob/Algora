package es.retolab;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import com.fasterxml.jackson.core.JsonParser;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
class JudgeBridgeSecurity implements WorkspaceResetHook, JudgeCapabilityContributor, JudgeBridgeSessionGuard {
    static final Pattern EXTENSION_ID_PATTERN = Pattern.compile("^[a-p]{32}$");
    static final Pattern NONCE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    static final Duration PAIRING_TTL = Duration.ofSeconds(90);
    static final Duration SESSION_IDLE_TTL = Duration.ofMinutes(10);
    static final Duration SESSION_ABSOLUTE_TTL = Duration.ofMinutes(30);
    static final int MAX_NONCES_PER_PAIR = 2048;

    private static final int SECRET_BYTES = 32;
    private static final int G1_MAX_FILE_BYTES = 16384;
    private static final int G1_MAX_EXPERIMENTAL_DAYS = 90;
    private static final String G1_OPERATOR = "aceptaelreto.com";
    private static final String G1_PROVENANCE = "https://aceptaelreto.com/doc/contact.php";
    static final String G1_SCOPE_PASSIVE_VERDICT = "passive_submission_verdict";
    static final String G1_SCOPE_AUTO_SUBMIT = "user_initiated_auto_submit";
    static final String G1_SCOPE_BACKGROUND_TAB = "background_submission_tab";
    private static final Set<String> G1_REQUIRED_SCOPES_G2A = Set.of(
            "form_autofill",
            "passive_submission_id",
            "local_private_storage",
            "direct_ce_only");
    private static final Set<String> G1_REQUIRED_SCOPES_G2A_PLUS = Set.of(
            "form_autofill",
            "passive_submission_id",
            "local_private_storage",
            "direct_ce_only",
            G1_SCOPE_PASSIVE_VERDICT);
    private static final Set<String> G1_REQUIRED_SCOPES_G2A_PLUS_PLUS = Set.of(
            "form_autofill",
            "passive_submission_id",
            "local_private_storage",
            "direct_ce_only",
            G1_SCOPE_PASSIVE_VERDICT,
            G1_SCOPE_AUTO_SUBMIT,
            G1_SCOPE_BACKGROUND_TAB);
    private static final Set<String> G1_ALLOWED_BROWSERS = Set.of("chrome", "chromium", "brave");
    private static final Set<String> G1_ALLOWED_LANGUAGES = Set.of("JAVA", "C", "CPP");
    private static final Set<String> G1_FORBIDDEN_KEY_FRAGMENTS = Set.of(
            "cookie", "password", "passwd", "token", "bearer", "secret",
            "email", "username", "personalname", "recipient", "privatekey",
            "authorization", "apikey", "sessionid");
    private static final Pattern G1_FORBIDDEN_VALUE_PATTERN = Pattern.compile(
            "(?:/home|/Users)/[^\\s'\"\\\\,;]+|[A-Za-z]:\\\\Users\\\\[^\\s'\";/]+"
                    + "|BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY"
                    + "|\\bgh[pousr]_[A-Za-z0-9]{20,}\\b|\\bgithub_pat_[A-Za-z0-9_]{20,}\\b"
                    + "|\\bsk-[A-Za-z0-9_-]{20,}\\b|\\b(?:AKIA|ASIA)[A-Z0-9]{16}\\b|JSESSIONID"
                    + "|\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern G1_ISO_DATE_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final Pattern G1_ISO_TIMESTAMP_PATTERN = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})$");
    private static final int UNAUTH_LIMIT_PER_MIN = 10;
    private static final int PAIRING_LIMIT_PER_MIN = 10;
    private static final int PAIR_LIMIT_PER_MIN = 60;
    private static final int GLOBAL_AUTH_LIMIT_PER_MIN = 120;
    private static final int OPTIONS_LIMIT_PER_MIN = 60;
    private static final Duration RATE_WINDOW = Duration.ofMinutes(1);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64URL = Base64.getUrlEncoder().withoutPadding();

    record StartPairingRequest(@NotBlank String extensionId) {}

    record CompletePairingRequest(
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) @NotBlank String code,
            String profileId, String publicKey, String signature) {
        CompletePairingRequest(String code) { this(code, null, null, null); }
        @Override public String toString() { return "CompletePairingRequest[redacted]"; }
    }

    record AutoPairRequest(@NotBlank @Size(max = 128) String nonce,
                           String profileId, String publicKey, String signature) {
        AutoPairRequest(String nonce) { this(nonce, null, null, null); }
        @Override public String toString() { return "AutoPairRequest[redacted]"; }
    }

    record ChallengeRequest(@NotBlank @Size(max = 64) String profileId) {}

    record ChallengeIssued(String challenge, OffsetDateTime expiresAt) {}

    record SessionCheckRequest(@NotBlank @Size(max = 128) String nonce) {}

    record PairingIssued(String code, int port, UUID instanceId, long judgeEpoch, OffsetDateTime expiresAt,
                         UUID challengeId) {
        @Override public String toString() {
            return "PairingIssued[port=" + port + ", instanceId=" + instanceId
                    + ", judgeEpoch=" + judgeEpoch + ", expiresAt=" + expiresAt + ", code=redacted]";
        }
    }

    record SessionIssued(String token, long pairEpoch, OffsetDateTime expiresAt, OffsetDateTime idleExpiresAt,
                         boolean verdictObserve, boolean autoSubmit, boolean backgroundTab, boolean profileBound) {
        SessionIssued(String token, long pairEpoch, OffsetDateTime expiresAt, OffsetDateTime idleExpiresAt,
                      boolean verdictObserve) {
            this(token, pairEpoch, expiresAt, idleExpiresAt, verdictObserve, false, false, false);
        }

        SessionIssued(String token, long pairEpoch, OffsetDateTime expiresAt, OffsetDateTime idleExpiresAt) {
            this(token, pairEpoch, expiresAt, idleExpiresAt, false, false, false, false);
        }

        @Override public String toString() {
            return "SessionIssued[pairEpoch=" + pairEpoch + ", expiresAt=" + expiresAt
                    + ", idleExpiresAt=" + idleExpiresAt + ", verdictObserve=" + verdictObserve
                    + ", autoSubmit=" + autoSubmit + ", backgroundTab=" + backgroundTab + ", token=redacted]";
        }
    }

    record BridgeStatus(boolean enabled, boolean paired, String extensionId,
                        OffsetDateTime expiresAt, OffsetDateTime idleExpiresAt,
                        UUID instanceId, Set<String> allowedExtensionIds, UUID pendingChallengeId,
                        boolean verdictObserve, boolean autoSubmit, boolean backgroundTab,
                        boolean manuallyRevoked) {
        BridgeStatus(boolean enabled, boolean paired, String extensionId,
                     OffsetDateTime expiresAt, OffsetDateTime idleExpiresAt,
                     UUID instanceId, Set<String> allowedExtensionIds, UUID pendingChallengeId,
                     boolean verdictObserve, boolean autoSubmit, boolean backgroundTab) {
            this(enabled, paired, extensionId, expiresAt, idleExpiresAt, instanceId,
                    allowedExtensionIds, pendingChallengeId, verdictObserve, autoSubmit, backgroundTab, false);
        }

        BridgeStatus(boolean enabled, boolean paired, String extensionId,
                     OffsetDateTime expiresAt, OffsetDateTime idleExpiresAt,
                     UUID instanceId, Set<String> allowedExtensionIds, UUID pendingChallengeId,
                     boolean verdictObserve) {
            this(enabled, paired, extensionId, expiresAt, idleExpiresAt, instanceId,
                    allowedExtensionIds, pendingChallengeId, verdictObserve, false, false, false);
        }

        BridgeStatus(boolean enabled, boolean paired, String extensionId,
                     OffsetDateTime expiresAt, OffsetDateTime idleExpiresAt,
                     UUID instanceId, Set<String> allowedExtensionIds, UUID pendingChallengeId) {
            this(enabled, paired, extensionId, expiresAt, idleExpiresAt, instanceId,
                    allowedExtensionIds, pendingChallengeId, false, false, false, false);
        }
    }

    record BridgeSessionView(UUID pairId, UUID workspaceGeneration, String extensionId, long judgeEpoch,
                             Instant createdAt, Instant expiresAt, Instant idleExpiresAt) {}

    private record PairingChallenge(UUID id, byte[] codeHash, UUID instanceId, int port, UUID workspaceGeneration,
                                    String extensionId, long judgeEpoch, Instant createdAt, Instant expiresAt) {}

    private static final class BridgeSession {
        final UUID pairId;
        final byte[] tokenHash;
        final UUID instanceId;
        final int port;
        final UUID workspaceGeneration;
        final String extensionId;
        final long judgeEpoch;
        final Instant createdAt;
        final Instant expiresAt;
        final RateBucket pairBucket;
        final Set<String> usedNonces = new HashSet<>();
        final Set<UUID> ownedIntentIds = new HashSet<>();
        Instant lastUsedAt;

        BridgeSession(UUID pairId, byte[] tokenHash, UUID instanceId, int port,
                      UUID workspaceGeneration, String extensionId, long judgeEpoch,
                      Instant createdAt, Instant expiresAt, RateBucket pairBucket) {
            this.pairId = pairId;
            this.tokenHash = tokenHash;
            this.instanceId = instanceId;
            this.port = port;
            this.workspaceGeneration = workspaceGeneration;
            this.extensionId = extensionId;
            this.judgeEpoch = judgeEpoch;
            this.createdAt = createdAt;
            this.expiresAt = expiresAt;
            this.pairBucket = pairBucket;
            this.lastUsedAt = createdAt;
        }

        Instant idleExpiresAt() {
            Instant candidate = lastUsedAt.plus(SESSION_IDLE_TTL);
            return candidate.isBefore(expiresAt) ? candidate : expiresAt;
        }

        boolean isExpired(Instant now) {
            return !now.isBefore(expiresAt) || !now.isBefore(idleExpiresAt());
        }

        BridgeSessionView view() {
            return new BridgeSessionView(pairId, workspaceGeneration, extensionId, judgeEpoch,
                    createdAt, expiresAt, idleExpiresAt());
        }

        @Override public String toString() {
            return "BridgeSession[pairId=" + pairId + ", extensionId=" + extensionId + ", token=redacted]";
        }
    }

    private static final class RateBucket {
        private final int maxRequests;
        private final Duration window;
        private final Clock clock;
        private final ArrayDeque<Instant> timestamps = new ArrayDeque<>();

        RateBucket(int maxRequests, Duration window, Clock clock) {
            this.maxRequests = maxRequests;
            this.window = window;
            this.clock = clock;
        }

        synchronized boolean tryAcquire() {
            return acquire() != null;
        }

        synchronized Instant acquire() {
            Instant now = clock.instant();
            Instant cutoff = now.minus(window);
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(cutoff)) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxRequests) return null;
            timestamps.addLast(now);
            return now;
        }

        synchronized void refund(Instant stamp) {
            if (stamp != null) {
                timestamps.removeFirstOccurrence(stamp);
            }
        }
    }

    private final Db db;
    private final boolean enabledFlag;
    private final boolean verdictObserveFlag;
    private final boolean autoSubmitFlag;
    private final boolean backgroundTabFlag;
    private final boolean autoPairFlag;
    private final Set<String> allowedExtensionIds;
    private final Clock clock;
    private final int instancePort;
    static final String BRIDGE_STATE_FILE_NAME = "bridge-state.json";
    static final String BRIDGE_PROFILE_FILE_NAME = "bridge-profile.json";
    private static final int BRIDGE_STATE_MAX_BYTES = 4096;
    private static final int BRIDGE_PROFILE_MAX_BYTES = 4096;
    private static final Duration PROFILE_CHALLENGE_TTL = Duration.ofMinutes(2);
    private static final int PROFILE_KEY_BYTES = 32;
    private static final int PROFILE_SIGNATURE_BYTES = 64;
    private static final byte[] ED25519_SPKI_PREFIX = {
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00 };
    private static final Set<PosixFilePermission> BRIDGE_STATE_PERMS = PosixFilePermissions.fromString("rw-------");
    private final Path g1AuthFile;
    private final Path desktopConfigDir;
    private final BridgeControlNotifier controlNotifier;
    private final String g1Sha256;
    private final ObjectMapper g1Json = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final UUID instanceId;
    private final RateBucket unauthBucket;
    private final RateBucket pairingBucket;
    private final RateBucket globalAuthBucket;
    private final RateBucket optionsBucket;
    private final Object stateLock = new Object();
    private final Object persistenceLock = new Object();

    private record ProfileBinding(UUID profileId, String extensionId, byte[] publicKey,
                                  UUID workspaceGeneration, long judgeEpoch) {}

    private record ProfileChallenge(byte[] challengeHash, UUID profileId, Instant expiresAt) {}

    private PairingChallenge pendingPairing;
    private BridgeSession activeSession;
    private long revocationEpoch;
    private boolean autoPairBlockedByManualRevoke;
    private volatile ProfileBinding boundProfile;
    private ProfileChallenge pendingProfileChallenge;

    @Autowired
    JudgeBridgeSecurity(Db db,
                        @Value("${retolab.judge.bridge-enabled:false}") boolean enabled,
                        @Value("${retolab.judge.bridge-extension-ids:}") String rawAllowedExtensionIds,
                        @Value("${server.port:8741}") int instancePort,
                        @Value("${retolab.judge.bridge-g1-auth-file:}") String rawG1AuthFile,
                        @Value("${retolab.judge.bridge-verdict-observe-enabled:false}") boolean verdictObserveEnabled,
                        @Value("${retolab.judge.bridge-auto-submit-enabled:false}") boolean autoSubmitEnabled,
                        @Value("${retolab.judge.bridge-background-tab-enabled:false}") boolean backgroundTabEnabled,
                        @Value("${retolab.judge.bridge-g1-sha256:}") String g1Sha256,
                        @Value("${retolab.judge.bridge-auto-pair-enabled:false}") boolean autoPairEnabled,
                        @Value("${retolab.desktop.config-dir:}") String rawDesktopConfigDir,
                        ObjectProvider<BridgeControlNotifier> controlNotifierProvider) {
        this(db, enabled, parseExtensionIds(rawAllowedExtensionIds), Clock.systemUTC(), instancePort,
                rawG1AuthFile == null || rawG1AuthFile.isBlank() ? null : Path.of(rawG1AuthFile.strip()),
                verdictObserveEnabled, autoSubmitEnabled, backgroundTabEnabled, g1Sha256, autoPairEnabled,
                rawDesktopConfigDir == null || rawDesktopConfigDir.isBlank() ? null : Path.of(rawDesktopConfigDir.strip()),
                controlNotifierProvider == null ? null : controlNotifierProvider.getIfAvailable());
    }

    JudgeBridgeSecurity(Db db, boolean enabled, String rawAllowedExtensionIds, int instancePort,
                        String rawG1AuthFile) {
        this(db, enabled, parseExtensionIds(rawAllowedExtensionIds), Clock.systemUTC(), instancePort,
                rawG1AuthFile == null || rawG1AuthFile.isBlank() ? null : Path.of(rawG1AuthFile.strip()),
                false, false, false);
    }

    JudgeBridgeSecurity(Db db, boolean enabled, Set<String> allowedExtensionIds, Clock clock, int instancePort) {
        this(db, enabled, allowedExtensionIds, clock, instancePort, null, false, false, false);
    }

    JudgeBridgeSecurity(Db db, boolean enabled, Set<String> allowedExtensionIds, Clock clock, int instancePort,
                        Path g1AuthFile) {
        this(db, enabled, allowedExtensionIds, clock, instancePort, g1AuthFile, false, false, false);
    }

    JudgeBridgeSecurity(Db db, boolean enabled, Set<String> allowedExtensionIds, Clock clock, int instancePort,
                        Path g1AuthFile, boolean verdictObserveEnabled) {
        this(db, enabled, allowedExtensionIds, clock, instancePort, g1AuthFile, verdictObserveEnabled, false, false);
    }

    JudgeBridgeSecurity(Db db, boolean enabled, Set<String> allowedExtensionIds, Clock clock, int instancePort,
                        Path g1AuthFile, boolean verdictObserveEnabled,
                        boolean autoSubmitEnabled, boolean backgroundTabEnabled) {
        this(db, enabled, allowedExtensionIds, clock, instancePort, g1AuthFile,
                verdictObserveEnabled, autoSubmitEnabled, backgroundTabEnabled, "");
    }

    JudgeBridgeSecurity(Db db, boolean enabled, Set<String> allowedExtensionIds, Clock clock, int instancePort,
                        Path g1AuthFile, boolean verdictObserveEnabled, boolean autoSubmitEnabled,
                        boolean backgroundTabEnabled, String g1Sha256) {
        this(db, enabled, allowedExtensionIds, clock, instancePort, g1AuthFile,
                verdictObserveEnabled, autoSubmitEnabled, backgroundTabEnabled, g1Sha256, false);
    }

    JudgeBridgeSecurity(Db db, boolean enabled, Set<String> allowedExtensionIds, Clock clock, int instancePort,
                        Path g1AuthFile, boolean verdictObserveEnabled, boolean autoSubmitEnabled,
                        boolean backgroundTabEnabled, String g1Sha256, boolean autoPairEnabled) {
        this(db, enabled, allowedExtensionIds, clock, instancePort, g1AuthFile,
                verdictObserveEnabled, autoSubmitEnabled, backgroundTabEnabled, g1Sha256, autoPairEnabled,
                null, null);
    }

    JudgeBridgeSecurity(Db db, boolean enabled, Set<String> allowedExtensionIds, Clock clock, int instancePort,
                        Path g1AuthFile, boolean verdictObserveEnabled, boolean autoSubmitEnabled,
                        boolean backgroundTabEnabled, String g1Sha256, boolean autoPairEnabled,
                        Path desktopConfigDir, BridgeControlNotifier controlNotifier) {
        this.g1Sha256 = g1Sha256 == null ? "" : g1Sha256;
        this.db = Objects.requireNonNull(db);
        this.enabledFlag = enabled;
        this.verdictObserveFlag = verdictObserveEnabled;
        this.autoSubmitFlag = autoSubmitEnabled;
        this.backgroundTabFlag = backgroundTabEnabled;
        this.autoPairFlag = autoPairEnabled;
        this.allowedExtensionIds = sanitizeExtensionIds(allowedExtensionIds);
        this.clock = Objects.requireNonNull(clock);
        this.instancePort = instancePort;
        this.g1AuthFile = g1AuthFile;
        this.desktopConfigDir = desktopConfigDir;
        this.controlNotifier = controlNotifier == null ? new BridgeControlNotifier() {} : controlNotifier;
        this.instanceId = UUID.randomUUID();
        this.unauthBucket = new RateBucket(UNAUTH_LIMIT_PER_MIN, RATE_WINDOW, clock);
        this.pairingBucket = new RateBucket(PAIRING_LIMIT_PER_MIN, RATE_WINDOW, clock);
        this.globalAuthBucket = new RateBucket(GLOBAL_AUTH_LIMIT_PER_MIN, RATE_WINDOW, clock);
        this.optionsBucket = new RateBucket(OPTIONS_LIMIT_PER_MIN, RATE_WINDOW, clock);
        this.autoPairBlockedByManualRevoke = loadPersistentManualRevoke();
        this.boundProfile = loadProfileBinding();
    }

    static Set<String> parseExtensionIds(String raw) {
        if (raw == null || raw.isBlank()) return Set.of();
        Set<String> valid = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String candidate = part.strip();
            if (EXTENSION_ID_PATTERN.matcher(candidate).matches()) {
                valid.add(candidate);
            }
        }
        return Collections.unmodifiableSet(valid);
    }

    private static Set<String> sanitizeExtensionIds(Set<String> raw) {
        if (raw == null || raw.isEmpty()) return Set.of();
        Set<String> valid = new LinkedHashSet<>();
        for (String item : raw) {
            if (item != null && EXTENSION_ID_PATTERN.matcher(item).matches()) {
                valid.add(item);
            }
        }
        return Collections.unmodifiableSet(valid);
    }

    boolean isStaticallyConfigured() {
        return enabledFlag && !allowedExtensionIds.isEmpty() && g1AuthFile != null;
    }

    boolean isEnabled() {
        if (!isStaticallyConfigured()) {
            return false;
        }
        if (readValidG1Scopes() == null) {
            revokeForG1Invalidation();
            return false;
        }
        return true;
    }

    @Override
    public boolean isVerdictObserveEnabled() {
        if (!verdictObserveFlag || !isStaticallyConfigured()) {
            return false;
        }
        Set<String> scopes = readValidG1Scopes();
        if (scopes == null) {
            revokeForG1Invalidation();
            return false;
        }
        return scopes.contains(G1_SCOPE_PASSIVE_VERDICT);
    }

    @Override
    public boolean isBackgroundTabEnabled() {
        if (!backgroundTabFlag || !isStaticallyConfigured()) {
            return false;
        }
        Set<String> scopes = readValidG1Scopes();
        if (scopes == null) {
            revokeForG1Invalidation();
            return false;
        }
        return scopes.contains(G1_SCOPE_BACKGROUND_TAB);
    }

    @Override
    public boolean isAutoSubmitEnabled() {
        if (!autoSubmitFlag || !backgroundTabFlag || !verdictObserveFlag || !isStaticallyConfigured()) {
            return false;
        }
        Set<String> scopes = readValidG1Scopes();
        if (scopes == null) {
            revokeForG1Invalidation();
            return false;
        }
        return scopes.contains(G1_SCOPE_PASSIVE_VERDICT)
                && scopes.contains(G1_SCOPE_BACKGROUND_TAB)
                && scopes.contains(G1_SCOPE_AUTO_SUBMIT);
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(JudgeBridgeSecurity.class);

    private void handleSessionExpired(UUID expiredGeneration) {
        if (expiredGeneration == null) return;
        scheduleOrRunIsolation(expiredGeneration);
        controlNotifier.notifySessionExpired();
    }

    private void revokeForG1Invalidation() {
        UUID affectedGeneration;
        synchronized (stateLock) {
            revocationEpoch++;
            pendingPairing = null;
            affectedGeneration = activeSession != null ? activeSession.workspaceGeneration : null;
            revokeSessionLocked();
        }
        if (affectedGeneration != null) {
            scheduleOrRunIsolation(affectedGeneration);
        }
        if (affectedGeneration != null) {
            controlNotifier.notifySessionRevoked("g1_invalidated");
        }
    }

    private void scheduleOrRunIsolation(UUID workspaceGeneration) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()
                && org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            tryIsolateGenerationIfUnpaired(workspaceGeneration);
                        }
                    });
        } else {
            tryIsolateGenerationIfUnpaired(workspaceGeneration);
        }
    }

    private void tryIsolateGenerationIfUnpaired(UUID workspaceGeneration) {
        try {
            db.withExclusiveWorkspace(workspaceGeneration, () -> {
                synchronized (stateLock) {
                    if (activeSession != null
                            && Objects.equals(activeSession.workspaceGeneration, workspaceGeneration)) {
                        return;
                    }
                }
                isolateSessionBridgeIntentsInTx(workspaceGeneration);
            });
        } catch (Api conflict) {
            LOG.warn("Aislamiento diferido omitido por conflicto de espacio ({})", conflict.code);
        } catch (RuntimeException ex) {
            LOG.warn("No se pudo aislar intentos BRIDGE tras finalizar sesión ({})", ex.getClass().getSimpleName());
        }
    }

    private record G1Authorization(Set<String> scopes, Instant validUntil) {}

    private Set<String> readValidG1Scopes() {
        G1Authorization authorization = readValidG1Authorization();
        return authorization == null ? null : authorization.scopes();
    }

    Instant autoSubmitDeadline(BridgeSessionView session) {
        G1Authorization authorization = readValidG1Authorization();
        if (authorization == null || !authorization.scopes().equals(G1_REQUIRED_SCOPES_G2A_PLUS_PLUS)) {
            throw new Api(403, "autoenvio_desactivado", "La autorización G1 de autoenvío ya no está vigente.");
        }
        return java.util.stream.Stream.of(authorization.validUntil(), session.expiresAt(), session.idleExpiresAt(),
                clock.instant().plusSeconds(5)).min(Instant::compareTo).orElseThrow();
    }

    private G1Authorization readValidG1Authorization() {
        if (g1AuthFile == null) {
            return null;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                    g1AuthFile, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || !attrs.isRegularFile()
                    || attrs.size() <= 0 || attrs.size() > G1_MAX_FILE_BYTES) {
                return null;
            }
            byte[] bytes;
            try (InputStream in = Files.newInputStream(g1AuthFile, LinkOption.NOFOLLOW_LINKS)) {
                bytes = in.readNBytes(G1_MAX_FILE_BYTES + 1);
            }
            if (bytes.length == 0 || bytes.length > G1_MAX_FILE_BYTES) {
                return null;
            }
            // Desktop aprueba unos bytes concretos. Otro G1 válido también
            // debe invalidar la sesión si sustituye al autorizado en caliente.
            if (!g1Sha256.isEmpty() && !java.util.HexFormat.of().formatHex(sha256(bytes)).equals(g1Sha256)) {
                return null;
            }
            JsonNode root = g1Json.readTree(bytes);
            if (root == null || !root.isObject() || hasForbiddenPiiOrSecrets(root)) {
                return null;
            }
            JsonNode schema = root.get("schemaVersion");
            if (schema == null || !schema.isInt() || schema.intValue() != 1) {
                return null;
            }
            if (!"G1".equals(textOrNull(root, "gate"))) {
                return null;
            }
            JsonNode revoked = root.get("revoked");
            JsonNode revokedAt = root.get("revokedAt");
            if (!"ACTIVE".equals(textOrNull(root, "status"))
                    || revoked == null || !revoked.isBoolean() || revoked.booleanValue()
                    || (revokedAt != null && !revokedAt.isNull())) {
                return null;
            }
            if (!"G2_A_EXPERIMENTAL".equals(textOrNull(root, "mode"))
                    || !G1_OPERATOR.equals(textOrNull(root, "operator"))
                    || !G1_PROVENANCE.equals(textOrNull(root, "provenance"))) {
                return null;
            }
            JsonNode manual = root.get("manualSubmitOnly");
            JsonNode lookupAllowed = root.get("lookupAllowed");
            if (manual == null || !manual.isBoolean() || !manual.booleanValue()
                    || lookupAllowed == null || !lookupAllowed.isBoolean() || lookupAllowed.booleanValue()) {
                return null;
            }
            for (String key : Set.of("lookup", "lookupEnabled", "enableLookup")) {
                JsonNode val = root.get(key);
                if (val != null && !val.isNull() && !(val.isBoolean() && !val.booleanValue())) {
                    return null;
                }
            }
            Instant now = clock.instant();
            LocalDate nowDate = now.atZone(ZoneOffset.UTC).toLocalDate();
            String receivedRaw = textOrNull(root, "receivedDate");
            if (receivedRaw == null || !G1_ISO_DATE_PATTERN.matcher(receivedRaw).matches()) {
                return null;
            }
            LocalDate received = LocalDate.parse(receivedRaw);
            if (received.isAfter(nowDate)) {
                return null;
            }
            Instant receivedStart = received.atStartOfDay().toInstant(ZoneOffset.UTC);
            String validUntilRaw = textOrNull(root, "validUntil");
            if (validUntilRaw == null || validUntilRaw.isBlank()) {
                return null;
            }
            Instant validUntil;
            LocalDate validUntilDate;
            if (G1_ISO_DATE_PATTERN.matcher(validUntilRaw.strip()).matches()) {
                validUntilDate = LocalDate.parse(validUntilRaw.strip());
                validUntil = validUntilDate.atTime(23, 59, 59).toInstant(ZoneOffset.UTC);
            } else if (G1_ISO_TIMESTAMP_PATTERN.matcher(validUntilRaw.strip()).matches()) {
                OffsetDateTime parsed = OffsetDateTime.parse(validUntilRaw.strip());
                validUntil = parsed.toInstant();
                validUntilDate = validUntil.atZone(ZoneOffset.UTC).toLocalDate();
            } else {
                return null;
            }
            if (validUntil.isBefore(receivedStart)
                    || ChronoUnit.DAYS.between(received, validUntilDate) > G1_MAX_EXPERIMENTAL_DAYS) {
                return null;
            }
            if (now.isAfter(validUntil)) {
                return null;
            }
            JsonNode scopes = root.get("scopes");
            if (scopes == null || !scopes.isArray() || scopes.isEmpty()) {
                return null;
            }
            Set<String> scopeSet = new HashSet<>();
            for (JsonNode item : scopes) {
                if (!item.isTextual()) {
                    return null;
                }
                scopeSet.add(item.asText());
            }
            if (!scopeSet.equals(G1_REQUIRED_SCOPES_G2A)
                    && !scopeSet.equals(G1_REQUIRED_SCOPES_G2A_PLUS)
                    && !scopeSet.equals(G1_REQUIRED_SCOPES_G2A_PLUS_PLUS)) {
                return null;
            }
            if (!isAllowedNonEmptyStringSubset(root.get("browsers"), G1_ALLOWED_BROWSERS)
                    || !isAllowedNonEmptyStringSubset(root.get("languages"), G1_ALLOWED_LANGUAGES)) {
                return null;
            }
            JsonNode allowedIdsNode = root.get("allowedExtensionIds");
            if (allowedIdsNode != null && !allowedIdsNode.isNull()) {
                if (!allowedIdsNode.isArray() || allowedIdsNode.isEmpty()) {
                    return null;
                }
                Set<String> manifestIds = new HashSet<>();
                for (JsonNode item : allowedIdsNode) {
                    if (!item.isTextual() || !EXTENSION_ID_PATTERN.matcher(item.asText()).matches()) {
                        return null;
                    }
                    manifestIds.add(item.asText());
                }
                if (!manifestIds.containsAll(allowedExtensionIds)) {
                    return null;
                }
            }
            return new G1Authorization(Collections.unmodifiableSet(scopeSet), validUntil);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static boolean isAllowedNonEmptyStringSubset(JsonNode node, Set<String> allowed) {
        if (node == null || !node.isArray() || node.isEmpty()) {
            return false;
        }
        for (JsonNode item : node) {
            if (!item.isTextual() || !allowed.contains(item.asText())) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasForbiddenPiiOrSecrets(JsonNode node) {
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var entry = fields.next();
                String norm = entry.getKey().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
                for (String frag : G1_FORBIDDEN_KEY_FRAGMENTS) {
                    if (norm.contains(frag)) {
                        return true;
                    }
                }
                if (hasForbiddenPiiOrSecrets(entry.getValue())) {
                    return true;
                }
            }
            return false;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                if (hasForbiddenPiiOrSecrets(item)) {
                    return true;
                }
            }
            return false;
        }
        if (node.isTextual()) {
            return G1_FORBIDDEN_VALUE_PATTERN.matcher(node.asText()).find();
        }
        return false;
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    Set<String> allowedExtensionIds() {
        return allowedExtensionIds;
    }

    UUID instanceId() {
        return instanceId;
    }

    int instancePort() {
        return instancePort;
    }

    @Override
    public JudgeCapabilities contribute() {
        boolean active = isEnabled();
        return new JudgeCapabilities(false, active, false,
                active ? null : "El puente local de extensión está desactivado hasta autorización (G1).");
    }

    @Override
    public boolean verdictObserveEnabled() {
        return isVerdictObserveEnabled();
    }

    @Override
    public boolean autoSubmitEnabled() {
        return isAutoSubmitEnabled();
    }

    @Override
    public boolean backgroundTabEnabled() {
        return isBackgroundTabEnabled();
    }

    PairingIssued startPairing(UUID workspace, String extensionId) {
        requireEnabled();
        if (extensionId == null || !EXTENSION_ID_PATTERN.matcher(extensionId).matches()
                || !allowedExtensionIds.contains(extensionId)) {
            throw new Api(403, "extension_no_autorizada", "La extensión no está en la lista autorizada.");
        }
        record WorkspaceSnapshot(UUID generation, long judgeEpoch) {}
        long observedRevocation;
        synchronized (stateLock) {
            observedRevocation = revocationEpoch;
        }
        WorkspaceSnapshot snap = db.write(workspace, () -> {
            UUID currentGen = currentGeneration();
            long epoch = currentEpoch();
            return new WorkspaceSnapshot(currentGen, epoch);
        });
        requireEnabled();
        String rawCode = generateSecret();
        byte[] codeHash = sha256(rawCode);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(PAIRING_TTL);
        // Referencia pública de la emisión, independiente del secreto y sin valor de autenticación.
        UUID challengeId = UUID.randomUUID();
        synchronized (stateLock) {
            if (revocationEpoch != observedRevocation) {
                throw new Api(409, "espacio_cambiado",
                        "El espacio de trabajo o la autorización cambió durante el emparejamiento. Vuelve a emparejar.");
            }
            pendingPairing = new PairingChallenge(challengeId, codeHash, instanceId, instancePort,
                    snap.generation(), extensionId, snap.judgeEpoch(), now, expiresAt);
        }
        return new PairingIssued(rawCode, instancePort, instanceId, snap.judgeEpoch(),
                OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC), challengeId);
    }

    SessionIssued completePairing(String rawCode, String extensionId, int port) {
        return completePairing(rawCode, extensionId, port, null, null, null);
    }

    SessionIssued completePairing(String rawCode, String extensionId, int port,
                                  String profileIdRaw, String publicKeyRaw, String signatureRaw) {
        requireEnabled();
        Instant bucketSlot = pairingBucket.acquire();
        if (bucketSlot == null) {
            throw new Api(429, "demasiadas_solicitudes", "Demasiados intentos de emparejamiento. Espera un minuto.");
        }
        boolean profileSupplied = profileIdRaw != null || publicKeyRaw != null || signatureRaw != null;
        UUID profileId = null;
        byte[] profilePublicKey = null;
        byte[] profileSignature = null;
        if (profileSupplied) {
            profileId = parseProfileId(profileIdRaw);
            profilePublicKey = decodeBase64UrlExact(publicKeyRaw, PROFILE_KEY_BYTES);
            profileSignature = decodeBase64UrlExact(signatureRaw, PROFILE_SIGNATURE_BYTES);
            if (profileId == null || profilePublicKey == null || profileSignature == null
                    || !BASE64URL.encodeToString(profilePublicKey).equals(publicKeyRaw)
                    || !BASE64URL.encodeToString(profileSignature).equals(signatureRaw)) {
                throw unauthorized();
            }
        }
        if (rawCode == null || rawCode.isBlank()) {
            throw unauthorized();
        }
        byte[] candidateHash = sha256(rawCode);
        Instant now = clock.instant();
        PairingChallenge challenge;
        long observedRevocation;
        synchronized (stateLock) {
            if (pendingPairing == null) {
                throw unauthorized();
            }
            if (!now.isBefore(pendingPairing.expiresAt())) {
                pendingPairing = null;
                throw unauthorized();
            }
            boolean hashMatches = MessageDigest.isEqual(pendingPairing.codeHash(), candidateHash);
            boolean bindingMatches = pendingPairing.instanceId().equals(instanceId)
                    && pendingPairing.port() == port
                    && pendingPairing.extensionId().equals(extensionId);
            if (!hashMatches || !bindingMatches) {
                throw unauthorized();
            }
            challenge = pendingPairing;
            pendingPairing = null;
            observedRevocation = revocationEpoch;
        }
        if (profileSupplied && !verifyProfileSignature(profilePublicKey, profileSignature,
                profileEnrollMessage(extensionId, port, profileId, rawCode, publicKeyRaw))) {
            throw unauthorized();
        }
        final UUID enrollProfileId = profileId;
        final byte[] enrollPublicKey = profilePublicKey;
        final boolean enrollProfile = profileSupplied && autoPairFlag;
        final boolean[] issuedProfileBound = { false };

        Instant createdAt = clock.instant();
        Instant expiresAt = createdAt.plus(SESSION_ABSOLUTE_TTL);
        String rawToken = generateSecret();
        byte[] tokenHash = sha256(rawToken);
        BridgeSession created = new BridgeSession(UUID.randomUUID(), tokenHash, instanceId, port,
                challenge.workspaceGeneration(), challenge.extensionId(), challenge.judgeEpoch(),
                createdAt, expiresAt, new RateBucket(PAIR_LIMIT_PER_MIN, RATE_WINDOW, clock));
        final ProfileBinding[] previousBindingRef = { null };
        final ProfileBinding[] newBindingRef = { null };
        final boolean[] prevManualRevokeRef = { false };

        db.withExclusiveWorkspace(challenge.workspaceGeneration(), () -> {
            long currentEpoch = currentEpoch();
            if (currentEpoch != challenge.judgeEpoch()) {
                throw new Api(409, "perfil_cambiado",
                        "El perfil de Acepta el Reto cambió durante el emparejamiento. Vuelve a emparejar.");
            }
            requireEnabled();
            synchronized (stateLock) {
                if (revocationEpoch != observedRevocation) {
                    throw new Api(409, "espacio_cambiado",
                            "El espacio de trabajo cambió durante el emparejamiento. Vuelve a emparejar.");
                }
            }
            // Aislar cualquier intento BRIDGE no terminal de sesiones previas en la misma transacción FOR UPDATE.
            isolateSessionBridgeIntentsInTx(challenge.workspaceGeneration());
            ProfileBinding newBinding = null;
            if (enrollProfile) {
                newBinding = new ProfileBinding(enrollProfileId, extensionId, enrollPublicKey,
                        challenge.workspaceGeneration(), challenge.judgeEpoch());
            }
            synchronized (stateLock) {
                if (revocationEpoch != observedRevocation) {
                    throw new Api(409, "espacio_cambiado",
                            "El espacio de trabajo cambió durante el emparejamiento. Vuelve a emparejar.");
                }
                prevManualRevokeRef[0] = autoPairBlockedByManualRevoke;
                previousBindingRef[0] = boundProfile;
                newBindingRef[0] = newBinding;
            revokeSessionLocked();
                autoPairBlockedByManualRevoke = false;
                if (newBinding != null) {
                    boundProfile = newBinding;
                    pendingProfileChallenge = null;
                    issuedProfileBound[0] = true;
                }
                activeSession = created;
            }
        });
        if (enrollProfile) {
            try {
                persistProfileBinding(new ProfileBinding(enrollProfileId, extensionId, enrollPublicKey,
                        challenge.workspaceGeneration(), challenge.judgeEpoch()));
            } catch (Api ex) {
                // Sin persistencia no hay vinculación: revertir memoria y sesión solo si no hubo cambios concurrentes.
                synchronized (stateLock) {
                    if (activeSession == created) {
                        revokeSessionLocked();
                    }
                    if (boundProfile == newBindingRef[0]) {
                        boundProfile = previousBindingRef[0];
                        autoPairBlockedByManualRevoke = prevManualRevokeRef[0];
                    }
                }
                throw ex;
            }
        }
        persistManualRevokeState(challenge.workspaceGeneration(), false);
        pairingBucket.refund(bucketSlot);

        return new SessionIssued(rawToken, challenge.judgeEpoch(),
                OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(created.idleExpiresAt(), ZoneOffset.UTC),
                isVerdictObserveEnabled(),
                isAutoSubmitEnabled(),
                isBackgroundTabEnabled(),
                issuedProfileBound[0]);
    }


    ChallengeIssued issueProfileChallenge(String profileIdRaw, String extensionId, int port) {
        requireEnabled();
        if (!autoPairFlag) {
            throw new Api(403, "auto_pair_desactivado",
                    "El emparejamiento automático está desactivado.");
        }
        if (extensionId == null || !EXTENSION_ID_PATTERN.matcher(extensionId).matches()
                || allowedExtensionIds.size() != 1
                || !allowedExtensionIds.contains(extensionId)
                || port != instancePort) {
            throw new Api(403, "extension_no_autorizada",
                    "La extensión no está autorizada para emparejamiento automático.");
        }
        UUID profileId = parseProfileId(profileIdRaw);
        if (profileId == null) {
            throw unauthorized();
        }
        Instant now = clock.instant();
        synchronized (stateLock) {
            if (autoPairBlockedByManualRevoke) {
                throw new Api(403, "desvinculada_manualmente",
                        "La extensión se desvinculó manualmente en esta sesión. Vuelve a emparejar desde Ajustes.");
            }
            if (boundProfile == null || !boundProfile.profileId().equals(profileId)
                    || !boundProfile.extensionId().equals(extensionId)) {
                throw unauthorized();
            }
        }
        if (pairingBucket.acquire() == null) {
            throw new Api(429, "demasiadas_solicitudes", "Demasiados intentos de emparejamiento. Espera un minuto.");
        }
        byte[] challengeBytes = new byte[32];
        RANDOM.nextBytes(challengeBytes);
        String challenge = BASE64URL.encodeToString(challengeBytes);
        Instant expiresAt = now.plus(PROFILE_CHALLENGE_TTL);
        synchronized (stateLock) {
            pendingProfileChallenge = new ProfileChallenge(sha256(challenge), profileId, expiresAt);
        }
        return new ChallengeIssued(challenge, OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
    }

    SessionIssued autoPairWithProof(String extensionId, int port, String profileIdRaw, String challengeRaw,
                                    String publicKeyRaw, String signatureRaw) {
        requireEnabled();
        if (!autoPairFlag) {
            throw new Api(403, "auto_pair_desactivado",
                    "El emparejamiento automático está desactivado.");
        }
        if (extensionId == null || !EXTENSION_ID_PATTERN.matcher(extensionId).matches()
                || allowedExtensionIds.size() != 1
                || !allowedExtensionIds.contains(extensionId)
                || port != instancePort) {
            throw new Api(403, "extension_no_autorizada",
                    "La extensión no está autorizada para emparejamiento automático.");
        }
        UUID profileId = parseProfileId(profileIdRaw);
        byte[] newPublicKey = decodeBase64UrlExact(publicKeyRaw, PROFILE_KEY_BYTES);
        byte[] signature = decodeBase64UrlExact(signatureRaw, PROFILE_SIGNATURE_BYTES);
        if (profileId == null || newPublicKey == null || signature == null
                || !BASE64URL.encodeToString(newPublicKey).equals(publicKeyRaw)
                || !BASE64URL.encodeToString(signature).equals(signatureRaw)
                || challengeRaw == null || !NONCE_PATTERN.matcher(challengeRaw).matches()) {
            throw unauthorized();
        }
        ProfileBinding binding;
        long observedRevocation;
        synchronized (stateLock) {
            if (autoPairBlockedByManualRevoke) {
                throw new Api(403, "desvinculada_manualmente",
                        "La extensión se desvinculó manualmente en esta sesión. Vuelve a emparejar desde Ajustes.");
            }
            binding = boundProfile;
            if (binding == null || !binding.profileId().equals(profileId)
                    || !binding.extensionId().equals(extensionId)) {
                throw unauthorized();
            }
            if (pendingProfileChallenge == null
                    || !pendingProfileChallenge.profileId().equals(profileId)
                    || !clock.instant().isBefore(pendingProfileChallenge.expiresAt())
                    || !MessageDigest.isEqual(pendingProfileChallenge.challengeHash(), sha256(challengeRaw))) {
                pendingProfileChallenge = null;
                throw unauthorized();
            }
            // Un solo uso: se consume antes de verificar para impedir reintentos con el mismo reto.
            pendingProfileChallenge = null;
            observedRevocation = revocationEpoch;
        }
        if (!verifyProfileSignature(binding.publicKey(), signature,
                profileRenewMessage(extensionId, port, profileId, challengeRaw, publicKeyRaw))) {
            throw unauthorized();
        }
        UUID currentGen = currentGeneration();
        Instant createdAt = clock.instant();
        Instant expiresAt = createdAt.plus(SESSION_ABSOLUTE_TTL);
        String rawToken = generateSecret();
        byte[] tokenHash = sha256(rawToken);
        long[] issuedEpoch = new long[1];
        ProfileBinding[] rotatedRef = new ProfileBinding[1];
        BridgeSession[] createdRef = new BridgeSession[1];

        db.withExclusiveWorkspace(currentGen, () -> {
            if (!currentGen.equals(binding.workspaceGeneration())) {
                throw unauthorized();
            }
            long currentEpoch = currentEpoch();
            if (currentEpoch != binding.judgeEpoch()) {
                throw new Api(409, "perfil_cambiado",
                        "El perfil de Acepta el Reto cambió durante la renovación. Vuelve a emparejar.");
            }
            requireEnabled();
            synchronized (stateLock) {
                if (autoPairBlockedByManualRevoke) {
                    throw new Api(403, "desvinculada_manualmente",
                            "La extensión se desvinculó manualmente en esta sesión. Vuelve a emparejar desde Ajustes.");
                }
                if (revocationEpoch != observedRevocation) {
                    throw new Api(409, "espacio_cambiado",
                            "El espacio de trabajo cambió durante la renovación.");
                }
                if (activeSession != null && !activeSession.isExpired(clock.instant())) {
                    throw new Api(409, "sesion_activa", "Ya existe una sesión activa del puente.");
                }
            }
            isolateSessionBridgeIntentsInTx(currentGen);
            ProfileBinding rotated = new ProfileBinding(profileId, extensionId, newPublicKey,
                    currentGen, currentEpoch);
            rotatedRef[0] = rotated;
            synchronized (stateLock) {
                if (autoPairBlockedByManualRevoke) {
                    throw new Api(403, "desvinculada_manualmente",
                            "La extensión se desvinculó manualmente en esta sesión. Vuelve a emparejar desde Ajustes.");
                }
                if (revocationEpoch != observedRevocation) {
                    throw new Api(409, "espacio_cambiado",
                            "El espacio de trabajo cambió durante la renovación.");
                }
                if (activeSession != null && !activeSession.isExpired(clock.instant())) {
                    throw new Api(409, "sesion_activa", "Ya existe una sesión activa del puente.");
                }
                revokeSessionLocked();
                boundProfile = rotated;
                createdRef[0] = new BridgeSession(UUID.randomUUID(), tokenHash, instanceId, port,
                        currentGen, extensionId, currentEpoch,
                        createdAt, expiresAt, new RateBucket(PAIR_LIMIT_PER_MIN, RATE_WINDOW, clock));
                activeSession = createdRef[0];
            }
            issuedEpoch[0] = currentEpoch;
        });
        try {
            persistProfileBinding(rotatedRef[0]);
        } catch (Api ex) {
            // Sin persistencia no se emite la sesión y se revierte solo si sigue siendo el binding vigente.
            synchronized (stateLock) {
                if (activeSession == createdRef[0]) {
                    revokeSessionLocked();
                }
                if (boundProfile == rotatedRef[0]) {
                    boundProfile = binding;
                }
            }
            throw ex;
        }

        return new SessionIssued(rawToken, issuedEpoch[0],
                OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC),
                OffsetDateTime.ofInstant(createdAt.plus(SESSION_IDLE_TTL), ZoneOffset.UTC),
                isVerdictObserveEnabled(),
                isAutoSubmitEnabled(),
                isBackgroundTabEnabled(),
                true);
    }

    SessionIssued autoPair(String extensionId, int port) {
        requireEnabled();
        if (!autoPairFlag) {
            throw new Api(403, "auto_pair_desactivado",
                    "El emparejamiento automático está desactivado.");
        }
        if (extensionId == null || !EXTENSION_ID_PATTERN.matcher(extensionId).matches()
                || allowedExtensionIds.size() != 1
                || !allowedExtensionIds.contains(extensionId)
                || port != instancePort) {
            throw new Api(403, "extension_no_autorizada",
                    "La extensión no está autorizada para emparejamiento automático.");
        }
        synchronized (stateLock) {
            if (autoPairBlockedByManualRevoke) {
                throw new Api(403, "desvinculada_manualmente",
                        "La extensión se desvinculó manualmente en esta sesión. Vuelve a emparejar desde Ajustes.");
            }
            if (activeSession != null && !activeSession.isExpired(clock.instant())) {
                throw new Api(409, "sesion_activa", "Ya existe una sesión activa del puente.");
            }
        }
        // Sin identidad de perfil verificada no hay renovación: el extensionId no es una credencial.
        throw unauthorized();
    }

    BridgeSessionView authenticate(String authorizationHeader, String originExtensionId, int port) {
        if (!isEnabled()) {
            throw new Api(403, "puente_desactivado",
                    "El puente local de extensión está desactivado hasta autorización (G1).");
        }
        String rawToken = parseBearerToken(authorizationHeader);
        byte[] candidateHash = rawToken == null ? new byte[32] : sha256(rawToken);
        Instant now = clock.instant();

        UUID expiredGeneration = null;
        BridgeSession session;
        synchronized (stateLock) {
            session = activeSession;
            if (session == null || rawToken == null) {
                throw authFailure();
            }
            if (session.isExpired(now)) {
                expiredGeneration = session.workspaceGeneration;
                revokeSessionLocked();
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
            throw authFailure();
        }
        boolean hashMatches = MessageDigest.isEqual(session.tokenHash, candidateHash);
        boolean originMatches = session.extensionId.equals(originExtensionId) && session.port == port;
        if (!hashMatches || !originMatches) {
            throw authFailure();
        }

        Instant pairSlot = session.pairBucket.acquire();
        if (pairSlot == null) {
            throw new Api(429, "demasiadas_solicitudes", "Demasiadas solicitudes autenticadas. Espera un momento.");
        }
        if (!globalAuthBucket.tryAcquire()) {
            session.pairBucket.refund(pairSlot);
            throw new Api(429, "demasiadas_solicitudes", "Demasiadas solicitudes autenticadas. Espera un momento.");
        }

        synchronized (stateLock) {
            if (activeSession != session || session.isExpired(now)) {
                if (activeSession == session) {
                    expiredGeneration = session.workspaceGeneration;
                    revokeSessionLocked();
                }
            } else {
                session.lastUsedAt = now;
                return session.view();
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        }
        throw authFailure();
    }

    Api recordAuthFailure() {
        return authFailure();
    }

    void consumeNonce(BridgeSessionView sessionView, String nonce) {
        if (sessionView == null) throw unauthorized();
        if (nonce == null || !NONCE_PATTERN.matcher(nonce).matches()) {
            throw Api.invalid("El nonce no tiene un formato válido.");
        }
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        synchronized (stateLock) {
            BridgeSession session = activeSession;
            if (session == null || !session.pairId.equals(sessionView.pairId())) {
                throw unauthorized();
            }
            if (session.isExpired(now)) {
                expiredGeneration = session.workspaceGeneration;
                revokeSessionLocked();
            } else if (session.usedNonces.contains(nonce)) {
                throw new Api(409, "nonce_repetido", "El nonce ya se ha utilizado.");
            } else if (session.usedNonces.size() >= MAX_NONCES_PER_PAIR) {
                throw new Api(429, "limite_nonces",
                        "Se alcanzó el límite de solicitudes de esta sesión. Vuelve a emparejar.");
            } else {
                session.usedNonces.add(nonce);
                return;
            }
        }
        handleSessionExpired(expiredGeneration);
        throw unauthorized();
    }

    void requireMatchingWorkspace(BridgeSessionView sessionView) {
        UUID currentGen = currentGeneration();
        long currentEpoch = currentEpoch();
        if (!Objects.equals(sessionView.workspaceGeneration(), currentGen)
                || currentEpoch != sessionView.judgeEpoch()) {
            revokeIfCurrent(sessionView.pairId());
            throw new Api(409, "espacio_cambiado",
                    "El espacio de trabajo o el perfil de Acepta el Reto cambió. Vuelve a emparejar.");
        }
    }

    boolean allowOptionsRequest() {
        return optionsBucket.tryAcquire();
    }

    boolean allowsCorsOrigin(String extensionId) {
        if (!isEnabled() || extensionId == null || !allowedExtensionIds.contains(extensionId)) {
            return false;
        }
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        boolean allowed;
        synchronized (stateLock) {
            if (activeSession != null) {
                if (activeSession.isExpired(now)) {
                    expiredGeneration = activeSession.workspaceGeneration;
                    revokeSessionLocked();
                    allowed = true;
                } else {
                    allowed = activeSession.extensionId.equals(extensionId);
                }
            } else {
                allowed = true;
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        }
        return allowed;
    }

    BridgeStatus status() {
        Set<String> validScopes = isStaticallyConfigured() ? readValidG1Scopes() : null;
        if (isStaticallyConfigured() && validScopes == null) {
            revokeForG1Invalidation();
        }
        boolean enabled = validScopes != null;
        boolean verdictObserve = enabled && verdictObserveFlag && validScopes.contains(G1_SCOPE_PASSIVE_VERDICT);
        boolean backgroundTab = enabled && backgroundTabFlag && validScopes.contains(G1_SCOPE_BACKGROUND_TAB);
        boolean autoSubmit = enabled && autoSubmitFlag && backgroundTabFlag && verdictObserveFlag
                && validScopes.contains(G1_SCOPE_PASSIVE_VERDICT)
                && validScopes.contains(G1_SCOPE_BACKGROUND_TAB)
                && validScopes.contains(G1_SCOPE_AUTO_SUBMIT);
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        BridgeStatus snapshot;
        synchronized (stateLock) {
            if (activeSession != null && activeSession.isExpired(now)) {
                expiredGeneration = activeSession.workspaceGeneration;
                revokeSessionLocked();
            }
            boolean paired = activeSession != null;
            snapshot = new BridgeStatus(
                    enabled,
                    paired,
                    paired ? activeSession.extensionId : null,
                    paired ? OffsetDateTime.ofInstant(activeSession.expiresAt, ZoneOffset.UTC) : null,
                    paired ? OffsetDateTime.ofInstant(activeSession.idleExpiresAt(), ZoneOffset.UTC) : null,
                    instanceId,
                    allowedExtensionIds,
                    pendingPairing != null && now.isBefore(pendingPairing.expiresAt()) ? pendingPairing.id() : null,
                    verdictObserve,
                    autoSubmit,
                    backgroundTab,
                    autoPairBlockedByManualRevoke);
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        }
        return snapshot;
    }

    void revoke(UUID workspaceGeneration) {
        try {
            db.replace(workspaceGeneration, () -> {
                synchronized (stateLock) {
                    revocationEpoch++;
                    autoPairBlockedByManualRevoke = true;
                    pendingPairing = null;
                    pendingProfileChallenge = null;
                    boundProfile = null;
                    revokeSessionLocked();
                }
                isolateSessionBridgeIntentsInTx(workspaceGeneration);
                return null;
            });
            controlNotifier.notifySessionRevoked("manual_revoke");
            clearProfileBinding();
            persistManualRevokeState(workspaceGeneration, true);
        } catch (RuntimeException ex) {
            if (!(ex instanceof Api)) {
                synchronized (stateLock) {
                    revocationEpoch++;
                    autoPairBlockedByManualRevoke = true;
                    pendingPairing = null;
                    pendingProfileChallenge = null;
                    boundProfile = null;
                    revokeSessionLocked();
                }
                controlNotifier.notifySessionRevoked("manual_revoke");
                clearProfileBinding();
                persistManualRevokeState(workspaceGeneration, false);
            }
            throw ex;
        }
    }

    void revokeIfCurrentAndIsolate(UUID pairId, UUID workspaceGeneration) {
        boolean[] revokedRef = new boolean[1];
        try {
            db.replace(workspaceGeneration, () -> {
                boolean revoked;
                synchronized (stateLock) {
                    revoked = activeSession != null && activeSession.pairId.equals(pairId);
                    if (revoked) {
                        revocationEpoch++;
                        autoPairBlockedByManualRevoke = true;
                        pendingProfileChallenge = null;
                        boundProfile = null;
                        revokeSessionLocked();
                    }
                }
                revokedRef[0] = revoked;
                if (revoked) {
                    isolateSessionBridgeIntentsInTx(workspaceGeneration);
                }
                return null;
            });
            if (revokedRef[0]) {
                controlNotifier.notifySessionRevoked("extension_unlink");
                clearProfileBinding();
                persistManualRevokeState(workspaceGeneration, true);
            }
        } catch (RuntimeException ex) {
            boolean revokedInCatch = false;
            if (!(ex instanceof Api)) {
                synchronized (stateLock) {
                    if (activeSession != null && activeSession.pairId.equals(pairId)) {
                        revocationEpoch++;
                        autoPairBlockedByManualRevoke = true;
                        pendingProfileChallenge = null;
                        boundProfile = null;
                        revokeSessionLocked();
                        revokedInCatch = true;
                    }
                }
                if (revokedInCatch) {
                    controlNotifier.notifySessionRevoked("extension_unlink");
                    clearProfileBinding();
                    persistManualRevokeState(workspaceGeneration, false);
                }
            }
            throw ex;
        }
    }

    void revokeIfCurrent(UUID pairId) {
        synchronized (stateLock) {
            if (activeSession != null && activeSession.pairId.equals(pairId)) {
                revocationEpoch++;
                revokeSessionLocked();
            }
        }
    }

    @Override
    public java.util.Optional<UUID> activePairId(UUID workspaceGeneration) {
        if (!isEnabled() || workspaceGeneration == null) {
            return java.util.Optional.empty();
        }
        BridgeSession observedSession;
        long observedRevocation;
        synchronized (stateLock) {
            observedSession = activeSession;
            observedRevocation = revocationEpoch;
        }
        if (observedSession == null) {
            return java.util.Optional.empty();
        }
        // F4: leer judge_profile.epoch fuera de stateLock (orden global BD -> stateLock)
        // y validar la referencia de sesión para evitar TOCTOU contra una nueva sesión S2.
        long currentJudgeEpoch = currentEpoch();
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        UUID staleEpochGeneration = null;
        java.util.Optional<UUID> result = java.util.Optional.empty();
        synchronized (stateLock) {
            if (activeSession == null || activeSession != observedSession || revocationEpoch != observedRevocation) {
                return java.util.Optional.empty();
            }
            if (activeSession.isExpired(now)) {
                expiredGeneration = activeSession.workspaceGeneration;
                revokeSessionLocked();
            } else if (!Objects.equals(activeSession.workspaceGeneration, workspaceGeneration)) {
                return java.util.Optional.empty();
            } else if (activeSession.judgeEpoch != currentJudgeEpoch) {
                staleEpochGeneration = activeSession.workspaceGeneration;
                revokeSessionLocked();
            } else {
                result = java.util.Optional.of(activeSession.pairId);
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        } else if (staleEpochGeneration != null) {
            scheduleOrRunIsolation(staleEpochGeneration);
            controlNotifier.notifySessionRevoked("judge_epoch_changed");
        }
        return result;
    }

    @Override
    public boolean bindPreparedIntent(UUID pairId, UUID intentId) {
        if (!isEnabled() || pairId == null || intentId == null) {
            return false;
        }
        BridgeSession observedSession;
        long observedRevocation;
        synchronized (stateLock) {
            observedSession = activeSession;
            observedRevocation = revocationEpoch;
        }
        if (observedSession == null || !observedSession.pairId.equals(pairId)) {
            return false;
        }
        long currentJudgeEpoch = currentEpoch();
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        UUID staleEpochGeneration = null;
        boolean bound = false;
        synchronized (stateLock) {
            if (activeSession == null || activeSession != observedSession
                    || revocationEpoch != observedRevocation || !activeSession.pairId.equals(pairId)) {
                return false;
            }
            boolean expired = activeSession.isExpired(now);
            if (expired || activeSession.judgeEpoch != currentJudgeEpoch) {
                if (expired) {
                    expiredGeneration = activeSession.workspaceGeneration;
                } else {
                    staleEpochGeneration = activeSession.workspaceGeneration;
                }
                revokeSessionLocked();
            } else {
                activeSession.ownedIntentIds.add(intentId);
                bound = true;
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        } else if (staleEpochGeneration != null) {
            scheduleOrRunIsolation(staleEpochGeneration);
            controlNotifier.notifySessionRevoked("judge_epoch_changed");
        }
        return bound;
    }

    @Override
    public boolean isSessionActive(UUID pairId, UUID workspaceGeneration) {
        if (!isEnabled() || pairId == null || workspaceGeneration == null) {
            return false;
        }
        BridgeSession observedSession;
        long observedRevocation;
        synchronized (stateLock) {
            observedSession = activeSession;
            observedRevocation = revocationEpoch;
        }
        if (observedSession == null || !observedSession.pairId.equals(pairId)) {
            return false;
        }
        long currentJudgeEpoch = currentEpoch();
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        UUID staleEpochGeneration = null;
        boolean active = false;
        synchronized (stateLock) {
            if (activeSession == null || activeSession != observedSession
                    || revocationEpoch != observedRevocation || !activeSession.pairId.equals(pairId)) {
                return false;
            }
            boolean expired = activeSession.isExpired(now);
            if (expired || activeSession.judgeEpoch != currentJudgeEpoch) {
                if (expired) {
                    expiredGeneration = activeSession.workspaceGeneration;
                } else {
                    staleEpochGeneration = activeSession.workspaceGeneration;
                }
                revokeSessionLocked();
            } else {
                active = Objects.equals(activeSession.workspaceGeneration, workspaceGeneration);
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        } else if (staleEpochGeneration != null) {
            scheduleOrRunIsolation(staleEpochGeneration);
            controlNotifier.notifySessionRevoked("judge_epoch_changed");
        }
        return active;
    }

    @Override
    public boolean isIntentOwnedBySession(UUID pairId, UUID intentId) {
        if (!isEnabled() || pairId == null || intentId == null) {
            return false;
        }
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        boolean owned = false;
        synchronized (stateLock) {
            if (activeSession == null || !activeSession.pairId.equals(pairId)) {
                return false;
            }
            if (activeSession.isExpired(now)) {
                expiredGeneration = activeSession.workspaceGeneration;
                revokeSessionLocked();
            } else {
                owned = activeSession.ownedIntentIds.contains(intentId);
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        }
        return owned;
    }

    @Override
    public Set<UUID> ownedIntentIds(UUID pairId) {
        if (!isEnabled() || pairId == null) {
            return Set.of();
        }
        Instant now = clock.instant();
        UUID expiredGeneration = null;
        Set<UUID> copy = Set.of();
        synchronized (stateLock) {
            if (activeSession == null || !activeSession.pairId.equals(pairId)) {
                return Set.of();
            }
            if (activeSession.isExpired(now)) {
                expiredGeneration = activeSession.workspaceGeneration;
                revokeSessionLocked();
            } else {
                copy = Set.copyOf(activeSession.ownedIntentIds);
            }
        }
        if (expiredGeneration != null) {
            handleSessionExpired(expiredGeneration);
        }
        return copy;
    }

    private void isolateSessionBridgeIntentsInTx(UUID generation) {
        // Debe invocarse siempre dentro de workspace FOR UPDATE y fuera de stateLock.
        db.sql.update("""
                UPDATE judge_intent
                SET state = 'CANCELED',
                    close_reason = 'bridge_session_ended',
                    lease_owner = NULL,
                    lease_until = NULL,
                    next_poll_at = NULL,
                    version = version + 1,
                    updated_at = statement_timestamp()
                WHERE generation = ? AND channel = 'BRIDGE' AND state = 'PREPARED'
                """, generation);
        db.sql.update("""
                UPDATE judge_intent
                SET state = 'RECONCILE',
                    remote_error_code = 'bridge_session_ended',
                    remote_error_message = 'La sesión del puente finalizó antes de observar el envío; concilia o confirma manualmente si llegaste a enviarlo.',
                    lease_owner = NULL,
                    lease_until = NULL,
                    next_poll_at = NULL,
                    version = version + 1,
                    updated_at = statement_timestamp()
                WHERE generation = ? AND channel = 'BRIDGE' AND state = 'CLAIMED'
                """, generation);
    }

    private static Integer currentProcessUid() {
        try {
            // /proc/self es un enlace simbólico gestionado por el kernel hacia /proc/<pid>; debe seguirse.
            Object uid = Files.getAttribute(Path.of("/proc/self"), "unix:uid");
            if (uid instanceof Number n) return n.intValue();
        } catch (IOException | UnsupportedOperationException | IllegalArgumentException ignored) {
            // Entornos sin procfs o no POSIX.
        }
        return null;
    }

    private static boolean hasSafeOwnerAndPrivatePerms(Path path, boolean isDir) {
        try {
            PosixFileAttributes attrs = Files.readAttributes(path, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (isDir ? !attrs.isDirectory() : !attrs.isRegularFile()) {
                return false;
            }
            Set<PosixFilePermission> perms = attrs.permissions();
            if (perms.contains(PosixFilePermission.GROUP_READ)
                    || perms.contains(PosixFilePermission.GROUP_WRITE)
                    || perms.contains(PosixFilePermission.GROUP_EXECUTE)
                    || perms.contains(PosixFilePermission.OTHERS_READ)
                    || perms.contains(PosixFilePermission.OTHERS_WRITE)
                    || perms.contains(PosixFilePermission.OTHERS_EXECUTE)) {
                return false;
            }
            Integer selfUid = currentProcessUid();
            if (selfUid != null) {
                Object uid = Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS);
                if (uid instanceof Number n && n.intValue() != selfUid) {
                    return false;
                }
            }
            if (!isDir) {
                Object nlink = Files.getAttribute(path, "unix:nlink", LinkOption.NOFOLLOW_LINKS);
                if (nlink instanceof Number n && n.intValue() != 1) {
                    return false;
                }
            }
            return true;
        } catch (UnsupportedOperationException ignored) {
            return true;
        } catch (IOException | IllegalArgumentException ex) {
            return false;
        }
    }


    private static UUID parseProfileId(String raw) {
        if (raw == null || raw.length() != 36) return null;
        try {
            UUID id = UUID.fromString(raw);
            return id.version() == 4 && id.variant() == 2 && id.toString().equals(raw) ? id : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static byte[] decodeBase64UrlExact(String raw, int expectedBytes) {
        if (raw == null || !raw.matches("[A-Za-z0-9_-]+")) return null;
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(raw);
            return decoded.length == expectedBytes ? decoded : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String profileEnrollMessage(String extensionId, int port, UUID profileId,
                                               String code, String publicKey) {
        return String.join("\n", "algora-profile-v1", "enroll", extensionId, String.valueOf(port),
                profileId.toString(), code, publicKey);
    }

    private static String profileRenewMessage(String extensionId, int port, UUID profileId,
                                              String challenge, String publicKey) {
        return String.join("\n", "algora-profile-v1", "renew", extensionId, String.valueOf(port),
                profileId.toString(), challenge, publicKey);
    }

    private static boolean verifyProfileSignature(byte[] rawPublicKey32, byte[] signature64, String message) {
        try {
            byte[] spki = new byte[ED25519_SPKI_PREFIX.length + rawPublicKey32.length];
            System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.length);
            System.arraycopy(rawPublicKey32, 0, spki, ED25519_SPKI_PREFIX.length, rawPublicKey32.length);
            PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(message.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(signature64);
        } catch (Exception ex) {
            return false;
        }
    }

    private ProfileBinding loadProfileBinding() {
        if (desktopConfigDir == null) return null;
        Path stateFile = desktopConfigDir.resolve(BRIDGE_PROFILE_FILE_NAME);
        try {
            if (!Files.exists(desktopConfigDir, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            if (Files.isSymbolicLink(desktopConfigDir) || !hasSafeOwnerAndPrivatePerms(desktopConfigDir, true)) {
                LOG.warn("Directorio de configuración inseguro o symlink; vinculación de perfil no cargada");
                return null;
            }
            if (!Files.exists(stateFile, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            if (Files.isSymbolicLink(stateFile) || !hasSafeOwnerAndPrivatePerms(stateFile, false)) {
                LOG.warn("{} no es un archivo regular privado seguro; vinculación de perfil ignorada", BRIDGE_PROFILE_FILE_NAME);
                return null;
            }
            byte[] bytes;
            try (FileChannel ch = FileChannel.open(stateFile, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                if (ch.size() <= 0 || ch.size() > BRIDGE_PROFILE_MAX_BYTES) return null;
                ByteBuffer buf = ByteBuffer.allocate(BRIDGE_PROFILE_MAX_BYTES + 1);
                while (buf.hasRemaining()) {
                    int n = ch.read(buf);
                    if (n < 0) break;
                }
                if (buf.position() > BRIDGE_PROFILE_MAX_BYTES) return null;
                bytes = new byte[buf.position()];
                buf.flip();
                buf.get(bytes);
            }
            JsonNode node = g1Json.readTree(new String(bytes, StandardCharsets.UTF_8));
            if (node == null || !node.isObject() || node.size() != 7
                    || !node.path("version").isInt() || node.path("version").asInt() != 1) {
                return null;
            }
            UUID profileId = parseProfileId(node.path("profileId").asText(null));
            String extensionId = node.path("extensionId").asText(null);
            byte[] publicKey = decodeBase64UrlExact(node.path("publicKey").asText(null), PROFILE_KEY_BYTES);
            UUID generation = null;
            try {
                generation = UUID.fromString(node.path("workspaceGeneration").asText(""));
            } catch (IllegalArgumentException ignored) {
                return null;
            }
            if (profileId == null || extensionId == null
                    || !EXTENSION_ID_PATTERN.matcher(extensionId).matches()
                    || publicKey == null
                    || !BASE64URL.encodeToString(publicKey).equals(node.path("publicKey").asText(null))
                    || !node.path("judgeEpoch").isIntegralNumber()
                    || node.path("judgeEpoch").asLong() < 0
                    || !node.path("updatedAt").isTextual()) {
                return null;
            }
            return new ProfileBinding(profileId, extensionId, publicKey, generation,
                    node.path("judgeEpoch").asLong());
        } catch (IOException | RuntimeException ex) {
            LOG.warn("No se pudo leer {}; vinculación de perfil no cargada", BRIDGE_PROFILE_FILE_NAME);
            return null;
        }
    }

    private static boolean sameProfileBinding(ProfileBinding a, ProfileBinding b) {
        if (a == null || b == null) return false;
        return a.profileId().equals(b.profileId())
                && a.extensionId().equals(b.extensionId())
                && Arrays.equals(a.publicKey(), b.publicKey())
                && a.workspaceGeneration().equals(b.workspaceGeneration())
                && a.judgeEpoch() == b.judgeEpoch();
    }

    private void persistProfileBinding(ProfileBinding binding) {
        if (desktopConfigDir == null) {
            // Sin directorio Desktop (modo puerto de pruebas): la vinculación vive solo en memoria
            // y se pierde al reiniciar el proceso, lo que exige un nuevo emparejamiento manual.
            return;
        }
        synchronized (persistenceLock) {
            synchronized (stateLock) {
                if (!sameProfileBinding(boundProfile, binding)) {
                    throw new Api(409, "espacio_cambiado",
                            "La vinculación de perfil cambió durante la persistencia.");
                }
            }
            Path stateFile = desktopConfigDir.resolve(BRIDGE_PROFILE_FILE_NAME);
            Path tmp = desktopConfigDir.resolve(BRIDGE_PROFILE_FILE_NAME + ".tmp-" + UUID.randomUUID());
            try {
                if (Files.isSymbolicLink(desktopConfigDir)) {
                    throw new IOException("config-dir symlink");
                }
                Files.createDirectories(desktopConfigDir);
                try {
                    Files.setPosixFilePermissions(desktopConfigDir, java.util.EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE));
                } catch (UnsupportedOperationException ignored) {
                    // Sistemas no POSIX.
                }
                if (Files.exists(stateFile, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(stateFile)) {
                    throw new IOException("profile file symlink");
                }
                var node = g1Json.createObjectNode()
                        .put("version", 1)
                        .put("profileId", binding.profileId().toString())
                        .put("extensionId", binding.extensionId())
                        .put("publicKey", BASE64URL.encodeToString(binding.publicKey()))
                        .put("workspaceGeneration", binding.workspaceGeneration().toString())
                        .put("judgeEpoch", binding.judgeEpoch())
                        .put("updatedAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).toString());
                byte[] encoded = g1Json.writeValueAsBytes(node);
                try {
                    Files.createFile(tmp, PosixFilePermissions.asFileAttribute(BRIDGE_STATE_PERMS));
                } catch (UnsupportedOperationException ex) {
                    Files.createFile(tmp);
                }
                Files.write(tmp, encoded, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                try {
                    Files.setPosixFilePermissions(tmp, BRIDGE_STATE_PERMS);
                } catch (UnsupportedOperationException ignored) {
                    // Sistemas no POSIX.
                }
                try {
                    Files.move(tmp, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
                }
                try {
                    Files.setPosixFilePermissions(stateFile, BRIDGE_STATE_PERMS);
                } catch (IOException | UnsupportedOperationException ignored) {
                    // El movimiento atómico ya publicó el archivo; el chmod es endurecimiento.
                }
            } catch (IOException | RuntimeException ex) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best effort.
                }
                LOG.warn("No se pudo persistir {}", BRIDGE_PROFILE_FILE_NAME);
                throw new Api(500, "persistencia_revocacion",
                        "No se pudo persistir la vinculación de perfil del puente.");
            }
        }
    }

    private void clearProfileBinding() {
        synchronized (stateLock) {
            boundProfile = null;
            pendingProfileChallenge = null;
        }
        if (desktopConfigDir == null) return;
        synchronized (persistenceLock) {
            synchronized (stateLock) {
                if (boundProfile != null) {
                    return;
                }
            }
            Path stateFile = desktopConfigDir.resolve(BRIDGE_PROFILE_FILE_NAME);
            try {
                if (!Files.isSymbolicLink(stateFile)) {
                    Files.deleteIfExists(stateFile);
                }
            } catch (IOException | RuntimeException ex) {
                // La revocación manual persistida (bridge-state.json) sigue bloqueando la renovación.
                LOG.warn("No se pudo retirar {}", BRIDGE_PROFILE_FILE_NAME);
            }
        }
    }

    private boolean loadPersistentManualRevoke() {
        if (desktopConfigDir == null) return false;
        Path stateFile = desktopConfigDir.resolve(BRIDGE_STATE_FILE_NAME);
        try {
            if (!Files.exists(desktopConfigDir, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            if (Files.isSymbolicLink(desktopConfigDir) || !hasSafeOwnerAndPrivatePerms(desktopConfigDir, true)) {
                LOG.warn("Directorio de configuración inseguro o symlink; auto-pair bloqueado fail-closed");
                return true;
            }
            if (!Files.exists(stateFile, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            if (Files.isSymbolicLink(stateFile) || !hasSafeOwnerAndPrivatePerms(stateFile, false)) {
                LOG.warn("{} no es un archivo regular privado seguro; auto-pair bloqueado fail-closed", BRIDGE_STATE_FILE_NAME);
                return true;
            }
            byte[] bytes;
            try (FileChannel ch = FileChannel.open(stateFile, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                long size = ch.size();
                if (size <= 0 || size > BRIDGE_STATE_MAX_BYTES) {
                    return true;
                }
                ByteBuffer buf = ByteBuffer.allocate(BRIDGE_STATE_MAX_BYTES + 1);
                while (buf.hasRemaining()) {
                    int n = ch.read(buf);
                    if (n < 0) break;
                }
                if (buf.position() > BRIDGE_STATE_MAX_BYTES) return true;
                bytes = new byte[buf.position()];
                buf.flip();
                buf.get(bytes);
            }
            JsonNode node = g1Json.readTree(new String(bytes, StandardCharsets.UTF_8));
            if (node == null || !node.isObject() || !node.has("manuallyRevoked")
                    || !node.get("manuallyRevoked").isBoolean()) {
                return true;
            }
            return node.get("manuallyRevoked").asBoolean();
        } catch (IOException | RuntimeException ex) {
            LOG.warn("No se pudo leer {} ({}); auto-pair bloqueado fail-closed",
                    BRIDGE_STATE_FILE_NAME, ex.getClass().getSimpleName());
            return true;
        }
    }

    /**
     * Persiste el estado autoritativo actual de `autoPairBlockedByManualRevoke` bajo
     * `persistenceLock` para impedir que una llamada previa atrasada sobrescriba una revocación posterior.
     */
    private void persistManualRevokeState(UUID workspaceGeneration, boolean failClosed) {
        if (desktopConfigDir == null) return;
        synchronized (persistenceLock) {
            boolean manuallyRevoked;
            synchronized (stateLock) {
                manuallyRevoked = autoPairBlockedByManualRevoke;
            }
            Path stateFile = desktopConfigDir.resolve(BRIDGE_STATE_FILE_NAME);
            Path tmp = desktopConfigDir.resolve(BRIDGE_STATE_FILE_NAME + ".tmp-" + UUID.randomUUID());
            try {
                if (Files.isSymbolicLink(desktopConfigDir)) {
                    LOG.warn("No se persistió {} porque config-dir es symlink", BRIDGE_STATE_FILE_NAME);
                    if (failClosed) {
                        throw new Api(500, "persistencia_revocacion",
                                "No se pudo persistir el estado de revocación del puente.");
                    }
                    return;
                }
                Files.createDirectories(desktopConfigDir);
                try {
                    Files.setPosixFilePermissions(desktopConfigDir, java.util.EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE));
                } catch (UnsupportedOperationException ignored) {
                    // Sistemas no POSIX.
                }
                if (Files.exists(stateFile, LinkOption.NOFOLLOW_LINKS) && Files.isSymbolicLink(stateFile)) {
                    LOG.warn("No se sobrescribió {} porque es symlink", BRIDGE_STATE_FILE_NAME);
                    if (failClosed) {
                        throw new Api(500, "persistencia_revocacion",
                                "No se pudo persistir el estado de revocación del puente.");
                    }
                    return;
                }
                var node = g1Json.createObjectNode()
                        .put("manuallyRevoked", manuallyRevoked)
                        .put("updatedAt", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).toString());
                if (workspaceGeneration != null) {
                    node.put("workspaceGeneration", workspaceGeneration.toString());
                } else {
                    node.putNull("workspaceGeneration");
                }
                byte[] encoded = g1Json.writeValueAsBytes(node);
                try {
                    Files.createFile(tmp, PosixFilePermissions.asFileAttribute(BRIDGE_STATE_PERMS));
                } catch (UnsupportedOperationException ex) {
                    Files.createFile(tmp);
                }
                Files.write(tmp, encoded, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
                try {
                    Files.setPosixFilePermissions(tmp, BRIDGE_STATE_PERMS);
                } catch (UnsupportedOperationException ignored) {
                    // Sistemas no POSIX.
                }
                try {
                    Files.move(tmp, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException ex) {
                    Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
                }
                try {
                    Files.setPosixFilePermissions(stateFile, BRIDGE_STATE_PERMS);
                } catch (UnsupportedOperationException ignored) {
                    // Sistemas no POSIX.
                }
            } catch (IOException | RuntimeException ex) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best effort.
                }
                LOG.warn("No se pudo persistir {} ({})", BRIDGE_STATE_FILE_NAME, ex.getClass().getSimpleName());
                if (failClosed) {
                    throw (ex instanceof Api api)
                            ? api
                            : new Api(500, "persistencia_revocacion",
                                    "No se pudo persistir el estado de revocación del puente.");
                }
            }
        }
    }

    @Override
    public void onWorkspaceReplaced(UUID previousGeneration) {
        boolean hadActive;
        boolean profileCleared = false;
        synchronized (stateLock) {
            revocationEpoch++;
            if (pendingPairing != null
                    && (previousGeneration == null || previousGeneration.equals(pendingPairing.workspaceGeneration()))) {
                pendingPairing = null;
            }
            hadActive = activeSession != null
                    && (previousGeneration == null || previousGeneration.equals(activeSession.workspaceGeneration));
            if (previousGeneration == null || boundProfile == null
                    || previousGeneration.equals(boundProfile.workspaceGeneration())) {
                boundProfile = null;
                pendingProfileChallenge = null;
                profileCleared = true;
            }
            if (hadActive) {
                revokeSessionLocked();
            }
        }
        if (profileCleared) {
            clearProfileBinding();
        }
        if (hadActive) {
            controlNotifier.notifySessionRevoked("workspace_replaced");
        }
    }

    private void revokeSessionLocked() {
        if (activeSession != null) {
            activeSession.usedNonces.clear();
            activeSession.ownedIntentIds.clear();
            activeSession = null;
        }
    }

    private void requireEnabled() {
        if (!isEnabled()) {
            throw new Api(403, "puente_desactivado",
                    "El puente local de extensión está desactivado hasta autorización (G1).");
        }
    }

    private Api authFailure() {
        if (!unauthBucket.tryAcquire()) {
            return new Api(429, "demasiadas_solicitudes", "Demasiados intentos no autorizados. Espera un minuto.");
        }
        return unauthorized();
    }

    private static Api unauthorized() {
        return new Api(401, "no_autorizado", "Emparejamiento o token del puente no válido.");
    }

    private UUID currentGeneration() {
        return db.sql.queryForObject("SELECT generation FROM workspace", UUID.class);
    }

    private long currentEpoch() {
        Long epoch = db.one("SELECT epoch FROM judge_profile WHERE id = 1", (r, n) -> r.getLong(1));
        return epoch == null ? 0L : epoch;
    }

    private static String parseBearerToken(String header) {
        if (header == null || !header.startsWith("Bearer ")) return null;
        String token = header.substring(7);
        if (token.isEmpty() || token.length() > 128) return null;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c <= ' ' || c >= 0x7f) return null;
        }
        return token;
    }

    private static String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return BASE64URL.encodeToString(bytes);
    }

    private static byte[] sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
