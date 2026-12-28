package es.retolab;

import java.util.UUID;

/**
 * Evidencia local independiente del perfil declarado, la URL, el popup y las copias.
 * La consulta no puede utilizar red. Devolver null si falta, caducó o se revocó la prueba.
 * No hay proveedor de producción hasta acordar una fuente admisible con el operador.
 */
interface JudgeOwnership {
    record Proof(UUID intentId, UUID generation, String judge, long profileEpoch, String accountId,
                 String remoteId, int problemId, Language language) {
        @Override
        public String toString() {
            return "Proof[intentId=" + intentId + ", judge=" + judge + ", problemId=" + problemId
                    + ", language=" + language + ", accountId=<REDACTED>, remoteId=<REDACTED>]";
        }
    }

    Proof find(UUID intentId);
}
