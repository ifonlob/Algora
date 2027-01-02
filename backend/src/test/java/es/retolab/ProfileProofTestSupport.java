package es.retolab;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;

/** Apoyo de pruebas para la vinculación por perfil (Ed25519, sin claves en el repo). */
final class ProfileProofTestSupport {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Map<JudgeBridgeSecurity, State> STATES = new IdentityHashMap<>();

    record State(UUID profileId, KeyPair keys) {}

    private ProfileProofTestSupport() {}

    static State stateFor(JudgeBridgeSecurity security) {
        return STATES.get(security);
    }

    static JudgeBridgeSecurity.SessionIssued enroll(JudgeBridgeSecurity security, UUID generation,
                                                    String extensionId, int port) {
        try {
            KeyPair keys = newPair();
            UUID profileId = UUID.randomUUID();
            String code = security.startPairing(generation, extensionId).code();
            String publicKey = B64.encodeToString(rawPublic(keys));
            String message = String.join("\n", "algora-profile-v1", "enroll", extensionId,
                    String.valueOf(port), profileId.toString(), code, publicKey);
            var issued = security.completePairing(code, extensionId, port,
                    profileId.toString(), publicKey, sign(keys, message));
            STATES.put(security, new State(profileId, keys));
            return issued;
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    static JudgeBridgeSecurity.SessionIssued renew(JudgeBridgeSecurity security, State state,
                                                   String extensionId, int port) {
        try {
            var challenge = security.issueProfileChallenge(state.profileId().toString(), extensionId, port);
            KeyPair rotated = newPair();
            String publicKey = B64.encodeToString(rawPublic(rotated));
            String message = String.join("\n", "algora-profile-v1", "renew", extensionId,
                    String.valueOf(port), state.profileId().toString(), challenge.challenge(), publicKey);
            var issued = security.autoPairWithProof(extensionId, port, state.profileId().toString(),
                    challenge.challenge(), publicKey, sign(state.keys(), message));
            STATES.put(security, new State(state.profileId(), rotated));
            return issued;
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    static JudgeBridgeSecurity.SessionIssued autoPair(JudgeBridgeSecurity security, UUID generation,
                                                      String extensionId, int port) {
        State state = STATES.get(security);
        return state == null ? enroll(security, generation, extensionId, port)
                : renew(security, state, extensionId, port);
    }

    static State freshState() {
        try {
            return new State(UUID.randomUUID(), newPair());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    static String publicKeyOf(KeyPair keys) {
        return B64.encodeToString(rawPublic(keys));
    }

    static String signMessage(KeyPair keys, String message) {
        try {
            return sign(keys, message);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static KeyPair newPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        return generator.generateKeyPair();
    }

    private static byte[] rawPublic(KeyPair keys) {
        byte[] spki = keys.getPublic().getEncoded();
        byte[] raw = new byte[32];
        System.arraycopy(spki, spki.length - 32, raw, 0, 32);
        return raw;
    }

    private static String sign(KeyPair keys, String message) throws Exception {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update(message.getBytes(StandardCharsets.UTF_8));
        return B64.encodeToString(signer.sign());
    }
}
