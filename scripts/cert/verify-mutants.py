#!/usr/bin/env python3
"""Ejecuta la suite permanente de mutantes (registro dinámico) sobre una copia limpia de git archive HEAD.

No modifica el árbol de trabajo ni el repositorio. Valida la integridad del registro
(IDs únicos, secuencia contigua, patrones únicos, correspondencia mutante-prueba y
mutantes equivalentes documentados), comprueba que la línea base pasa sin fallos y
después que cada mutante activo es detectado por un fallo de aserción de su prueba objetivo.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path

MUTANT_NAME_RE = re.compile(r"^M([1-9][0-9]*)-[a-z0-9-]+$")
MIN_EQUIVALENT_JUSTIFICATION_LEN = 20

# Registro explícito de mutantes equivalentes documentados:
# (nombre, rel_path, patron, justificacion)
EQUIVALENT_MUTANTS: tuple[tuple[str, str, str, str], ...] = ()

BACKEND_MUTANTS = [
    (
        "M1-budget-limit",
        "backend/src/main/java/es/retolab/JudgeRequestQuota.java",
        "WHERE b.used < 8 AND b.expires_at > ?",
        "WHERE b.used < 7 AND b.expires_at > ?",
        "JudgeAuditRegressionTest#simultaneousBudgetAndBoundary",
    ),
    (
        "M2-budget-window",
        "backend/src/main/java/es/retolab/JudgeRequestQuota.java",
        "at.plusMinutes(5)",
        "at.plusMinutes(6)",
        "JudgeAuditRegressionTest#simultaneousBudgetAndBoundary",
    ),
    (
        "M3-pairing-expiry",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "now.isBefore(pendingPairing.expiresAt()) ?",
        "now.isBefore(pendingPairing.expiresAt().plusSeconds(1)) ?",
        "JudgeAuditRegressionTest#oldPairReplacementExpiryAndRevocation",
    ),
    (
        "M4-scope-429-boundary",
        "backend/src/main/java/es/retolab/JudgeRequestQuota.java",
        "!effectiveNow.isBefore(row.blockedUntil())",
        "!effectiveNow.isBefore(row.blockedUntil().minusSeconds(1))",
        "JudgeAuditRegressionTest#scopeStopBlocksCatalogAndPrecedenceIsShared",
    ),
    (
        "M5-retry-after-multiple",
        "backend/src/main/java/es/retolab/JudgeWsClient.java",
        "if (all.size() != 1) {",
        "if (all.isEmpty()) {",
        "JudgeAuditRegressionTest#retryAfterRequiresUnambiguousDeltaSeconds",
    ),
    (
        "M6-catalog-scope-stop",
        "backend/src/main/java/es/retolab/JudgeRequestQuota.java",
        "WHERE s.judge = judge_request_gate.judge\n                        AND s.stopped",
        "WHERE s.judge = judge_request_gate.judge\n                        AND false",
        "JudgeAuditRegressionTest#scopeStopBlocksCatalogAndPrecedenceIsShared",
    ),
    (
        "M7-ownership-phase2",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "        if (!expected.equals(first)) {\n            return Optional.empty();\n        }\n        return db.transaction(() -> {",
        "        if (!expected.equals(first)) {\n            return Optional.empty();\n        }\n        if (true) {\n            return Optional.of(expected.language());\n        }\n        return db.transaction(() -> {",
        "JudgeAuditRegressionTest#accountReplacementDuringProofReadNeverAuthorizes",
    ),
    (
        "M9-importer-source-limit",
        "backend/src/main/java/es/retolab/Importer.java",
        "            } catch (SourceLimit e) {\n                throw e;\n            } catch (IOException e) {",
        "            } catch (IOException e) {",
        "ImporterSourceLimitTest#attempt1Http403And429AfterTransient500StillPropagateSourceLimit",
    ),
    (
        "M17-bridge-g1-runtime-expiry",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "            if (now.isAfter(validUntil)) {\n                return null;\n            }",
        "            if (false) {\n                return null;\n            }",
        "JudgeBridgeSecurityTest#g1ExpirationDuringActiveSessionImmediatelyBlocksAndRevokesWithoutManualStatus",
    ),
    (
        "M18-bridge-g1-runtime-revoked",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "            if (!\"ACTIVE\".equals(textOrNull(root, \"status\"))\n                    || revoked == null || !revoked.isBoolean() || revoked.booleanValue()\n                    || (revokedAt != null && !revokedAt.isNull())) {",
        "            if (false) {",
        "JudgeBridgeSecurityTest#g1RevocationOrCorruptionOnDiskImmediatelyBlocksActiveSession",
    ),
    (
        "M19-bridge-g1-file-required",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "return enabledFlag && !allowedExtensionIds.isEmpty() && g1AuthFile != null;",
        "return enabledFlag && !allowedExtensionIds.isEmpty();",
        "JudgeBridgeSecurityTest#failClosedWhenEnabledWithoutG1AuthFile",
    ),
    (
        "M20-bridge-filter-post-body-g1-check",
        "backend/src/main/java/es/retolab/JudgeBridgeFilter.java",
        "        // Revalidar G1 tras readBounded para evitar carrera entre lectura de cuerpo y ejecución.\n        if (!security.isEnabled()) {",
        "        // Revalidar G1 tras readBounded para evitar carrera entre lectura de cuerpo y ejecución.\n        if (false) {",
        "JudgeBridgeApiTest#revocationDuringBodyReadBlocksControllerExecution",
    ),
    (
        "M27-bridge-prepare-requires-active-session",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            UUID activePairId = null;
            if ("BRIDGE".equals(channel) && bridgeSessionGuard != null) {
                activePairId = bridgeSessionGuard.activePairId(effectiveGeneration)""",
        """            UUID activePairId = null;
            if (false && "BRIDGE".equals(channel) && bridgeSessionGuard != null) {
                activePairId = bridgeSessionGuard.activePairId(effectiveGeneration)""",
        "JudgeBridgeSessionIsolationTest#prepareBridgeRequiresActiveSessionAndIsolatesConcurrentRevoke",
    ),
    (
        "M28-bridge-session-end-isolates-intents",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "                WHERE generation = ? AND channel = 'BRIDGE' AND state = 'PREPARED'",
        "                WHERE generation = ? AND channel = 'BRIDGE' AND state = 'NEVER_MATCH_M28'",
        "JudgeBridgeSessionIsolationTest#unlinkRevokeAndReplacementIsolatePreparedAndClaimedWhilePreservingHistoryAndDPlus",
    ),
    (
        "M29-bridge-claim-scoped-to-session",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """                if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                    return Optional.empty();
                }""",
        """                if (false && !bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                    return Optional.empty();
                }""",
        "JudgeBridgeSessionIsolationTest#newSessionCannotSeeClaimOrObservePreviousSessionIntents",
    ),
    (
        "M30-bridge-observed-scoped-to-session",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """                if (!bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                    throw new Api(409, "reclamo_rechazado",
                            "El intento pertenece a otra sesión del puente.");
                }
            }
            lockAdmissionParents();
            if (currentEpoch() != expectedEpoch) {
                throw Api.conflict("La época del perfil de Acepta el Reto cambió.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE aceptan observaciones del puente local.");
            }

            boolean alreadySeen =""",
        """                if (false && !bridgeSessionGuard.isIntentOwnedBySession(pairId, intentId)) {
                    throw new Api(409, "reclamo_rechazado",
                            "El intento pertenece a otra sesión del puente.");
                }
            }
            lockAdmissionParents();
            if (currentEpoch() != expectedEpoch) {
                throw Api.conflict("La época del perfil de Acepta el Reto cambió.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE aceptan observaciones del puente local.");
            }

            boolean alreadySeen =""",
        "JudgeBridgeSessionIsolationTest#newSessionCannotSeeClaimOrObservePreviousSessionIntents",
    ),
    (
        "M31-bridge-session-end-reconciles-claimed",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "                WHERE generation = ? AND channel = 'BRIDGE' AND state = 'CLAIMED'",
        "                WHERE generation = ? AND channel = 'BRIDGE' AND state = 'NEVER_MATCH_M31'",
        "JudgeBridgeSessionIsolationTest#unlinkRevokeAndReplacementIsolatePreparedAndClaimedWhilePreservingHistoryAndDPlus",
    ),
    (
        "M35-g2b-receipt-signature-required",
        "backend/src/main/java/es/retolab/JudgeReceiptVerifier.java",
        "        if (!verifyEd25519(keyEntry.publicKey(), signingInput, sigBytes)) {",
        "        if (false) {",
        "JudgeG2BReceiptAndPollingTest#rejectsTamperedAlgNoneUnknownKidRevokedKidExpiredTtlReplayAndClaimMismatches",
    ),
    (
        "M36-g2b-receipt-expiry-enforced",
        "backend/src/main/java/es/retolab/JudgeReceiptVerifier.java",
        "        if (!now.isBefore(expiresAt)) {",
        "        if (false) {",
        "JudgeG2BReceiptAndPollingTest#rejectsTamperedAlgNoneUnknownKidRevokedKidExpiredTtlReplayAndClaimMismatches",
    ),
    (
        "M37-g2b-receipt-jti-replay-blocked",
        "backend/src/main/java/es/retolab/JudgeReceiptOwnershipStore.java",
        "            if (existingExpiry != null && existingExpiry.isAfter(now)) {",
        "            if (false) {",
        "JudgeG2BReceiptAndPollingTest#rejectsTamperedAlgNoneUnknownKidRevokedKidExpiredTtlReplayAndClaimMismatches",
    ),
    (
        "M38-g2b-receipt-kid-revocation-enforced",
        "backend/src/main/java/es/retolab/JudgeReceiptOwnershipStore.java",
        "        if (!now.isBefore(stored.expiresAt()) || !verifier.isKeyActive(stored.kid())) {",
        "        if (!now.isBefore(stored.expiresAt())) {",
        "JudgeG2BReceiptAndPollingTest#rejectsTamperedAlgNoneUnknownKidRevokedKidExpiredTtlReplayAndClaimMismatches",
    ),
    (
        "M39-g2b-receipt-disabled-by-default",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "        if (receiptStore == null || !receiptStore.isActive()) {",
        "        if (false && receiptStore == null) {",
        "JudgeG2BReceiptAndPollingTest#disabledByDefaultRejectsReceiptsAndKeepsLookupFalse",
    ),
    (
        "M40-g2b-receipt-crit-header-rejected",
        "backend/src/main/java/es/retolab/JudgeReceiptVerifier.java",
        "            if (!ALLOWED_HEADER_KEYS.contains(fieldName)) {",
        "            if (false) {",
        "JudgeG2BReceiptAndPollingTest#enforcesStrictJwsHeaderUtf8RedactionKeysetHardeningNonConsumingCanPollFalseAndJvmRestartFailClosed",
    ),
    (
        "M41-g2b-keyset-symlink-rejected",
        "backend/src/main/java/es/retolab/JudgeReceiptVerifier.java",
        """                BasicFileAttributes attrs = Files.readAttributes(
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
                try (InputStream in = Files.newInputStream(keysetFile, LinkOption.NOFOLLOW_LINKS)) {""",
        """                BasicFileAttributes attrs = Files.readAttributes(
                        keysetFile, BasicFileAttributes.class);
                if (!attrs.isRegularFile()) {
                    clearCacheLocked();
                    return null;
                }
                long size = attrs.size();
                if (size <= 0 || size > MAX_KEYSET_BYTES) {
                    clearCacheLocked();
                    return null;
                }
                byte[] raw;
                try (InputStream in = Files.newInputStream(keysetFile)) {""",
        "JudgeG2BReceiptAndPollingTest#enforcesStrictJwsHeaderUtf8RedactionKeysetHardeningNonConsumingCanPollFalseAndJvmRestartFailClosed",
    ),
    (
        "M42-g2b-receipt-scope-stop-blocks-before-jti",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "            if (scopeStateReadOnly(now).stopped()) {",
        "            if (false) {",
        "JudgeG2BReceiptAndPollingTest#enforcesStrictJwsHeaderUtf8RedactionKeysetHardeningNonConsumingCanPollFalseAndJvmRestartFailClosed",
    ),
    (
        "M43-g2aplus-verdict-observe-disabled-default",
        "backend/src/main/java/es/retolab/JudgeBridgeApi.java",
        "            if (!security.isVerdictObserveEnabled()) {",
        "            if (false) {",
        "JudgeG2APlusVerdictObserveTest#disabledByDefaultAndRequiresG1VerdictScope",
    ),
    (
        "M44-g2aplus-g1-scope-required",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "        return scopes.contains(G1_SCOPE_PASSIVE_VERDICT);",
        "        return true;",
        "JudgeG2APlusVerdictObserveTest#disabledByDefaultAndRequiresG1VerdictScope",
    ),
    (
        "M45-g2aplus-remote-id-mismatch-blocked",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "            if (intent.observedRemoteId() == null || !intent.observedRemoteId().equals(canonicalRemoteId)) {",
        "            if (false) {",
        "JudgeG2APlusVerdictObserveTest#enforcesValidationMismatchChangedPreservationTlMappingExpiryAndWsProtection",
    ),
    (
        "M46-g2aplus-never-ws-contrasted",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "                        remote_evidence = 'OBSERVED_ID',",
        "                        remote_evidence = 'WS_CONTRASTED',",
        "JudgeG2APlusVerdictObserveTest#pendingToAcFlowPreservesObservedIdNoMetricsNoWsAndExportsCleanBackupV6",
    ),
    (
        "M49-g2aplus-service-g1-gate",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """    private void requireVerdictObserveEnabled() {
        if (bridgeSessionGuard == null || !bridgeSessionGuard.isVerdictObserveEnabled()) {""",
        """    private void requireVerdictObserveEnabled() {
        if (false) {""",
        "JudgeG2APlusVerdictObserveTest#serviceDoubleGatePortFailClosedAndObservedToCandidateNonRegression",
    ),
    (
        "M50-g2aplus-no-observed-to-candidate-regression",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (intent.version() != expectedVersion || TERMINAL_STATES.contains(intent.state())
                    || "PREPARED".equals(intent.state()) || "POLLING".equals(intent.state())
                    || "OBSERVED".equals(intent.state())
                    || "PAGE_VERDICT_OBSERVED".equals(intent.observedPhase())
                    || (canonicalRemoteId == null && intent.observedPhase() != null
                        && ALL_AUTO_SUBMIT_PHASES.contains(intent.observedPhase()))
                    || (intent.remoteVerdict() != null
                        && Objects.equals(intent.observedRemoteId(), canonicalRemoteId))) {""",
        """            if (intent.version() != expectedVersion || TERMINAL_STATES.contains(intent.state())
                    || "PREPARED".equals(intent.state()) || "POLLING".equals(intent.state())) {""",
        "JudgeG2APlusVerdictObserveTest#serviceDoubleGatePortFailClosedAndObservedToCandidateNonRegression",
    ),
    (
        "M51-g2aplus-port-no-silent-verdict-drop",
        "backend/src/main/java/es/retolab/JudgeBridgeIntentPort.java",
        """        if (verdictRaw != null) {
            throw new UnsupportedOperationException(
                    "La implementación de JudgeBridgeIntentPort no soporta observación pasiva de veredicto.");
        }""",
        "        if (false) { }",
        "JudgeG2APlusVerdictObserveTest#serviceDoubleGatePortFailClosedAndObservedToCandidateNonRegression",
    ),
    (
        "M57-g2app-auto-submit-requires-dependencies",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "        if (!autoSubmitFlag || !backgroundTabFlag || !verdictObserveFlag || !isStaticallyConfigured()) {",
        "        if (!autoSubmitFlag || !isStaticallyConfigured()) {",
        "JudgeG2APlusPlusCapabilitiesTest#autoSubmitAndBackgroundTabDisabledByDefaultAndRequireDoubleGateAndDependencies",
    ),
    (
        "M58-g2app-auto-submit-requires-g1-scope",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """        return scopes.contains(G1_SCOPE_PASSIVE_VERDICT)
                && scopes.contains(G1_SCOPE_BACKGROUND_TAB)
                && scopes.contains(G1_SCOPE_AUTO_SUBMIT);""",
        "        return true;",
        "JudgeG2APlusPlusCapabilitiesTest#autoSubmitAndBackgroundTabDisabledByDefaultAndRequireDoubleGateAndDependencies",
    ),
    (
        "M63-g2app-authorize-single-use",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (!"CLAIMED".equals(intent.state())
                    || intent.observedPhase() == null
                    || !PRE_AUTH_AUTO_PHASES.contains(intent.observedPhase())) {""",
        """            if (!"CLAIMED".equals(intent.state())) {""",
        "JudgeG2APlusPlusAutoSubmitTest#singleUseAuthorizeSubmitLifecycleIdempotencyAndNoDoubleAuthorization",
    ),
    (
        "M64-g2app-authorize-integrity-check",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (intent.problemId() != problemId
                    || intent.language() != language
                    || !intent.codeSha256().equals(codeSha256)) {""",
        """            if (false) {""",
        "JudgeG2APlusPlusAutoSubmitTest#singleUseAuthorizeSubmitLifecycleIdempotencyAndNoDoubleAuthorization",
    ),
    (
        "M65-g2app-authorize-scope-stop",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if (scopeStateReadOnly(db.snapshotTime().toInstant()).stopped()) {
                throw new Api(409, "ambito_detenido",
                        "Las operaciones con el juez están detenidas temporalmente por HTTP 403/429.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE admiten autoenvío autorizado.");""",
        """            if (false) {
                throw new Api(409, "ambito_detenido",
                        "Las operaciones con el juez están detenidas temporalmente por HTTP 403/429.");
            }
            Intent intent = lockIntent(intentId).intent();
            requireSameGeneration(intent);
            if (!"BRIDGE".equals(intent.channel())) {
                throw Api.conflict("Solo los intentos del canal BRIDGE admiten autoenvío autorizado.");""",
        "JudgeG2APlusPlusAutoSubmitTest#enforcesFailClosedOnDisabledFlagsRevocationExpiryScopeStopManualIntentAndUncertainSubmit",
    ),
    (
        "M66-g2app-cancel-post-auth-blocked",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if ("CLAIMED".equals(intent.state())
                    && intent.observedPhase() != null
                    && POST_AUTH_AUTO_PHASES.contains(intent.observedPhase())) {""",
        """            if (false) {""",
        "JudgeG2APlusPlusAutoSubmitTest#singleUseAuthorizeSubmitLifecycleIdempotencyAndNoDoubleAuthorization",
    ),
    (
        "M67-g2app-observed-cannot-overwrite-auto-phase",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """                    || (canonicalRemoteId == null && intent.observedPhase() != null
                        && ALL_AUTO_SUBMIT_PHASES.contains(intent.observedPhase()))""",
        """                    || false""",
        "JudgeG2APlusPlusAutoSubmitTest#auditRegressionsCancelManualObservedOverwritePendingPriorityAndNulCheck",
    ),
    (
        "M68-g2app-replay-auto-marker",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """        boolean existingAuto = hasAutoMarker
                || (existing.observedPhase() != null
                    && ALL_AUTO_SUBMIT_PHASES.contains(existing.observedPhase()));""",
        """        boolean existingAuto = (existing.observedPhase() != null
                    && ALL_AUTO_SUBMIT_PHASES.contains(existing.observedPhase()));""",
        "JudgeG2APlusPlusAutoSubmitTest#singleUseAuthorizeSubmitLifecycleIdempotencyAndNoDoubleAuthorization",
    ),
    (
        "M77-h04-candidate-remote-id-immutable",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "                if (!intent.observedRemoteId().equals(canonicalRemoteId)) {",
        "                if (false) {",
        "JudgeStateIntegrityRemediationTest#h04_h05_h06_candidateProtectsRemoteIdPhaseIqAndAvoids500",
    ),
    (
        "M78-h05-candidate-phase-iq-preserved",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "                if (!\"CHANGED\".equals(canonicalChange) || \"CHANGED\".equals(intent.observedChange())) {",
        "                if (false) {",
        "JudgeStateIntegrityRemediationTest#h04_h05_h06_candidateProtectsRemoteIdPhaseIqAndAvoids500",
    ),
    (
        "M79-h06-candidate-null-remote-id-guard",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """            if ("CANDIDATE".equals(intent.state()) && intent.observedRemoteId() != null) {
                if (canonicalRemoteId == null) {""",
        """            if ("CANDIDATE".equals(intent.state()) && intent.observedRemoteId() != null) {
                if (false) {""",
        "JudgeStateIntegrityRemediationTest#h04_h05_h06_candidateProtectsRemoteIdPhaseIqAndAvoids500",
    ),
    (
        "M80-h07-progress-pre-auth-expiry",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "            if (!postAuth && !intent.expiresAt().isAfter(db.snapshotTime())) {",
        "            if (false) {",
        "JudgeStateIntegrityRemediationTest#h07_progressExpiresPreAuthButPreservesPostAuthForConservativeRecovery",
    ),
    (
        "M81-h08-observed-version-before-expiry",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        "            // H-08: validar la versión esperada ANTES de aplicar expiración perezosa.\n            if (intent.version() != expectedVersion) {",
        "            // H-08: validar la versión esperada ANTES de aplicar expiración perezosa.\n            if (false) {",
        "JudgeStateIntegrityRemediationTest#h08_observedAndProgressValidateVersionBeforeLazyExpiration",
    ),
    (
        "M82-h09-g1-invalidation-isolates-db",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """        if (affectedGeneration != null) {
            scheduleOrRunIsolation(affectedGeneration);
        }""",
        """        if (false && affectedGeneration != null) {
            scheduleOrRunIsolation(affectedGeneration);
        }""",
        "JudgeStateIntegrityRemediationTest#h09_g1RevocationAndNaturalExpiryIsolateDbAndUnblockReconcileAndBackup",
    ),
    (
        "M83-f4-active-pair-checks-judge-epoch",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "            } else if (activeSession.judgeEpoch != currentJudgeEpoch) {",
        "            } else if (false) {",
        "JudgeStateIntegrityRemediationTest#f4_activePairIdRejectsImmediatelyWhenProfileEpochChangesBeforeResetHook",
    ),
    (
        "M84-f8-reconcile-clears-stale-auto-phase",
        "backend/src/main/java/es/retolab/JudgeSubmissions.java",
        """                        observed_phase = CASE
                            WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text)
                              OR observed_phase IN ('AUTO_SUBMIT_UNCERTAIN', 'INTERVENTION_REQUIRED',
                                  'AUTO_SUBMIT_AUTHORIZED', 'AUTO_SUBMIT_DISPATCHED')
                            THEN NULL
                            ELSE observed_phase
                        END,""",
        """                        observed_phase = CASE
                            WHEN observed_remote_id IS DISTINCT FROM CAST(? AS text)
                            THEN NULL
                            ELSE observed_phase
                        END,""",
        "JudgeStateIntegrityRemediationTest#f8_reconcileWithRemoteIdClearsStaleAutoSubmitPhaseWithoutEnablingG2B",
    ),
    (
        "M106-bridge-g1-sha256-pin",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """            if (!g1Sha256.isEmpty() && !java.util.HexFormat.of().formatHex(sha256(bytes)).equals(g1Sha256)) {
                return null;
            }""",
        """            if (false) {
                return null;
            }""",
        "JudgeBridgeSecurityTest#desktopRejectsReplacementEvenWhenBothManifestsAreValid",
    ),
    (
        "M107-bridge-auto-pair-flag",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """    SessionIssued autoPair(String extensionId, int port) {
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
        synchronized (stateLock) {""",
        """    SessionIssued autoPair(String extensionId, int port) {
        requireEnabled();
        if (false) {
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
        synchronized (stateLock) {""",
        "JudgeBridgeSecurityTest#autoPairDisabledByDefaultAndFailClosedOnG1AndExtensionRules",
    ),
    (
        "M108-bridge-auto-pair-single-ext",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """    SessionIssued autoPair(String extensionId, int port) {
        requireEnabled();
        if (!autoPairFlag) {
            throw new Api(403, "auto_pair_desactivado",
                    "El emparejamiento automático está desactivado.");
        }
        if (extensionId == null || !EXTENSION_ID_PATTERN.matcher(extensionId).matches()
                || allowedExtensionIds.size() != 1""",
        """    SessionIssued autoPair(String extensionId, int port) {
        requireEnabled();
        if (!autoPairFlag) {
            throw new Api(403, "auto_pair_desactivado",
                    "El emparejamiento automático está desactivado.");
        }
        if (extensionId == null || !EXTENSION_ID_PATTERN.matcher(extensionId).matches()
                || allowedExtensionIds.isEmpty()""",
        "JudgeBridgeSecurityTest#autoPairDisabledByDefaultAndFailClosedOnG1AndExtensionRules",
    ),
    (
        "M109-bridge-auto-pair-manual-revoke",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """    void revoke(UUID workspaceGeneration) {
        try {
            db.replace(workspaceGeneration, () -> {
                synchronized (stateLock) {
                    revocationEpoch++;
                    autoPairBlockedByManualRevoke = true;""",
        """    void revoke(UUID workspaceGeneration) {
        try {
            db.replace(workspaceGeneration, () -> {
                synchronized (stateLock) {
                    revocationEpoch++;
                    autoPairBlockedByManualRevoke = false;""",
        "JudgeBridgeSecurityTest#autoPairLifecycleActiveConflictExpiryAndManualRevokeBlock",
    ),
    (
        "M111-desktop-browser-revoke-before-switch",
        "backend/src/main/java/es/retolab/DesktopBrowserService.java",
        "        if (changed && workspaceGeneration != null && (hadPreviousSelection || hadActiveSession)) {",
        "        if (false) {",
        "DesktopBrowserServiceTest#selectPersistsPrivatelyRevokesPreviousSessionAndDetectsSelectedMissingWithoutFallback",
    ),
    (
        "M112-desktop-browser-private-perms-check",
        "backend/src/main/java/es/retolab/DesktopBrowserService.java",
        "            if (!hasSafePrivatePosixAttributes(file)) {",
        "            if (false) {",
        "DesktopBrowserServiceTest#wizardStatePersistsAndCorruptOrSymlinkConfigFailsClosed",
    ),
    (
        "M113-desktop-browser-selected-missing-no-fallback",
        "backend/src/main/java/es/retolab/DesktopBrowserService.java",
        "        boolean selectedMissing = selectedBrowserId != null && !selectedFound;",
        "        boolean selectedMissing = false;",
        "DesktopBrowserServiceTest#selectPersistsPrivatelyRevokesPreviousSessionAndDetectsSelectedMissingWithoutFallback",
    ),
    (
        "M114-bridge-ctl-max-clients-preauth",
        "backend/src/main/java/es/retolab/BridgeControlSocketServer.java",
        "                if (activeConnections.incrementAndGet() > MAX_CLIENTS) {",
        "                if (activeConnections.incrementAndGet() > Integer.MAX_VALUE) {",
        "BridgeControlSocketServerTest#enforcesMaxClientsPreAuthAndStrictProtocolVersionAndPing",
    ),
    (
        "M115-bridge-ctl-token-auth-check",
        "backend/src/main/java/es/retolab/BridgeControlSocketServer.java",
        "                    || !MessageDigest.isEqual(provided, controlTokenBytes)) {",
        "                    || false) {",
        "BridgeControlSocketServerTest#bindsPrivateSocketAuthenticatesTokenAndBroadcastsEvents",
    ),
    (
        "M116-bridge-persistent-revoke-fail-closed-load",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """            if (Files.isSymbolicLink(desktopConfigDir) || !hasSafeOwnerAndPrivatePerms(desktopConfigDir, true)) {
                LOG.warn("Directorio de configuración inseguro o symlink; auto-pair bloqueado fail-closed");
                return true;
            }""",
        """            if (false) {
                LOG.warn("Directorio de configuración inseguro o symlink; auto-pair bloqueado fail-closed");
                return true;
            }""",
        "JudgeBridgeSecurityTest#manualRevocationPersistsAcrossRestartAndTamperedStateFailsClosed",
    ),
    (
        "M127-bridge-profile-enroll-signature",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "        if (profileSupplied && !verifyProfileSignature(profilePublicKey, profileSignature,",
        "        if (false && !verifyProfileSignature(profilePublicKey, profileSignature,",
        "JudgeBridgeSecurityTest#profileProofRejectsTamperReplayCloneAndWrongKey",
    ),
    (
        "M128-bridge-profile-renew-signature",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        "        if (!verifyProfileSignature(binding.publicKey(), signature,",
        "        if (false && !verifyProfileSignature(binding.publicKey(), signature,",
        "JudgeBridgeSecurityTest#profileProofRejectsTamperReplayCloneAndWrongKey",
    ),
    (
        "M129-bridge-profile-challenge-single-use",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """            pendingProfileChallenge = null;
            observedRevocation = revocationEpoch;""",
        """            observedRevocation = revocationEpoch;""",
        "JudgeBridgeSecurityTest#profileProofRejectsTamperReplayCloneAndWrongKey",
    ),
    (
        "M130-bridge-profile-binding-mismatch",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """            if (boundProfile == null || !boundProfile.profileId().equals(profileId)
                    || !boundProfile.extensionId().equals(extensionId)) {""",
        """            if (false && (boundProfile == null || !boundProfile.profileId().equals(profileId)
                    || !boundProfile.extensionId().equals(extensionId))) {""",
        "JudgeBridgeSecurityTest#profileProofRejectsTamperReplayCloneAndWrongKey",
    ),
    (
        "M131-bridge-profile-enroll-persists",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """                persistProfileBinding(new ProfileBinding(enrollProfileId, extensionId, enrollPublicKey,
                        challenge.workspaceGeneration(), challenge.judgeEpoch()));""",
        """                // M131: persistencia omitida a propósito para la mutación.""",
        "JudgeBridgeSecurityTest#profileBindingPersistsAcrossRestartAndCorruptionFailsClosed",
    ),
    (
        "M132-bridge-profile-legacy-autopair-rejected",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """        // Sin identidad de perfil verificada no hay renovación: el extensionId no es una credencial.
        throw unauthorized();""",
        """        // Sin identidad de perfil verificada no hay renovación: el extensionId no es una credencial.
        return new SessionIssued("mutante", 0, null, null, false, false, false, false);""",
        "JudgeBridgeSecurityTest#extensionIdAloneCannotEnrollOrRenewEvenWithValidG1",
    ),
    (
        "M136-bridge-profile-challenge-flag-gate",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """    ChallengeIssued issueProfileChallenge(String profileIdRaw, String extensionId, int port) {
        requireEnabled();
        if (!autoPairFlag) {""",
        """    ChallengeIssued issueProfileChallenge(String profileIdRaw, String extensionId, int port) {
        requireEnabled();
        if (false) {""",
        "JudgeBridgeSecurityTest#profileChallengeAndRenewGatesFailClosed",
    ),
    (
        "M137-bridge-profile-renew-flag-gate",
        "backend/src/main/java/es/retolab/JudgeBridgeSecurity.java",
        """    SessionIssued autoPairWithProof(String extensionId, int port, String profileIdRaw, String challengeRaw,
                                    String publicKeyRaw, String signatureRaw) {
        requireEnabled();
        if (!autoPairFlag) {""",
        """    SessionIssued autoPairWithProof(String extensionId, int port, String profileIdRaw, String challengeRaw,
                                    String publicKeyRaw, String signatureRaw) {
        requireEnabled();
        if (false) {""",
        "JudgeBridgeSecurityTest#profileChallengeAndRenewGatesFailClosed",
    ),
    (
        "M138-bridge-ctl-so-peercred-tee",
        "backend/src/main/java/es/retolab/BridgeControlSocketServer.java",
        "            if (peer == null || !owner.equals(peer.user())) {",
        "            if (false) {",
        "BridgeControlSocketServerTest#refusesForeignOrUnavailablePeerBeforeReadingAuth",
    ),
]

EXTENSION_MUTANTS = [
    (
        "M8-unlink-429-false-ok",
        "extension/src/service_worker.js",
        """    return {
      ok: false,
      paired: false,
      serverRevoked: false,
      localCleared: true,
      status: result.status ?? 0,
      error: 'UNLINK_UNCONFIRMED',""",
        """    return {
      ok: true,
      paired: false,
      serverRevoked: false,
      localCleared: true,
      status: result.status ?? 0,
      error: 'UNLINK_UNCONFIRMED',""",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M10-sw-late-fetch-pending",
        "extension/src/service_worker.js",
        """    if (
      current.bearerToken !== pairing.bearerToken ||
      current.pairEpoch !== pairing.pairEpoch
    ) {
      return { ok: false, error: 'PAIR_EPOCH_MISMATCH' };
    }""",
        """    if (false) {
      return { ok: false, error: 'PAIR_EPOCH_MISMATCH' };
    }""",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M11-sw-late-deliver-intent",
        "extension/src/service_worker.js",
        """    if (current.bearerToken !== pairing.bearerToken || current.pairEpoch !== pairing.pairEpoch) {
      return { ok: false, error: 'PAIR_EPOCH_MISMATCH' };
    }""",
        """    if (false) {
      return { ok: false, error: 'PAIR_EPOCH_MISMATCH' };
    }""",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M32-sw-idle-expiry-enforced",
        "extension/src/service_worker.js",
        "  if (Number.isFinite(effectiveMs) && effectiveMs <= Date.now()) {",
        "  if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M33-sw-nav-clears-stale-form-ready",
        "extension/src/service_worker.js",
        "      if (!existing || existing.state === 'CLAIMING' || existing.state === 'DELIVERED') {",
        "      if (true) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M34-sw-abandoned-delivered-cleared",
        "extension/src/service_worker.js",
        "    if (!alive) {",
        "    if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M47-g2aplus-sw-uncorrelated-no-observe",
        "extension/src/service_worker.js",
        "  if (pairing.verdictObserve !== true) {",
        "  if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M48-g2aplus-dom-ambiguous-rejected",
        "extension/src/content_submission.js",
        """    if (sawConflict || found.size > 1) {
      return { kind: 'AMBIGUOUS' };
    }
    if (found.size === 1) {
      return { kind: 'VERDICT', verdictRaw: Array.from(found)[0] };
    }""",
        """    if (found.size >= 1) {
      return { kind: 'VERDICT', verdictRaw: Array.from(found)[0] };
    }""",
        ["node", "extension/tests/g2a-plus-verdict.spec.mjs", "--dom-only"],
    ),
    (
        "M52-g2aplus-sw-single-version-retry",
        "extension/src/service_worker.js",
        "    if (\n      retryPair.ok &&",
        "    if (\n      false && retryPair.ok &&",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M69-g2app-algora-wake-origin-check",
        "extension/src/protocol.js",
        """    if (
      !isValidLoopbackOrigin(parsed.origin) ||
      !Array.isArray(allowedAlgoraOrigins) ||
      !allowedAlgoraOrigins.includes(parsed.origin)
    ) {""",
        """    if (false) {""",
        ["node", "--test", "extension/tests/protocol.test.mjs"],
    ),
    (
        "M70-g2app-sw-auto-submit-flag-gate",
        "extension/src/service_worker.js",
        "  if (pairing.autoSubmit !== true || pairing.backgroundTab !== true || pairing.verdictObserve !== true) {",
        "  if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M71-g2app-sw-pre-exec-session-recheck",
        "extension/src/service_worker.js",
        "  if (!preExecValid) {\n    closeManagedTabQuietly(openedTabId);\n    return { ok: false, error: 'SESSION_CLEARED' };\n  }",
        "  if (false) {\n    closeManagedTabQuietly(openedTabId);\n    return { ok: false, error: 'SESSION_CLEARED' };\n  }",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M72-g2app-content-send-prevent-default-gate",
        "extension/src/content_send.js",
        "      if (gateFailure !== null) {\n        event.preventDefault();\n      } else if (event.defaultPrevented) {",
        "      if (gateFailure !== null) {\n      } else if (event.defaultPrevented) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M73-g2aplus-label-first-verdict-order",
        "extension/src/protocol.js",
        """  const labelFirstMatch = /^([^()]{1,64})\\s*\\(([A-Za-z]{2,3})\\)$/.exec(trimmed);
  if (labelFirstMatch) {""",
        """  const labelFirstMatch = null;
  if (labelFirstMatch) {""",
        ["node", "--test", "extension/tests/protocol.test.mjs"],
    ),
    (
        "M74-g2aplus-bootstrap-form-group-verdict",
        "extension/src/content_submission.js",
        "    const groups = document.querySelectorAll('.form-group');",
        "    const groups = [];",
        ["node", "extension/tests/g2a-plus-verdict.spec.mjs", "--dom-only"],
    ),
    (
        "M85-h13-pre-submit-aborted-not-observed",
        "extension/src/content_send.js",
        "      return { ok: false, reason: 'SUBMIT_GATE_NOT_OBSERVED', preSubmitAborted: false };",
        "      return { ok: false, reason: 'SUBMIT_GATE_NOT_OBSERVED', preSubmitAborted: true };",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M87-r1-pre-auth-submit-control-check",
        "extension/src/service_worker.js",
        "  if (fillResponse.hasUniqueSubmitControl !== true) {",
        "  if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M88-h12-preserve-managed-auto-submit",
        "extension/src/service_worker.js",
        "      managedAutoSubmit: isCorrelated && prev.managedAutoSubmit === true,",
        "      managedAutoSubmit: false,",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M89-h12-clear-session-closes-managed-tabs",
        "extension/src/service_worker.js",
        """      key.startsWith('session:tab:') &&
      isPlainObject(value) &&
      value.managedAutoSubmit === true &&
      isNonNegativeInt(value.tabId)""",
        "      false",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M90-h12-verdict-observe-stopped-closes-managed",
        "extension/src/service_worker.js",
        """  // H-12: cerrar exclusivamente si la pestaña pertenece a un autoenvío gestionado por Algora.
  if (tabState.managedAutoSubmit !== true) {""",
        """  // H-12: cerrar exclusivamente si la pestaña pertenece a un autoenvío gestionado por Algora.
  if (true) {""",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    # Mutantes complementarios de la auditoría forense (audit-M75..M86 -> M91..M102)
    (
        "M91-sw-pre-submit-check-bypass",
        "extension/src/service_worker.js",
        "  if (!preSubmitRes.ok || preSubmitRes.data?.valid !== true\n      || preSubmitRes.data.version !== currentVersion\n      || preSubmitRes.data.state !== 'CLAIMED'\n      || preSubmitRes.data.observedPhase !== 'AUTO_SUBMIT_AUTHORIZED'\n      || !localExecutionValid || Date.now() >= execPayload.deadlineMs) {",
        "  if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M92-content-send-single-shot-consumed",
        "extension/src/content_send.js",
        "    if (filledSnapshot.autoSubmitConsumed) {\n      return { ok: false, reason: 'AUTO_SUBMIT_ALREADY_CONSUMED', preSubmitAborted: true };\n    }",
        "    if (false) {\n      return { ok: false, reason: 'AUTO_SUBMIT_ALREADY_CONSUMED', preSubmitAborted: true };\n    }",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M93-content-send-deadline-check",
        "extension/src/content_send.js",
        "    if (!Number.isSafeInteger(msg.deadlineMs) || Date.now() >= msg.deadlineMs) {",
        "    if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M94-content-send-code-desync-compare",
        "extension/src/content_send.js",
        "      } else if (textarea.value !== expectedCode) {\n        gateFailure = 'CODE_DESYNC_ON_SUBMIT';\n      }",
        "      } else if (false) {\n        gateFailure = 'CODE_DESYNC_ON_SUBMIT';\n      }",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M95-content-send-gate-challenge-login",
        "extension/src/content_send.js",
        "      } else if (detectChallenge()) {\n        gateFailure = 'CHALLENGE_DETECTED';\n      } else if (detectLoginRequired()) {\n        gateFailure = 'LOGIN_REQUIRED';\n      } else if (hasMismatchedProblemId(form, problemId)) {",
        "      } else if (false) {\n        gateFailure = 'CHALLENGE_DETECTED';\n      } else if (false) {\n        gateFailure = 'LOGIN_REQUIRED';\n      } else if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M96-content-send-site-prevent-default",
        "extension/src/content_send.js",
        "      } else if (event.defaultPrevented) {\n        submitPrevented = true;\n      }",
        "      } else if (false) {\n        submitPrevented = true;\n      }",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M97-sw-post-auth-send-reload",
        "extension/src/service_worker.js",
        "      if (\n        curJob &&\n        curJob.tabId === senderInfo.tabId &&\n        POST_AUTH_AUTO_JOB_PHASES.has(curJob.phase)\n      ) {",
        "      if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M98-sw-tab-removed-post-auth",
        "extension/src/service_worker.js",
        "    if (POST_AUTH_AUTO_JOB_PHASES.has(job.phase)) {",
        "    if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M99-sw-auto-job-dedup",
        "extension/src/service_worker.js",
        "    if (existing && existing.intentId === summary.intentId) {\n      return { ok: false, deduplicated: true };\n    }",
        "    if (false) {\n      return { ok: false, deduplicated: true };\n    }",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M100-submission-bootstrap-excluded",
        "extension/src/content_submission.js",
        "      if (isExcludedNode(group) || !isVisibleElement(group)) continue;",
        "      if (!isVisibleElement(group)) continue;",
        ["node", "extension/tests/g2a-plus-verdict.spec.mjs", "--dom-only"],
    ),
    (
        "M101-protocol-label-first-equality",
        "extension/src/protocol.js",
        "  if (labelFirstMatch) {\n    const codeA = VERDICT_LABELS[normalizeVerdictToken(labelFirstMatch[1])];\n    const codeB = VERDICT_LABELS[normalizeVerdictToken(labelFirstMatch[2])];\n    if (codeA && codeB && codeA === codeB) return codeA;\n  }",
        "  if (labelFirstMatch) {\n    const codeA = VERDICT_LABELS[normalizeVerdictToken(labelFirstMatch[1])];\n    const codeB = VERDICT_LABELS[normalizeVerdictToken(labelFirstMatch[2])];\n    if (codeA && codeB) return codeA;\n  }",
        ["node", "--test", "extension/tests/protocol.test.mjs"],
    ),
    (
        "M102-submission-bootstrap-static-conflict",
        "extension/src/content_submission.js",
        "      } else if (staticNodes.length > 1) {\n        sawConflict = true;",
        "      } else if (staticNodes.length > 1) {\n        addFromElement(staticNodes[0]);",
        ["node", "extension/tests/g2a-plus-verdict.spec.mjs", "--dom-only"],
    ),
    (
        "M104-content-submission-ping-keys",
        "extension/src/content_submission.js",
        "    if (keys.length === 1 && keys[0] === 'type') {",
        "    if (msg.type === 'PING_DOCUMENT') {",
        ["node", "extension/tests/g2a-plus-verdict.spec.mjs", "--dom-only"],
    ),
    (
        "M105-sw-managed-tab-progressive-grace",
        "extension/src/service_worker.js",
        "  const MANAGED_TAB_PING_RETRY_DELAYS_MS = [150, 300, 500, 750, 1000];",
        "  const MANAGED_TAB_PING_RETRY_DELAYS_MS = [400, 400, 400];",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M110-sw-auto-pair-manual-unlink",
        "extension/src/service_worker.js",
        "    if (profile.locked || flagData?.[MANUAL_UNLINK_KEY] === true) {",
        "    if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M117-nm-sw-bridge-port-mismatch-gate",
        "extension/src/service_worker.js",
        """      if (msg.bridgePort !== expectedBridgePort) {
        return { ok: false, error: 'BRIDGE_PORT_MISMATCH' };
      }""",
        """      if (false) {
        return { ok: false, error: 'BRIDGE_PORT_MISMATCH' };
      }""",
        ["node", "--test", "extension/tests/native-messaging-lifecycle.test.mjs"],
    ),
    (
        "M118-nm-sw-manual-revoke-blocks-autopair",
        "extension/src/service_worker.js",
        "        if (msg.reason === 'manual_revoke' || msg.reason === 'extension_unlink') {",
        "        if (false) {",
        ["node", "--test", "extension/tests/native-messaging-lifecycle.test.mjs"],
    ),
    (
        "M133-profile-bound-required",
        "extension/src/service_worker.js",
        "    if (result.data?.profileBound !== true) {",
        "    if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M134-profile-unlink-wipe-locks-first",
        "extension/src/service_worker.js",
        "  try { await setProfileLocked(true); } catch { /* el bloqueo en sesión también se aplica */ }",
        "  try { /* M134: sin bloqueo persistente */ } catch { /* el bloqueo en sesión también se aplica */ }",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
    (
        "M135-profile-identity-keypair-match",
        "extension/src/profile.js",
        "  if (!validKeyPair(record, storedIdentity)) {",
        "  if (false) {",
        ["node", "--test", "extension/tests/pairing-lock.test.mjs"],
    ),
]

CODEMIRROR_MUTANTS = [
    (
        "M86-h16-is-visible-hidden-ancestor",
        "extension/src/content_send.js",
        "      if (style && (style.display === 'none' || style.opacity === '0' || (node === el && style.visibility === 'hidden'))) {",
        "      if (node === el && style && (style.display === 'none' || style.opacity === '0' || style.visibility === 'hidden')) {",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M21-cm3-wrong-field-selection",
        "extension/src/content_send.js",
        "(code|codigo|source|fuente|solution|solucion|program|programa|immediatecode)",
        "(code|codigo|source|fuente|solution|solucion|program|programa)",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M22-cm3-content-loss-faked-last-char",
        "extension/src/content_send.js",
        "const injected = fakedLastChar ? `${sourceCode}$` : sourceCode;",
        "const injected = sourceCode;",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M23-cm3-editor-backing-desync",
        "extension/src/content_send.js",
        """        const snapshot = filledSnapshot;
        // El navegador construye el formulario tras submit (y CodeMirror 3 vuelca el código en
        // bubble submit antes de formdata). No leer ni cambiar event.formData.
        const observe = (dataEvent) => {
          if (event.defaultPrevented || !dataEvent.isTrusted || event.eventPhase !== Event.NONE ||
              snapshot !== filledSnapshot) return;
          const report = computeChangeReport(form, snapshot);""",
        """        const snapshot = filledSnapshot;
        const report = computeChangeReport(form, snapshot);
        // El navegador construye el formulario tras submit (y CodeMirror 3 vuelca el código en
        // bubble submit antes de formdata). No leer ni cambiar event.formData.
        const observe = (dataEvent) => {
          if (event.defaultPrevented || !dataEvent.isTrusted || event.eventPhase !== Event.NONE ||
              snapshot !== filledSnapshot) return;""",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M24-cm3-submit-mode-switch",
        "extension/src/content_send.js",
        """      hasAttachedFile(form) ||
      (inlineRadio && (!document.contains(inlineRadio) || inlineRadio.form !== form || !inlineRadio.checked))""",
        """      hasAttachedFile(form) ||
      false""",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M25-cm3-ambiguous-form",
        "extension/src/content_send.js",
        "if (outsideTextareas.some((t) => !COMMENT_FIELD_RE.test(fieldTokens(t)))) continue;",
        "if (false) continue;",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M26-cm3-invalidation-during-fill",
        "extension/src/content_send.js",
        """    // Revalidar tras fastPoll de CodeMirror 3 antes de aceptar la entrega.
    if (!validateStillValid()) {
      return { ok: false, reason: 'FILL_ABORTED' };
    }""",
        """    // Revalidar tras fastPoll de CodeMirror 3 antes de aceptar la entrega.
    if (false) {
      return { ok: false, reason: 'FILL_ABORTED' };
    }""",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M75-cm3-crlf-canonicalization",
        "extension/src/content_send.js",
        "  function canonicalizeFormCode(code) {\n    return code.replace(/\\r\\n?/g, '\\n');\n  }",
        "  function canonicalizeFormCode(code) {\n    return code;\n  }",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
    (
        "M76-cm3-original-sha-check",
        "extension/src/content_send.js",
        """        const computed = await sha256Hex(msg.sourceCode);
        if (computed !== msg.sha256) {
          return { ok: false, reason: 'DIGEST_MISMATCH' };
        }
        const canonicalCode = canonicalizeFormCode(msg.sourceCode);""",
        """        const canonicalCode = canonicalizeFormCode(msg.sourceCode);
        const computed = await sha256Hex(canonicalCode);
        if (computed !== msg.sha256) {
          return { ok: false, reason: 'DIGEST_MISMATCH' };
        }""",
        ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"],
    ),
]

G2_MUTANTS = [
    (
        "M12-g2-expired-g1",
        "scripts/g2.py",
        "    if now_utc > valid_until_dt:\n        raise G2ConfigError(\"Autorización G1 expirada; no se permite activar --assist.\")",
        "    if False:\n        raise G2ConfigError(\"Autorización G1 expirada; no se permite activar --assist.\")",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M13-g2-revoked-g1",
        "scripts/g2.py",
        "    if status != \"ACTIVE\" or type(revoked) is not bool or revoked is not False or revoked_at is not None:\n        raise G2ConfigError(\"Autorización G1 revocada o no activa; no se permite activar --assist.\")",
        "    if False:\n        raise G2ConfigError(\"Autorización G1 revocada o no activa; no se permite activar --assist.\")",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M14-g2-lookup-blocked",
        "scripts/g2.py",
        "    if type(data.get(\"lookupAllowed\")) is not bool or data.get(\"lookupAllowed\") is not False:\n        raise G2ConfigError(\"Activación de lookup prohibida: G2-B sigue bloqueada por JudgeOwnership.\")",
        "    if False:\n        raise G2ConfigError(\"Activación de lookup prohibida: G2-B sigue bloqueada por JudgeOwnership.\")",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M15-g2-scope-missing",
        "scripts/g2.py",
        "    missing_scopes = sorted(G1_REQUIRED_SCOPES_G2A - scope_set)\n    if missing_scopes:",
        "    missing_scopes = sorted(G1_REQUIRED_SCOPES_G2A - scope_set)\n    if False:",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M16-g2-non-v23-env",
        "scripts/g2.py",
        "    if not v23_file.is_file():\n        raise G2ConfigError(\"Entorno fuera de V23: falta la migración V23__judge_request_budget.sql.\")",
        "    if False:\n        raise G2ConfigError(\"Entorno fuera de V23: falta la migración V23__judge_request_budget.sql.\")",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M53-g2-verdict-observe-requires-assist",
        "scripts/g2.py",
        """) -> list[str]:
    if lookup:
        raise G2ConfigError("Activación de lookup prohibida: G2-B bloqueada hasta acordar e implementar JudgeOwnership.")
    if verdict_observe and not assist:
        raise G2ConfigError("--verdict-observe exige --assist, --g1-auth y alcance G1 passive_submission_verdict.")""",
        """) -> list[str]:
    if lookup:
        raise G2ConfigError("Activación de lookup prohibida: G2-B bloqueada hasta acordar e implementar JudgeOwnership.")
    if False:
        raise G2ConfigError("--verdict-observe exige --assist, --g1-auth y alcance G1 passive_submission_verdict.")""",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M54-g2-verdict-observe-requires-scope",
        "scripts/g2.py",
        "    if require_verdict_observe and G1_SCOPE_PASSIVE_VERDICT not in scope_set:",
        "    if False:",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M55-g2-verdict-observe-default-false",
        "scripts/g2.py",
        '            else "--retolab.judge.bridge-verdict-observe-enabled=false"',
        '            else "--retolab.judge.bridge-verdict-observe-enabled=true"',
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M56-g2-inspect-checks-verdict-observe",
        "scripts/g2.py",
        "            or bool(judge.get(\"verdictObserve\", False)) is not expected_verdict_observe",
        "            or False",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M59-g2-auto-submit-requires-chain",
        "scripts/g2.py",
        """    if auto_submit and not (assist and verdict_observe and background_tab):
        raise G2ConfigError(
            "--auto-submit exige --assist, --verdict-observe, --background-tab y los 7 alcances G1 de G2-A++."
        )
    cmd = [""",
        """    if False:
        raise G2ConfigError(
            "--auto-submit exige --assist, --verdict-observe, --background-tab y los 7 alcances G1 de G2-A++."
        )
    cmd = [""",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M60-g2-auto-submit-requires-scope",
        "scripts/g2.py",
        "    if require_auto_submit and G1_SCOPE_AUTO_SUBMIT not in scope_set:",
        "    if False:",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M61-g2-auto-submit-default-false",
        "scripts/g2.py",
        '            else "--retolab.judge.bridge-auto-submit-enabled=false"',
        '            else "--retolab.judge.bridge-auto-submit-enabled=true"',
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M62-g2-inspect-checks-auto-submit",
        "scripts/g2.py",
        "            or bool(judge.get(\"autoSubmit\", False)) is not expected_auto_submit",
        "            or False",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
    (
        "M103-g2-reject-json-nonstandard-constants",
        "scripts/g2.py",
        """            raw_bytes.decode("utf-8"),
            object_pairs_hook=_reject_duplicate_json_keys,
            parse_constant=_reject_nonstandard_json_constant,""",
        """            raw_bytes.decode("utf-8"),
            object_pairs_hook=_reject_duplicate_json_keys,
            parse_constant=None,""",
        ["python3", "-m", "unittest", "scripts/tests/test_g2.py"],
    ),
]

DESKTOP_MUTANTS = [
    (
        "M119-nm-manifest-reject-invalid-ext-id",
        "desktop/native_messaging.py",
        "        if not isinstance(raw, str) or not EXT_ID_RE.fullmatch(raw):",
        "        if not isinstance(raw, str):",
        ["python3", "-m", "unittest", "discover", "-s", "desktop", "-p", "test_native_messaging.py"],
    ),
    (
        "M120-nm-manifest-reject-unsafe-host-binary",
        "desktop/native_messaging.py",
        "    if not stat.S_ISREG(info.st_mode) or path.is_symlink():",
        "    if False:",
        ["python3", "-m", "unittest", "discover", "-s", "desktop", "-p", "test_native_messaging.py"],
    ),
    (
        "M139-nm-manifest-dir-reject-shared-group-write",
        "desktop/native_messaging.py",
        "        return _is_private_user_group(info.st_uid, info.st_gid) and not _has_posix_acl(fd)",
        "        return True",
        ["python3", "-m", "unittest", "discover", "-s", "desktop", "-p", "test_native_messaging.py"],
    ),
    (
        "M140-nm-manifest-dir-reject-posix-acl",
        "desktop/native_messaging.py",
        '        return "system.posix_acl_access" in listxattr(fd)',
        "        return False",
        ["python3", "-m", "unittest", "discover", "-s", "desktop", "-p", "test_native_messaging.py"],
    ),
    (
        "M121-tauri-policy-external-https-only",
        "desktop/tauri/crates/algora-policy/src/lib.rs",
        '    if parsed.scheme() != "https" {',
        "    if false {",
        ["cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml", "-p", "algora-policy", "--offline", "--locked"],
    ),
    (
        "M122-tauri-policy-external-host-allowlist",
        "desktop/tauri/crates/algora-policy/src/lib.rs",
        "            if normalized.is_empty() || !ALLOWED_EXTERNAL_HOSTS.contains(&normalized.as_str()) {",
        "            if normalized.is_empty() {",
        ["cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml", "-p", "algora-policy", "--offline", "--locked"],
    ),
    (
        "M123-tauri-policy-snap-wrapper-parent-check",
        "desktop/tauri/crates/algora-policy/src/lib.rs",
        '    path.parent() == Some(Path::new("/snap/bin")) && resolved == Path::new("/usr/bin/snap")',
        '    resolved == Path::new("/usr/bin/snap")',
        ["cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml", "-p", "algora-policy", "--offline", "--locked"],
    ),
    (
        "M124-tauri-policy-internal-origin-port-check",
        "desktop/tauri/crates/algora-policy/src/lib.rs",
        "        && url.port() == Some(allowed.port)",
        "        && true",
        ["cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml", "-p", "algora-policy", "--offline", "--locked"],
    ),
    (
        "M125-nm-host-hello-fail-closed-constraint",
        "desktop/tauri/crates/algora-bridge-host/src/lib.rs",
        "            if !has_constraint || !caller_ok || !allow_ok {",
        "            if !caller_ok || !allow_ok {",
        ["cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml", "-p", "algora-bridge-host", "--offline", "--locked"],
    ),
    (
        "M126-nm-host-socket-private-perms-check",
        "desktop/tauri/crates/algora-bridge-host/src/ipc.rs",
        """        if meta.permissions().mode() & 0o077 != 0 {
            return Err(IpcError::Security("permisos inseguros en socket".to_string()));
        }""",
        """        if false {
            return Err(IpcError::Security("permisos inseguros en socket".to_string()));
        }""",
        ["cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml", "-p", "algora-bridge-host", "--offline", "--locked"],
    ),
]


def all_other_mutants() -> list[tuple[str, str, str, str, list[str]]]:
    return EXTENSION_MUTANTS + CODEMIRROR_MUTANTS + G2_MUTANTS + DESKTOP_MUTANTS


def _resolve_command_test_file(root: Path, cmd: list[str] | tuple[str, ...]) -> Path | None:
    if "discover" in cmd and "-s" in cmd and "-p" in cmd:
        s_idx = cmd.index("-s")
        p_idx = cmd.index("-p")
        if s_idx + 1 < len(cmd) and p_idx + 1 < len(cmd):
            return root / cmd[s_idx + 1] / cmd[p_idx + 1]
    for token in cmd:
        if token.startswith("-"):
            continue
        if token.endswith((".mjs", ".js", ".ts", ".py", ".sh", ".toml")):
            return root / token
    return None


def validate_registry(
    root: Path,
    backend_mutants: list[tuple[str, str, str, str, str]],
    other_mutants: list[tuple[str, str, str, str, list[str]]],
    equivalent_mutants: tuple[tuple[str, str, str, str], ...] | list[tuple[str, str, str, str]] = (),
) -> dict[str, int]:
    """Valida dinámicamente el registro de mutantes sin constantes fijas de total."""
    active_entries = list(backend_mutants) + list(other_mutants)
    if not active_entries:
        raise RuntimeError("El registro de mutantes activos no puede estar vacío.")

    seen_ids: dict[int, str] = {}
    seen_names: set[str] = set()
    seen_patterns: set[tuple[str, str]] = set()
    file_cache: dict[str, str] = {}

    def read_source(rel_path: str) -> str:
        if rel_path not in file_cache:
            source_path = root / rel_path
            if not source_path.is_file():
                raise RuntimeError(f"Archivo objetivo inexistente: {rel_path}")
            file_cache[rel_path] = source_path.read_text(encoding="utf-8")
        return file_cache[rel_path]

    def register_identity(name: str) -> int:
        match = MUTANT_NAME_RE.match(name)
        if not match:
            raise RuntimeError(f"Identificador de mutante inválido: {name}")
        if name in seen_names:
            raise RuntimeError(f"Nombre de mutante duplicado: {name}")
        numeric_id = int(match.group(1))
        if numeric_id in seen_ids:
            raise RuntimeError(f"ID numérico duplicado M{numeric_id}: {seen_ids[numeric_id]} y {name}")
        seen_names.add(name)
        seen_ids[numeric_id] = name
        return numeric_id

    test_root = root / "backend" / "src" / "test"
    for name, rel_path, old, new, target in backend_mutants:
        register_identity(name)
        if not old or old == new:
            raise RuntimeError(f"Mutante {name}: patrón vacío o sin cambio (old == new).")
        pattern_key = (rel_path, old)
        if pattern_key in seen_patterns:
            raise RuntimeError(f"Mutante {name}: patrón duplicado en {rel_path}.")
        seen_patterns.add(pattern_key)
        count = read_source(rel_path).count(old)
        if count != 1:
            raise RuntimeError(f"Mutante {name}: coincidencia esperada=1, encontrada={count} en {rel_path}")
        cls_name, _, method = target.partition("#")
        matches = list(test_root.rglob(f"{cls_name}.java")) if test_root.is_dir() else []
        if len(matches) != 1:
            raise RuntimeError(f"Mutante {name}: clase de prueba no localizada inequívocamente: {cls_name}")
        if method:
            test_text = matches[0].read_text(encoding="utf-8")
            # Elimina comentarios // y /* */ sin tocar text blocks ni literales de cadena/char.
            uncommented = re.sub(
                r'("""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\')|//[^\n]*|/\*[\s\S]*?\*/',
                lambda m: m.group(1) if m.group(1) is not None else " ",
                test_text,
            )
            decl_re = rf"(?:^|[\s{{;])(?:(?:public|protected|private|static|final)\s+)*void\s+{re.escape(method)}\s*\("
            if not re.search(decl_re, uncommented):
                raise RuntimeError(f"Mutante {name}: método de prueba no encontrado: {target}")

    for name, rel_path, old, new, cmd in other_mutants:
        register_identity(name)
        if not old or old == new:
            raise RuntimeError(f"Mutante {name}: patrón vacío o sin cambio (old == new).")
        pattern_key = (rel_path, old)
        if pattern_key in seen_patterns:
            raise RuntimeError(f"Mutante {name}: patrón duplicado en {rel_path}.")
        seen_patterns.add(pattern_key)
        count = read_source(rel_path).count(old)
        if count != 1:
            raise RuntimeError(f"Mutante {name}: coincidencia esperada=1, encontrada={count} en {rel_path}")
        if not cmd:
            raise RuntimeError(f"Mutante {name}: comando de prueba vacío.")
        test_file = _resolve_command_test_file(root, cmd)
        if test_file is None or not test_file.is_file():
            raise RuntimeError(f"Mutante {name}: archivo de prueba inexistente para comando: {' '.join(cmd)}")

    for name, rel_path, pattern, justification in equivalent_mutants:
        register_identity(name)
        if not pattern:
            raise RuntimeError(f"Mutante equivalente {name}: patrón vacío.")
        pattern_key = (rel_path, pattern)
        if pattern_key in seen_patterns:
            raise RuntimeError(f"Mutante equivalente {name}: patrón duplicado en {rel_path}.")
        seen_patterns.add(pattern_key)
        if not isinstance(justification, str) or len(justification.strip()) < MIN_EQUIVALENT_JUSTIFICATION_LEN:
            raise RuntimeError(f"Mutante equivalente {name}: justificación insuficiente.")
        count = read_source(rel_path).count(pattern)
        if count != 1:
            raise RuntimeError(f"Mutante equivalente {name}: coincidencia esperada=1, encontrada={count} en {rel_path}")

    total_expected = len(active_entries) + len(equivalent_mutants)
    expected_ids = set(range(1, total_expected + 1))
    actual_ids = set(seen_ids.keys())
    if actual_ids != expected_ids:
        missing = sorted(expected_ids - actual_ids)
        extra = sorted(actual_ids - expected_ids)
        raise RuntimeError(f"Secuencia de mutantes no contigua (faltan={missing}, sobran={extra}).")

    return {
        "active": len(active_entries),
        "equivalent": len(equivalent_mutants),
        "total": total_expected,
        "unique_patterns": len(seen_patterns),
    }


def classify_non_maven_result(cmd: list[str] | tuple[str, ...], returncode: int, output: str) -> str:
    """Distingue supervivencia, fallo de aserción verificable y fallo de infraestructura."""
    if returncode == 0:
        return "SURVIVED"
    tool = Path(cmd[0]).name if cmd else ""
    if tool == "cargo":
        if re.search(
            r"^(?:error\[E\d+\]|error:\s+could not compile|error:\s+aborting due to)",
            output,
            re.MULTILINE,
        ):
            return "INFRA_ERROR"
        if returncode != 101:
            return "INFRA_ERROR"
        non_assertion_panic = re.search(
            r"called `(?:Option|Result)::unwrap\(\)`|index out of bounds|not yet implemented"
            r"|attempt to .+ with overflow|attempt to divide by zero|explicit panic",
            output,
        )
        if non_assertion_panic:
            return "INFRA_ERROR"
        failed_result = re.search(r"^test result: FAILED\.", output, re.MULTILINE)
        assertion = re.search(r"(?:assertion .*failed|assert_eq|assert_ne|panicked at)", output)
        return "DETECTED" if (failed_result and assertion) else "INFRA_ERROR"
    if returncode != 1:
        return "INFRA_ERROR"
    is_python = tool.startswith("python")
    if is_python:
        fatal = re.search(
            r"^(?:SyntaxError|ImportError|ModuleNotFoundError|IndentationError|NameError|TypeError):"
            r"|^ERROR:\s"
            r"|FAILED\s*\([^)]*\berrors=[1-9]\d*",
            output,
            re.MULTILINE,
        )
        if fatal:
            return "INFRA_ERROR"
        assertion = re.search(r"^AssertionError(?::|$)", output, re.MULTILINE)
        return "DETECTED" if assertion else "INFRA_ERROR"
    fatal = re.search(
        r"^\s*(?:SyntaxError|ReferenceError|RangeError|TypeError)(?:\s*\[[^\]]+\])?:|\bERR_MODULE_NOT_FOUND\b",
        output,
        re.MULTILINE,
    )
    if fatal:
        return "INFRA_ERROR"
    if "--test" in cmd:
        assertion = re.search(
            r"^\s*(?:AssertionError\s*\[ERR_ASSERTION\]:|code:\s*'ERR_ASSERTION')",
            output,
            re.MULTILINE,
        )
    else:
        assertion = re.search(
            r"^\s*(?:AssertionError(?:\s*\[ERR_ASSERTION\])?:|code:\s*'ERR_ASSERTION')",
            output,
            re.MULTILINE,
        )
    return "DETECTED" if assertion else "INFRA_ERROR"


def extract_archive(ref: str, dest: Path) -> None:
    archive = subprocess.check_output(["git", "archive", ref, "backend", "extension", "scripts", "desktop", "LICENSE"])
    subprocess.run(["tar", "-x", "-C", str(dest)], input=archive, check=True)


def run_maven_test(backend_dir: Path, target: str, env: dict[str, str],
                   evidence: Path | None = None) -> list[str]:
    cls, _, method = target.partition("#")
    report = backend_dir / "target" / "surefire-reports" / f"TEST-es.retolab.{cls}.xml"
    report.unlink(missing_ok=True)
    proc = subprocess.run(
        ["./mvnw", "-B", "-ntp", f"-Dtest={target}", "test"],
        cwd=backend_dir,
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )
    if evidence is not None:
        evidence.with_suffix(".log").write_text(proc.stdout, encoding="utf-8")
        if report.exists():
            shutil.copyfile(report, evidence.with_suffix(".xml"))
    if not report.exists():
        print(proc.stdout[-3000:], file=sys.stderr)
        raise RuntimeError(f"No se generó informe Surefire para {target}")
    return parse_surefire_report(report, proc.returncode, target, method, proc.stdout)


def parse_surefire_report(
    report: Path,
    returncode: int,
    target: str,
    method: str = "",
    output: str = "",
) -> list[str]:
    """Separa fallos de aserción reales de errores de compilación/infraestructura en Surefire."""
    root = ET.parse(report).getroot()
    if root.get("errors") != "0" or root.get("skipped") != "0":
        if output:
            print(output[-3000:], file=sys.stderr)
        raise RuntimeError(
            f"Errores o pruebas omitidas en {target}: errors={root.get('errors')} skipped={root.get('skipped')}"
        )
    failures = []
    for tc in root.findall("testcase"):
        failure = tc.find("failure")
        if failure is not None:
            ftype = (failure.get("type") or "").strip()
            if not ftype:
                raise RuntimeError(
                    f"Fallo sin tipo explícito (fail-closed) en {target}#{tc.get('name')}"
                )
            if any(tok in ftype for tok in ("Error", "Exception")) and not (
                "Assertion" in ftype or "ComparisonFailure" in ftype or "MultipleFailuresError" in ftype
            ):
                raise RuntimeError(
                    f"Fallo no asertivo (infraestructura/excepción) en {target}#{tc.get('name')}: {ftype}"
                )
            failures.append(tc.get("name"))
    if bool(failures) != bool(returncode):
        if output:
            print(output[-2000:], file=sys.stderr)
        raise RuntimeError(f"Estado inconsistente en {target}: rc={returncode} failures={failures}")
    if method and failures and not all(f == method or f.startswith(f"{method}(") for f in failures):
        raise RuntimeError(f"Fallo inesperado para {target}: {failures}")
    return failures


def main() -> int:
    parser = argparse.ArgumentParser(description="Verifica la suite permanente de mutantes sobre git archive HEAD.")
    parser.add_argument("--ref", default="HEAD", help="Referencia Git a archivar (por defecto: HEAD)")
    parser.add_argument("--evidence-dir", type=Path, help="Directorio nuevo para conservar informes y salidas")
    parser.add_argument(
        "--preflight-only",
        action="store_true",
        help="Valida integridad del registro de mutantes contra el árbol de trabajo (o --ref si no es HEAD).",
    )
    args = parser.parse_args()

    repo_root = Path(
        subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip()
    )
    other_mutants = all_other_mutants()

    if args.preflight_only:
        if args.ref == "HEAD":
            summary = validate_registry(repo_root, BACKEND_MUTANTS, other_mutants, EQUIVALENT_MUTANTS)
        else:
            sha = subprocess.check_output(["git", "rev-parse", args.ref], cwd=repo_root, text=True).strip()
            with tempfile.TemporaryDirectory(prefix="algora-mutants-preflight-") as tmp:
                root = Path(tmp)
                extract_archive(sha, root)
                summary = validate_registry(root, BACKEND_MUTANTS, other_mutants, EQUIVALENT_MUTANTS)
        print(
            f"PREFLIGHT PASS: {summary['active']} active, {summary['equivalent']} equivalent, "
            f"sequence 1..{summary['total']}, {summary['unique_patterns']}/{summary['total']} unique patterns",
            flush=True,
        )
        return 0

    sha = subprocess.check_output(["git", "rev-parse", args.ref], cwd=repo_root, text=True).strip()
    evidence = args.evidence_dir
    if evidence is not None:
        evidence.mkdir(parents=True, mode=0o700)
        (evidence / "commit.txt").write_text(sha + "\n", encoding="utf-8")
    env = {
        k: os.environ[k]
        for k in ("PATH", "HOME", "DOCKER_HOST", "TESTCONTAINERS_RYUK_DISABLED", "ALGORA_PLAYWRIGHT_PATH")
        if k in os.environ
    }
    cargo_bin = Path.home() / ".cargo" / "bin"
    if cargo_bin.is_dir():
        env["PATH"] = f"{cargo_bin}:{env.get('PATH', '')}"
    if "ALGORA_PLAYWRIGHT_PATH" not in env:
        default_pw = repo_root / "frontend" / "node_modules" / "playwright"
        if default_pw.exists():
            env["ALGORA_PLAYWRIGHT_PATH"] = str(default_pw)

    print(f"Extrayendo {args.ref} ({sha}) en directorio temporal...")
    with tempfile.TemporaryDirectory(prefix="algora-mutants-") as tmp:
        root = Path(tmp)
        extract_archive(sha, root)
        env["CARGO_TARGET_DIR"] = str(root / "desktop" / "tauri" / "target")
        backend_dir = root / "backend"
        summary = validate_registry(root, BACKEND_MUTANTS, other_mutants, EQUIVALENT_MUTANTS)
        print(
            f"PATTERNS PASS: {summary['active']} active, {summary['equivalent']} equivalent, "
            f"sequence 1..{summary['total']}, {summary['unique_patterns']}/{summary['total']} unique patterns",
            flush=True,
        )

        # Línea base limpia (backend + extensión + lanzador G2 + escritorio/Rust).
        for base_cls in (
            "JudgeAuditRegressionTest",
            "ImporterSourceLimitTest",
            "JudgeBridgeSecurityTest",
            "JudgeBridgeApiTest",
            "JudgeBridgeSessionIsolationTest",
            "JudgeG2BReceiptAndPollingTest",
            "JudgeG2APlusVerdictObserveTest",
            "JudgeG2APlusPlusCapabilitiesTest",
            "JudgeG2APlusPlusAutoSubmitTest",
            "JudgeStateIntegrityRemediationTest",
            "DesktopBrowserServiceTest",
            "BridgeControlSocketServerTest",
        ):
            base_failures = run_maven_test(backend_dir, base_cls, env,
                                           evidence / f"baseline-{base_cls}" if evidence else None)
            if base_failures:
                print(f"ERROR: la línea base backend ({base_cls}) falló: {base_failures}", file=sys.stderr)
                return 1
        for index, (label, base_cmd) in enumerate((
            ("pairing-lock.test.mjs", ["node", "--test", "extension/tests/pairing-lock.test.mjs"]),
            ("protocol.test.mjs", ["node", "--test", "extension/tests/protocol.test.mjs"]),
            ("native-messaging-lifecycle.test.mjs", ["node", "--test", "extension/tests/native-messaging-lifecycle.test.mjs"]),
            ("g2a-plus-verdict.spec.mjs --dom-only", ["node", "extension/tests/g2a-plus-verdict.spec.mjs", "--dom-only"]),
            ("test_g2.py", ["python3", "-m", "unittest", "scripts/tests/test_g2.py"]),
            ("codemirror3-contract.spec.mjs --chromium-only", ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"]),
            ("test_native_messaging.py", ["python3", "-m", "unittest", "discover", "-s", "desktop", "-p", "test_native_messaging.py"]),
            ("test_autonomous_shell.py", ["python3", "-m", "unittest", "discover", "-s", "desktop", "-p", "test_autonomous_shell.py"]),
            ("cargo test algora-policy + algora-bridge-host", [
                "cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml",
                "-p", "algora-policy", "-p", "algora-bridge-host", "--offline", "--locked",
            ]),
        ), start=1):
            base_proc = subprocess.run(
                base_cmd,
                cwd=root,
                env=env,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
            )
            if evidence:
                (evidence / f"baseline-{index}.log").write_text(base_proc.stdout, encoding="utf-8")
            if base_proc.returncode != 0:
                print(base_proc.stdout[-2000:], file=sys.stderr)
                print(f"ERROR: la línea base ({label}) falló.", file=sys.stderr)
                return 1
        print("BASELINE PASS: 12 suites Maven + pairing-lock + protocol + native-messaging-lifecycle + g2a-plus-verdict(--dom-only) + test_g2 + codemirror3-contract + test_native_messaging + test_autonomous_shell + cargo(policy,bridge-host)")

        detected = 0
        total = summary["active"]

        for name, rel_path, old, new, target in BACKEND_MUTANTS:
            path = root / rel_path
            original = path.read_text(encoding="utf-8")
            try:
                path.write_text(original.replace(old, new, 1), encoding="utf-8")
                failures = run_maven_test(backend_dir, target, env, evidence / name if evidence else None)
                if not failures:
                    print(f"SURVIVED {name}: {target} pasó con la mutación", file=sys.stderr)
                    return 1
                detected += 1
                print(f"DETECTED {name} ({target} -> {failures})", flush=True)
            finally:
                path.write_text(original, encoding="utf-8")

        for name, rel_path, old, new, cmd in other_mutants:
            path = root / rel_path
            original = path.read_text(encoding="utf-8")
            try:
                path.write_text(original.replace(old, new, 1), encoding="utf-8")
                proc = subprocess.run(
                    cmd,
                    cwd=root,
                    env=env,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    text=True,
                )
                if evidence:
                    (evidence / f"{name}.log").write_text(proc.stdout, encoding="utf-8")
                status = classify_non_maven_result(cmd, proc.returncode, proc.stdout)
                if status == "SURVIVED":
                    print(f"SURVIVED {name}: {' '.join(cmd)} pasó con la mutación", file=sys.stderr)
                    return 1
                if status == "INFRA_ERROR":
                    print(proc.stdout[-3000:], file=sys.stderr)
                    raise RuntimeError(f"{name}: salida sin fallo de aserción verificable (rc={proc.returncode})")
                detected += 1
                print(f"DETECTED {name} ({' '.join(cmd)} -> exit {proc.returncode})", flush=True)
            finally:
                path.write_text(original, encoding="utf-8")

    print(
        f"SUMMARY: {detected}/{total} mutantes activos detectados "
        f"({summary['equivalent']} equivalentes documentados) sobre {sha}"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
