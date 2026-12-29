#!/usr/bin/env python3
"""Ejecuta la suite permanente de mutantes (M1-M74) sobre una copia limpia de git archive HEAD.

No modifica el árbol de trabajo ni el repositorio. Comprueba primero que la línea base
pasa sin fallos y después que cada mutante es detectado por su prueba objetivo.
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
]

CODEMIRROR_MUTANTS = [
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
]


def extract_archive(ref: str, dest: Path) -> None:
    archive = subprocess.check_output(["git", "archive", ref, "backend", "extension", "scripts"])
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
    root = ET.parse(report).getroot()
    if root.get("errors") != "0" or root.get("skipped") != "0":
        print(proc.stdout[-3000:], file=sys.stderr)
        raise RuntimeError(
            f"Errores o pruebas omitidas en {target}: errors={root.get('errors')} skipped={root.get('skipped')}"
        )
    failures = [
        tc.get("name")
        for tc in root.findall("testcase")
        if tc.find("failure") is not None
    ]
    if bool(failures) != bool(proc.returncode):
        print(proc.stdout[-2000:], file=sys.stderr)
        raise RuntimeError(f"Estado inconsistente en {target}: rc={proc.returncode} failures={failures}")
    if method and failures and not all(f == method or f.startswith(f"{method}(") for f in failures):
        raise RuntimeError(f"Fallo inesperado para {target}: {failures}")
    return failures


def main() -> int:
    parser = argparse.ArgumentParser(description="Verifica la suite permanente de mutantes sobre git archive HEAD.")
    parser.add_argument("--ref", default="HEAD", help="Referencia Git a archivar (por defecto: HEAD)")
    parser.add_argument("--evidence-dir", type=Path, help="Directorio nuevo para conservar informes y salidas")
    args = parser.parse_args()

    repo_root = Path(
        subprocess.check_output(["git", "rev-parse", "--show-toplevel"], text=True).strip()
    )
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
    if "ALGORA_PLAYWRIGHT_PATH" not in env:
        default_pw = repo_root / "frontend" / "node_modules" / "playwright"
        if default_pw.exists():
            env["ALGORA_PLAYWRIGHT_PATH"] = str(default_pw)

    print(f"Extrayendo {args.ref} ({sha}) en directorio temporal...")
    with tempfile.TemporaryDirectory(prefix="algora-mutants-") as tmp:
        root = Path(tmp)
        extract_archive(sha, root)
        backend_dir = root / "backend"
        mutants = BACKEND_MUTANTS + EXTENSION_MUTANTS + CODEMIRROR_MUTANTS + G2_MUTANTS
        ids = {int(name.split("-", 1)[0][1:]) for name, *_ in mutants}
        patterns = {(path, old) for _, path, old, _, _ in mutants}
        if len(mutants) != 72 or ids != set(range(1, 73)) or len(patterns) != 72:
            raise RuntimeError("Se esperaban exactamente los 72 identificadores y patrones únicos.")
        for name, rel_path, old, _, _ in mutants:
            count = (root / rel_path).read_text(encoding="utf-8").count(old)
            if count != 1:
                raise RuntimeError(f"Mutante {name}: coincidencia esperada=1, encontrada={count} en {rel_path}")
        print("PATTERNS PASS: 72/72", flush=True)

        # Línea base limpia (backend + extensión + lanzador G2).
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
        ):
            base_failures = run_maven_test(backend_dir, base_cls, env,
                                           evidence / f"baseline-{base_cls}" if evidence else None)
            if base_failures:
                print(f"ERROR: la línea base backend ({base_cls}) falló: {base_failures}", file=sys.stderr)
                return 1
        for index, (label, base_cmd) in enumerate((
            ("pairing-lock.test.mjs", ["node", "--test", "extension/tests/pairing-lock.test.mjs"]),
            ("protocol.test.mjs", ["node", "--test", "extension/tests/protocol.test.mjs"]),
            ("g2a-plus-verdict.spec.mjs --dom-only", ["node", "extension/tests/g2a-plus-verdict.spec.mjs", "--dom-only"]),
            ("test_g2.py", ["python3", "-m", "unittest", "scripts/tests/test_g2.py"]),
            ("codemirror3-contract.spec.mjs --chromium-only", ["node", "extension/tests/codemirror3-contract.spec.mjs", "--chromium-only"]),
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
        print("BASELINE PASS: 9 suites Maven + pairing-lock + protocol + g2a-plus-verdict(--dom-only) + test_g2 + codemirror3-contract")

        detected = 0
        total = len(BACKEND_MUTANTS) + len(EXTENSION_MUTANTS) + len(CODEMIRROR_MUTANTS) + len(G2_MUTANTS)

        for name, rel_path, old, new, target in BACKEND_MUTANTS:
            path = root / rel_path
            original = path.read_text(encoding="utf-8")
            count = original.count(old)
            if count != 1:
                raise RuntimeError(f"Mutante {name}: coincidencia esperada=1, encontrada={count} en {rel_path}")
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

        for name, rel_path, old, new, cmd in EXTENSION_MUTANTS + CODEMIRROR_MUTANTS + G2_MUTANTS:
            path = root / rel_path
            original = path.read_text(encoding="utf-8")
            count = original.count(old)
            if count != 1:
                raise RuntimeError(f"Mutante {name}: coincidencia esperada=1, encontrada={count} en {rel_path}")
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
                if proc.returncode == 0:
                    print(f"SURVIVED {name}: {' '.join(cmd)} pasó con la mutación", file=sys.stderr)
                    return 1
                assertion = (
                    re.search(r"^AssertionError:", proc.stdout, re.MULTILINE)
                    if cmd[0] == "python3"
                    else re.search(r"\b(?:ERR_ASSERTION|AssertionError)\b", proc.stdout)
                )
                if proc.returncode != 1 or not assertion:
                    print(proc.stdout[-3000:], file=sys.stderr)
                    raise RuntimeError(f"{name}: salida sin fallo de aserción verificable (rc={proc.returncode})")
                detected += 1
                print(f"DETECTED {name} ({' '.join(cmd)} -> exit {proc.returncode})", flush=True)
            finally:
                path.write_text(original, encoding="utf-8")

    print(f"SUMMARY: {detected}/{total} mutantes detectados sobre {sha}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
