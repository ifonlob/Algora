package es.retolab;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Verificador puro y offline (sin red) de recibos de titularidad JWS compactos firmados con Ed25519.
 * <p>
 * Diseñado para validar recibos efímeros emitidos por el operador de ¡Acepta el reto! antes de
 * habilitar cualquier consulta {@code GET /ws/submission/{id}}. Ante cualquier error de formato,
 * archivo ausente, corrupción, firma inválida, expiración o clave revocada, actúa fail-closed.
 */
final class JudgeReceiptVerifier {
    static final String EXPECTED_AUDIENCE = "algora-judge-ownership";
    static final String EXPECTED_TYPE = "algora-judge-receipt+jwt";
    static final int MAX_TOKEN_BYTES = 4096;
    static final int MAX_KEYSET_BYTES = 65536;
    static final Duration MAX_RECEIPT_TTL = Duration.ofMinutes(5);
    static final Duration MAX_FUTURE_SKEW = Duration.ofSeconds(30);

    private static final Pattern B64URL_SEGMENT = Pattern.compile("^[A-Za-z0-9_-]+$");
    private static final Pattern KID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final Pattern JTI_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{8,128}$");
    private static final Pattern CANONICAL_ID = Pattern.compile("^[1-9][0-9]{0,15}$");
    private static final Set<String> ALLOWED_LANGUAGES = Set.of("JAVA", "C", "CPP");
    private static final Set<String> ALLOWED_HEADER_KEYS = Set.of("alg", "kid", "typ");
    private static final byte[] ED25519_SPKI_PREFIX = new byte[] {
        0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };
    private static final Base64.Decoder B64URL = Base64.getUrlDecoder();
    private static final Base64.Encoder B64URL_ENC = Base64.getUrlEncoder().withoutPadding();

    record VerifiedReceipt(
            String kid,
            String jti,
            String issuer,
            String accountId,
            String remoteId,
            int problemId,
            Language language,
            Instant issuedAt,
            Instant expiresAt) {
        @Override
        public String toString() {
            return "VerifiedReceipt[kid=" + kid + ", problemId=" + problemId + ", language=" + language
                    + ", jti=<REDACTED>, accountId=<REDACTED>, remoteId=<REDACTED>]";
        }
    }

    private record KeyEntry(PublicKey publicKey, boolean active) {}

    private record LoadedKeyset(String issuer, String audience, Map<String, KeyEntry> keys, boolean hasActiveKey) {}

    private final ObjectMapper json;
    private final Path keysetFile;
    private final Clock clock;

    private final Object cacheLock = new Object();
    private byte[] cachedSha256;
    private LoadedKeyset cachedKeyset;

    JudgeReceiptVerifier(ObjectMapper json, Path keysetFile, Clock clock) {
        this.json = Objects.requireNonNull(json, "json");
        this.keysetFile = keysetFile;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    boolean isConfigured() {
        LoadedKeyset keyset = keysetFile == null ? null : loadKeyset();
        return keyset != null && keyset.hasActiveKey();
    }

    boolean isKeyActive(String kid) {
        if (kid == null || !KID_PATTERN.matcher(kid).matches()) {
            return false;
        }
        LoadedKeyset keyset = loadKeyset();
        if (keyset == null) {
            return false;
        }
        KeyEntry entry = keyset.keys().get(kid);
        return entry != null && entry.active();
    }

    VerifiedReceipt verify(String compactJws) {
        if (compactJws == null || compactJws.isEmpty()
                || compactJws.getBytes(StandardCharsets.UTF_8).length > MAX_TOKEN_BYTES) {
            throw new Api(400, "recibo_invalido", "El recibo de titularidad no tiene un tamaño válido.");
        }
        LoadedKeyset keyset = loadKeyset();
        if (keyset == null) {
            throw new Api(403, "recibos_desactivados",
                    "No hay un conjunto válido de claves públicas del operador configurado.");
        }

        String[] parts = compactJws.split("\\.", -1);
        if (parts.length != 3) {
            throw new Api(400, "recibo_invalido", "El recibo de titularidad no tiene formato JWS compacto.");
        }
        String headerB64 = parts[0];
        String payloadB64 = parts[1];
        String sigB64 = parts[2];
        if (!B64URL_SEGMENT.matcher(headerB64).matches()
                || !B64URL_SEGMENT.matcher(payloadB64).matches()
                || !B64URL_SEGMENT.matcher(sigB64).matches()) {
            throw new Api(400, "recibo_invalido", "El recibo de titularidad contiene caracteres no válidos.");
        }

        byte[] headerBytes = decodeB64Url(headerB64, "cabecera");
        byte[] payloadBytes = decodeB64Url(payloadB64, "carga");
        byte[] sigBytes = decodeB64Url(sigB64, "firma");
        if (sigBytes.length != 64) {
            throw new Api(400, "recibo_firma_invalida", "La firma Ed25519 del recibo no es válida.");
        }

        JsonNode header = parseStrictObject(headerBytes, "cabecera");
        Iterator<String> headerFields = header.fieldNames();
        while (headerFields.hasNext()) {
            String fieldName = headerFields.next();
            if (!ALLOWED_HEADER_KEYS.contains(fieldName)) {
                throw new Api(400, "recibo_invalido",
                        "La cabecera del recibo contiene un campo no admitido.");
            }
        }
        String alg = textOrNull(header, "alg");
        if (!"EdDSA".equals(alg)) {
            throw new Api(400, "recibo_algoritmo_invalido",
                    "Solo se admite el algoritmo EdDSA (Ed25519) para recibos de titularidad.");
        }
        JsonNode typNode = header.get("typ");
        if (typNode != null && (!typNode.isTextual() || !EXPECTED_TYPE.equals(typNode.textValue()))) {
            throw new Api(400, "recibo_invalido", "El tipo de recibo de titularidad no es válido.");
        }
        String kid = textOrNull(header, "kid");
        if (kid == null || !KID_PATTERN.matcher(kid).matches()) {
            throw new Api(400, "recibo_invalido", "Falta un identificador kid válido en el recibo.");
        }

        KeyEntry keyEntry = keyset.keys().get(kid);
        if (keyEntry == null) {
            throw new Api(403, "recibo_clave_desconocida",
                    "La clave pública indicada por el recibo no está reconocida.");
        }
        if (!keyEntry.active()) {
            throw new Api(403, "recibo_clave_revocada",
                    "La clave pública indicada por el recibo está revocada.");
        }

        byte[] signingInput = (headerB64 + "." + payloadB64).getBytes(StandardCharsets.US_ASCII);
        if (!verifyEd25519(keyEntry.publicKey(), signingInput, sigBytes)) {
            throw new Api(403, "recibo_firma_invalida",
                    "La firma criptográfica del recibo de titularidad no es válida.");
        }

        JsonNode claims = parseStrictObject(payloadBytes, "claims");
        String iss = textOrNull(claims, "iss");
        if (!keyset.issuer().equals(iss)) {
            throw new Api(403, "recibo_emisor_invalido", "El emisor del recibo no coincide con el configurado.");
        }
        String aud = textOrNull(claims, "aud");
        if (!EXPECTED_AUDIENCE.equals(aud) || !keyset.audience().equals(aud)) {
            throw new Api(403, "recibo_audiencia_invalida", "La audiencia del recibo no es válida.");
        }
        String sub = textOrNull(claims, "sub");
        if (sub == null || !CANONICAL_ID.matcher(sub).matches()) {
            throw new Api(400, "recibo_invalido", "El campo sub del recibo no es un ID de cuenta válido.");
        }
        String submissionId = textOrNull(claims, "submission_id");
        if (submissionId == null || !CANONICAL_ID.matcher(submissionId).matches()) {
            throw new Api(400, "recibo_invalido", "El campo submission_id del recibo no es válido.");
        }
        int problemId = parsePositiveInt(claims.get("problem_id"), "problem_id");
        String langRaw = textOrNull(claims, "language");
        if (langRaw == null || !ALLOWED_LANGUAGES.contains(langRaw)) {
            throw new Api(400, "recibo_invalido", "El lenguaje del recibo no está soportado.");
        }
        String jti = textOrNull(claims, "jti");
        if (jti == null || !JTI_PATTERN.matcher(jti).matches()) {
            throw new Api(400, "recibo_invalido", "El identificador anti-replay jti del recibo no es válido.");
        }

        long iatSec = parseEpochSeconds(claims.get("iat"), "iat");
        long expSec = parseEpochSeconds(claims.get("exp"), "exp");
        Instant issuedAt = Instant.ofEpochSecond(iatSec);
        Instant expiresAt = Instant.ofEpochSecond(expSec);
        Instant now = clock.instant();

        if (!expiresAt.isAfter(issuedAt)) {
            throw new Api(400, "recibo_invalido", "La ventana de validez del recibo no es válida.");
        }
        if (Duration.between(issuedAt, expiresAt).compareTo(MAX_RECEIPT_TTL) > 0) {
            throw new Api(400, "recibo_ttl_excesivo",
                    "La vigencia del recibo supera el máximo permitido de 5 minutos.");
        }
        if (issuedAt.isAfter(now.plus(MAX_FUTURE_SKEW))) {
            throw new Api(400, "recibo_invalido", "La fecha de emisión del recibo está demasiado adelantada.");
        }
        if (!now.isBefore(expiresAt)) {
            throw new Api(403, "recibo_expirado", "El recibo de titularidad ha caducado.");
        }

        return new VerifiedReceipt(kid, jti, iss, sub, submissionId, problemId,
                Language.valueOf(langRaw), issuedAt, expiresAt);
    }

    private LoadedKeyset loadKeyset() {
        if (keysetFile == null) {
            return null;
        }
        synchronized (cacheLock) {
            try {
                BasicFileAttributes attrs = Files.readAttributes(
                        keysetFile, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink() || !attrs.isRegularFile()) {
                    clearCacheLocked();
                    return null;
                }
                long size = attrs.size();
                if (size <= 0 || size > MAX_KEYSET_BYTES) {
                    clearCacheLocked();
                    return null;
                }
                byte[] raw;
                try (InputStream in = Files.newInputStream(keysetFile, LinkOption.NOFOLLOW_LINKS)) {
                    raw = in.readNBytes(MAX_KEYSET_BYTES + 1);
                }
                if (raw.length == 0 || raw.length > MAX_KEYSET_BYTES) {
                    clearCacheLocked();
                    return null;
                }
                byte[] sha256 = MessageDigest.getInstance("SHA-256").digest(raw);
                if (cachedKeyset != null && cachedSha256 != null && Arrays.equals(sha256, cachedSha256)) {
                    return cachedKeyset;
                }
                LoadedKeyset parsed = parseKeyset(raw);
                cachedSha256 = sha256;
                cachedKeyset = parsed;
                return parsed;
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                clearCacheLocked();
                return null;
            }
        }
    }

    private void clearCacheLocked() {
        cachedSha256 = null;
        cachedKeyset = null;
    }

    private LoadedKeyset parseKeyset(byte[] raw) {
        JsonNode root = parseStrictObject(raw, "claves");
        String issuer = textOrNull(root, "issuer");
        String audience = textOrNull(root, "audience");
        if (issuer == null || issuer.isBlank() || issuer.length() > 200 || !EXPECTED_AUDIENCE.equals(audience)) {
            throw new IllegalArgumentException("Keyset sin emisor o audiencia válida.");
        }
        JsonNode keysNode = root.get("keys");
        if (keysNode == null || !keysNode.isArray() || keysNode.isEmpty()) {
            throw new IllegalArgumentException("Keyset sin claves.");
        }
        Map<String, KeyEntry> keys = new HashMap<>();
        boolean hasActive = false;
        for (JsonNode item : keysNode) {
            if (!item.isObject()) {
                throw new IllegalArgumentException("Entrada de clave inválida.");
            }
            String kid = textOrNull(item, "kid");
            String pubB64 = textOrNull(item, "publicKeyBase64Url");
            String status = textOrNull(item, "status");
            if (kid == null || !KID_PATTERN.matcher(kid).matches() || keys.containsKey(kid)) {
                throw new IllegalArgumentException("kid inválido o duplicado en keyset.");
            }
            if (!"ACTIVE".equals(status) && !"REVOKED".equals(status)) {
                throw new IllegalArgumentException("Estado de clave inválido en keyset.");
            }
            if (pubB64 == null || !B64URL_SEGMENT.matcher(pubB64).matches()) {
                throw new IllegalArgumentException("Clave pública inválida en keyset.");
            }
            byte[] pubBytes = B64URL.decode(pubB64);
            if (!B64URL_ENC.encodeToString(pubBytes).equals(pubB64)) {
                throw new IllegalArgumentException("Clave pública Base64URL no canónica.");
            }
            PublicKey key = parseEd25519PublicKey(pubBytes);
            boolean active = "ACTIVE".equals(status);
            if (active) {
                hasActive = true;
            }
            keys.put(kid, new KeyEntry(key, active));
        }
        return new LoadedKeyset(issuer, audience, Map.copyOf(keys), hasActive);
    }

    private static PublicKey parseEd25519PublicKey(byte[] decoded) {
        byte[] spki;
        if (decoded.length == 32) {
            spki = new byte[ED25519_SPKI_PREFIX.length + 32];
            System.arraycopy(ED25519_SPKI_PREFIX, 0, spki, 0, ED25519_SPKI_PREFIX.length);
            System.arraycopy(decoded, 0, spki, ED25519_SPKI_PREFIX.length, 32);
        } else if (decoded.length == ED25519_SPKI_PREFIX.length + 32) {
            for (int i = 0; i < ED25519_SPKI_PREFIX.length; i++) {
                if (decoded[i] != ED25519_SPKI_PREFIX[i]) {
                    throw new IllegalArgumentException("Prefijo SPKI Ed25519 inválido.");
                }
            }
            spki = decoded;
        } else {
            throw new IllegalArgumentException("Longitud de clave pública Ed25519 inválida.");
        }
        try {
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(spki));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("No se pudo interpretar la clave pública Ed25519.", e);
        }
    }

    private static boolean verifyEd25519(PublicKey publicKey, byte[] signingInput, byte[] signatureBytes) {
        try {
            Signature sig = Signature.getInstance("Ed25519");
            sig.initVerify(publicKey);
            sig.update(signingInput);
            return sig.verify(signatureBytes);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private byte[] decodeB64Url(String segment, String label) {
        try {
            byte[] decoded = B64URL.decode(segment);
            if (!B64URL_ENC.encodeToString(decoded).equals(segment)) {
                throw new Api(400, "recibo_invalido", "La codificación Base64URL de " + label + " no es canónica.");
            }
            return decoded;
        } catch (IllegalArgumentException e) {
            throw new Api(400, "recibo_invalido", "No se pudo decodificar " + label + " del recibo.");
        }
    }

    private JsonNode parseStrictObject(byte[] bytes, String label) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw new Api(400, "recibo_invalido", "El contenido " + label + " del recibo no es UTF-8 válido.");
        }
        try {
            JsonNode node = json.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .readTree(text);
            if (node == null || !node.isObject()) {
                throw new Api(400, "recibo_invalido", "El contenido " + label + " del recibo no es un objeto JSON.");
            }
            return node;
        } catch (IOException e) {
            throw new Api(400, "recibo_invalido", "El contenido " + label + " del recibo no es JSON válido.");
        }
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.textValue() : null;
    }

    private static int parsePositiveInt(JsonNode node, String field) {
        if (node == null || !node.isIntegralNumber()) {
            throw new Api(400, "recibo_invalido", "El campo " + field + " del recibo debe ser entero.");
        }
        BigInteger value = node.bigIntegerValue();
        if (value.compareTo(BigInteger.ONE) < 0 || value.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0) {
            throw new Api(400, "recibo_invalido", "El campo " + field + " del recibo está fuera de rango.");
        }
        return value.intValueExact();
    }

    private static long parseEpochSeconds(JsonNode node, String field) {
        if (node == null || !node.isIntegralNumber()) {
            throw new Api(400, "recibo_invalido", "El campo temporal " + field + " del recibo debe ser entero.");
        }
        BigInteger value = node.bigIntegerValue();
        if (value.compareTo(BigInteger.valueOf(1_000_000_000L)) < 0
                || value.compareTo(BigInteger.valueOf(4_102_444_800L)) > 0) {
            throw new Api(400, "recibo_invalido", "El campo temporal " + field + " del recibo está fuera de rango.");
        }
        return value.longValueExact();
    }
}
