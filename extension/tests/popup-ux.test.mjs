import test from 'node:test';
import assert from 'node:assert/strict';

import {
  describeError,
  formatChangeReportLabel,
  formatLanguageLabel,
  formatObservedErrorNotice,
  formatRemainingSession,
  formatShortHash,
} from '../src/popup_messages.js';

const KNOWN_CODES = [
  'STORAGE_ACCESS_LEVEL_FAILED',
  'STORAGE_ACCESS_LEVEL_UNAVAILABLE',
  'BRIDGE_UNREACHABLE',
  'BRIDGE_TIMEOUT',
  'SESSION_CLEARED',
  'NOT_PAIRED',
  'INVALID_PAIRING_CODE',
  'INVALID_PAIR_PAYLOAD',
  'UNLINK_UNCONFIRMED',
  'BRIDGE_ORIGIN_MISMATCH',
  'TAB_NOT_FORM_READY',
  'MISSING_DOCUMENT_ID',
  'INTENT_ALREADY_HANDLED_FOR_TAB',
  'PENDING_INTENT_MISMATCH',
  'PAIR_EPOCH_MISMATCH',
  'INVALID_CLAIMED_INTENT',
  'RESPONSE_TOO_LARGE',
  'REQUEST_BODY_TOO_LARGE',
  'INVALID_BRIDGE_RESPONSE',
  'DISCLOSURE_REQUIRED',
  'DOCUMENT_CHANGED_AFTER_CLAIM',
  'DELIVERY_FAILED_CLAIM_NOT_RETRIED',
  'DIGEST_MISMATCH',
  'FILE_INPUT_OCCUPIED',
  'AMBIGUOUS_LANGUAGE_OPTION',
  'LANGUAGE_OPTION_NOT_FOUND',
  'FILL_REJECTED',
  'FILL_ABORTED',
  'FILL_IN_PROGRESS',
  'FILL_ERROR',
  'EMPTY_SOURCE_CODE',
  'SOURCE_CODE_TOO_LARGE',
  'PROBLEM_ID_MISMATCH',
  'PROBLEM_ID_URL_MISMATCH',
  'NAVIGATION_EPOCH_MISMATCH',
  'DOCUMENT_CORRELATION_NOT_FOUND',
  'REMOTE_ID_URL_MISMATCH',
  'LOGIN_REQUIRED',
  'CHALLENGE_DETECTED',
  'UNKNOWN_FORM',
  'INVALID_URL',
  'HTTPS_REQUIRED',
  'INVALID_HOST',
  'INVALID_PORT',
  'INTERNAL_ERROR',
  'reclamo_rechazado',
  'integridad_codigo',
  'no_autorizado',
  'extension_no_autorizada',
  'puente_desactivado',
  'demasiadas_solicitudes',
  'limite_nonces',
  'nonce_repetido',
  'perfil_cambiado',
  'espacio_cambiado',
  'tamano',
  'formato',
  'origen_invalido',
  'cabecera_puente',
  'metodo_no_permitido',
  'ruta_invalida',
  'solo_puente',
];

test('describeError traduce todos los códigos conocidos al español sin códigos crudos ni falsas garantías', () => {
  for (const code of KNOWN_CODES) {
    const msg = describeError(code);
    assert.equal(typeof msg, 'string', `${code} debe devolver texto`);
    assert.ok(msg.length >= 16, `${code} debe ofrecer un mensaje accionable: "${msg}"`);
    assert.equal(msg.includes(code), false, `${code} no debe aparecer crudo en: "${msg}"`);
    assert.equal(/PROBADO|JUEZ_OFICIAL/i.test(msg), false, `${code} no debe afirmar veredicto oficial`);
  }
});

test('describeError maneja códigos desconocidos o vacíos con respaldo D+', () => {
  const unknown = describeError('ALGO_NUEVO_999');
  assert.match(unknown, /D\+/);
  assert.match(unknown, /ALGO_NUEVO_999/);
  const longCode = 'X'.repeat(120);
  const longMsg = describeError(longCode);
  assert.equal(longMsg.includes(longCode), false, 'El código desconocido debe acotarse a 64 caracteres');
  assert.match(longMsg, /…/);
  const empty = describeError('');
  assert.match(empty, /D\+/);
});

test('formatLanguageLabel muestra nombres legibles Java, C y C++', () => {
  assert.equal(formatLanguageLabel('JAVA'), 'Java');
  assert.equal(formatLanguageLabel('C'), 'C');
  assert.equal(formatLanguageLabel('CPP'), 'C++');
  assert.equal(formatLanguageLabel('OTHER'), '—');
  assert.equal(formatLanguageLabel(null), '—');
});

test('formatShortHash recorta únicamente huellas SHA-256 válidas de 64 caracteres hex', () => {
  const valid = 'A3B4C5D6E7F8091A2B3C4D5E6F708192A3B4C5D6E7F8091A2B3C4D5E6F708192';
  assert.equal(formatShortHash(valid), 'a3b4c5d6e7f8');
  assert.equal(formatShortHash('no-es-hash'), null);
  assert.equal(formatShortHash('abcd'), null);
  assert.equal(formatShortHash(undefined), null);
});

test('formatObservedErrorNotice incluye causa traducida, ID remoto y recuperación manual', () => {
  assert.equal(formatObservedErrorNotice(null, '123'), null);
  const notice = formatObservedErrorNotice('reclamo_rechazado', '987654');
  assert.ok(notice);
  assert.match(notice.title, /registrar el envío/i);
  assert.equal(notice.detail.includes('reclamo_rechazado'), false);
  assert.match(notice.detail, /987654/);
  assert.match(notice.recovery, /Confirmar AC/);
  assert.match(notice.recovery, /D\+/);
  const withoutId = formatObservedErrorNotice('reclamo_rechazado', null);
  assert.ok(withoutId);
  assert.equal(withoutId.detail.includes('#'), false);
  assert.equal(withoutId.detail.includes('reclamo_rechazado'), false);
  assert.match(withoutId.recovery, /Confirmar AC/);
});

test('formatChangeReportLabel traduce los informes diagnósticos sin afirmar prueba oficial', () => {
  assert.match(formatChangeReportLabel('UNCHANGED'), /Sin cambios detectados/i);
  assert.match(formatChangeReportLabel('CHANGED'), /Modificado/i);
  assert.match(formatChangeReportLabel('UNKNOWN'), /No verificable/i);
  assert.equal(formatChangeReportLabel(null), null);
});

test('formatRemainingSession devuelve tiempo restante legible en español', () => {
  const now = Date.parse('2026-12-24T12:00:00Z');
  assert.equal(formatRemainingSession(null, now), null);
  assert.equal(formatRemainingSession('fecha-mala', now), null);
  assert.equal(formatRemainingSession('2026-12-24T11:59:59Z', now), 'Sesión caducada');
  assert.equal(formatRemainingSession('2026-12-24T12:00:45Z', now), 'Menos de 1 min');
  assert.equal(formatRemainingSession('2026-12-24T12:18:00Z', now), '18 min');
  assert.equal(formatRemainingSession('2026-12-24T13:05:00Z', now), '1 h 5 min');
});
