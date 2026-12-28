/**
 * Mensajes y formateo en español para el popup de Algora Judge Bridge.
 * Módulo puro sin acceso al DOM ni a las APIs de Chrome.
 */

const SHA256_HEX_RE = /^[0-9a-f]{64}$/i;

const LANGUAGE_LABELS = Object.freeze({
  JAVA: 'Java',
  C: 'C',
  CPP: 'C++',
});

const CHANGE_REPORT_LABELS = Object.freeze({
  UNCHANGED: 'Sin cambios detectados respecto al texto preparado',
  CHANGED: 'Modificado manualmente antes o durante el envío',
  UNKNOWN: 'No verificable desde esta página',
});

const ERROR_MESSAGES = Object.freeze({
  // Almacenamiento y configuración de la extensión
  STORAGE_ACCESS_LEVEL_FAILED:
    'No se pudo proteger la memoria de sesión de la extensión. La operación quedó bloqueada; reinicia el navegador o reinstala la extensión.',
  STORAGE_ACCESS_LEVEL_UNAVAILABLE:
    'Este navegador no ofrece el nivel de aislamiento requerido para la sesión. Usa Chrome o Brave actualizados o el flujo manual D+.',
  INVALID_HOST_PERMISSIONS:
    'Los permisos del paquete no coinciden con el puerto local esperado. Reinstala el perfil correcto (nativo o portátil).',
  INVALID_BRIDGE_ORIGIN:
    'La dirección del puente local no es válida. Verifica si instalaste la edición nativa (:8741) o la portátil (:18741).',
  UNAPPROVED_BRIDGE_ORIGIN:
    'Este paquete apunta a un origen local no aprobado. Reinstala la edición oficial de Algora Judge Bridge.',
  INVALID_CONTENT_SCRIPTS:
    'La configuración de scripts de página no es válida. Reinstala la extensión desde el paquete oficial.',
  INVALID_CONTENT_SCRIPT_MATCHES:
    'Los patrones de página permitidos no coinciden con lo esperado. Reinstala la extensión desde el paquete oficial.',
  INVALID_JUDGE_ORIGIN:
    'El origen configurado para el juez no es seguro. Usa el flujo manual D+ en Algora.',

  // Comunicación con el puente local
  BRIDGE_UNREACHABLE:
    'No se pudo conectar con Algora en este equipo. Comprueba que la aplicación esté abierta y que hayas instalado el perfil correcto (nativo o portátil).',
  BRIDGE_TIMEOUT:
    'El puente local tardó demasiado en responder. Espera unos segundos y vuelve a intentarlo; si persiste, usa el flujo manual D+.',
  BRIDGE_ORIGIN_MISMATCH:
    'La sesión guardada pertenece a otro puerto local. Desvincula y vuelve a emparejar con un código nuevo.',
  REQUEST_BODY_TOO_LARGE:
    'La solicitud superó el tamaño máximo permitido por el puente local.',
  RESPONSE_TOO_LARGE:
    'La respuesta del puente superó el tamaño máximo permitido. Operación cancelada por seguridad.',
  INVALID_BRIDGE_RESPONSE:
    'El puente local devolvió una respuesta inesperada. Actualiza la página o usa el flujo manual D+.',

  // Sesión y emparejamiento
  SESSION_CLEARED:
    'La sesión caducó o fue rechazada por Algora. Se limpió la memoria local; genera un código nuevo en Ajustes para volver a vincular.',
  NOT_PAIRED:
    'La extensión no está vinculada. Genera un código en Ajustes → Juez oficial y pégalo arriba.',
  INVALID_PAIRING_CODE:
    'El código de emparejamiento no es válido, caducó (90 s) o ya se utilizó. Genera uno nuevo en Ajustes.',
  INVALID_PAIR_PAYLOAD:
    'La respuesta de emparejamiento llegó incompleta. Genera un código nuevo en Ajustes y vuelve a intentarlo.',
  UNLINK_UNCONFIRMED:
    'Se eliminó la sesión local en este navegador, pero Algora no confirmó la revocación. No se reintentará automáticamente; compruébalo y revócalo manualmente en Ajustes → Juez oficial.',
  PAIR_EPOCH_MISMATCH:
    'La sesión cambió durante la operación. Entrega cancelada para evitar mezclar intentos; vuelve a vincular si hace falta.',
  INVALID_CLAIMED_INTENT:
    'El intento recibido del puente no superó la validación de seguridad. No se rellenó el formulario; usa el flujo manual D+.',

  // Preparación y entrega del formulario
  TAB_NOT_FORM_READY:
    'Esta pestaña no muestra un formulario de envío listo. Abre la página de envío del problema o recárgala si ya estaba abierta.',
  MISSING_DOCUMENT_ID:
    'No se pudo identificar de forma única esta pestaña. Recarga la página de envío e inténtalo de nuevo.',
  INTENT_ALREADY_HANDLED_FOR_TAB:
    'Este intento ya fue gestionado en esta pestaña. Para un nuevo envío, prepáralo de nuevo desde Algora.',
  PENDING_INTENT_MISMATCH:
    'El intento pendiente corresponde a otro problema distinto al de esta pestaña. No se consumió el intento.',
  DISCLOSURE_REQUIRED:
    'Marca la casilla de confirmación tras leer el aviso antes de preparar el formulario.',
  DOCUMENT_CHANGED_AFTER_CLAIM:
    'La página cambió mientras se preparaba el intento. Por seguridad no se reintentará automáticamente; prepara un nuevo intento o usa D+.',
  DELIVERY_FAILED_CLAIM_NOT_RETRIED:
    'No se pudo entregar el código al formulario. El intento consumido no se reintentará automáticamente; usa el flujo manual D+ o prepara uno nuevo.',
  DIGEST_MISMATCH:
    'La huella de integridad del código no coincide. Se canceló la preparación por seguridad; vuelve a preparar el intento en Algora.',
  FILE_INPUT_OCCUPIED:
    'El formulario ya tiene un archivo adjunto seleccionado. Quítalo o recarga la página antes de preparar el código en el editor.',
  AMBIGUOUS_LANGUAGE_OPTION:
    'El selector de lenguaje del juez tiene varias opciones ambiguas. Selecciona el lenguaje manualmente o usa el flujo D+.',
  LANGUAGE_OPTION_NOT_FOUND:
    'No se encontró la opción correspondiente a este lenguaje en el formulario del juez. Selecciónala manualmente o usa D+.',
  FILL_REJECTED:
    'La página del juez rechazó la preparación automática del formulario. Usa copiar y pegar o el flujo manual D+.',
  FILL_ABORTED:
    'El formulario cambió o se invalidó durante la preparación asistida. Se abortó por seguridad; prepara un nuevo intento o usa el flujo manual D+.',
  FILL_IN_PROGRESS:
    'Ya hay una preparación asistida en curso en esta pestaña. Espera un instante antes de intentarlo de nuevo.',
  FILL_ERROR:
    'Ocurrió un fallo inesperado al rellenar el formulario. No se envió nada; recarga la página o usa el flujo manual D+.',
  INVALID_FILL_KEYS:
    'El mensaje interno de preparación contenía campos inesperados. Operación cancelada por seguridad.',
  INVALID_INTENT_ID:
    'El identificador del intento no tiene un formato válido. Prepara un nuevo intento desde Algora.',
  INVALID_LANGUAGE:
    'El lenguaje del intento no está soportado (solo Java, C o C++).',
  EMPTY_SOURCE_CODE:
    'El intento recibido no contiene código fuente. Guarda una revisión con código en Algora antes de prepararlo.',
  SOURCE_CODE_TOO_LARGE:
    'El código supera el tamaño máximo permitido para la preparación automática. Envíalo manualmente con D+.',
  INVALID_SHA256:
    'La huella de integridad recibida no es válida. Prepara un nuevo intento desde Algora.',
  PROBLEM_ID_MISMATCH:
    'El número de problema del intento no coincide con el formulario abierto. No se rellenó nada.',
  PROBLEM_ID_URL_MISMATCH:
    'El número de problema detectado no coincide con la dirección de la pestaña. Recarga la página de envío.',
  NAVIGATION_EPOCH_MISMATCH:
    'La página se recargó o cambió durante la entrega. Vuelve a comprobar el estado antes de reintentar.',
  DOCUMENT_CORRELATION_NOT_FOUND:
    'No se encontró la correlación de esta pestaña con un envío preparado previamente. Puedes registrarlo manualmente con Confirmar AC o D+.',
  REMOTE_ID_URL_MISMATCH:
    'El identificador de envío detectado no coincide con la dirección de la página. Revisa el resultado manualmente en Algora.',

  // Clasificación de página y URL
  LOGIN_REQUIRED:
    'El juez requiere iniciar sesión manualmente. Hazlo en la pestaña y vuelve a abrir la extensión.',
  CHALLENGE_DETECTED:
    'Se detectó una verificación anti-bot en el sitio del juez. Resuélvela tú mismo en la pestaña o usa el flujo manual D+.',
  UNKNOWN_FORM:
    'No se reconoce de forma inequívoca el formulario de envío en esta página. Usa el flujo manual D+ en Algora.',
  INVALID_URL:
    'La dirección de la pestaña no tiene un formato válido para el puente.',
  UNSAFE_URL_CHARS:
    'La dirección contiene caracteres no permitidos por seguridad.',
  FRAGMENT_NOT_ALLOWED:
    'La dirección contiene un fragmento no admitido para verificar el formulario.',
  URL_PARSE_ERROR:
    'No se pudo interpretar la dirección de la pestaña actual.',
  CREDENTIALS_NOT_ALLOWED:
    'La dirección contiene credenciales incrustadas y fue bloqueada por seguridad.',
  HTTPS_REQUIRED:
    'Por seguridad solo se admiten páginas del juez servidas sobre HTTPS.',
  INVALID_HOST:
    'Esta pestaña no pertenece al dominio esperado del juez.',
  INVALID_PORT:
    'La dirección usa un puerto no permitido.',
  INVALID_ALLOWED_ORIGIN:
    'La configuración interna del origen permitido no es válida.',
  ORIGIN_MISMATCH:
    'El origen de la pestaña no coincide con el del juez configurado.',
  INVALID_PATH:
    'Esta ruta de la página no es compatible con la preparación asistida.',
  INVALID_QUERY:
    'Los parámetros de la dirección no coinciden con los esperados.',
  INVALID_PARAMS:
    'La dirección contiene parámetros inesperados o duplicados.',
  INVALID_REMOTE_ID:
    'El identificador del envío remoto no tiene un formato numérico válido.',

  // Mensajes internos
  INVALID_MESSAGE:
    'La solicitud interna entre el popup y el servicio de fondo no es válida. Cierra y vuelve a abrir la extensión.',
  UNKNOWN_POPUP_ACTION:
    'Acción no reconocida en el popup. Reinstala la extensión si el aviso persiste.',
  UNKNOWN_CONTENT_ACTION:
    'Acción no reconocida en la página. Recarga la pestaña del juez.',
  UNKNOWN_MESSAGE_TYPE:
    'Tipo de mensaje no reconocido. Cierra y vuelve a abrir el popup.',
  INTERNAL_ERROR:
    'Se produjo un error interno en la extensión. Puedes continuar siempre con el flujo manual D+ en Algora.',

  // Códigos devueltos por el backend local de Algora (/api/v1/judge-bridge/*)
  reclamo_rechazado:
    'Algora rechazó registrar este intento porque ya fue reclamado, caducó o fue sustituido por otro.',
  integridad_codigo:
    'El código no superó la comprobación de integridad en Algora. Prepara un intento nuevo desde el editor.',
  no_autorizado:
    'La sesión del puente no es válida o caducó. Genera un código nuevo en Ajustes para volver a vincular.',
  extension_no_autorizada:
    'El ID de esta extensión no está en la lista autorizada por Algora. Revisa Ajustes → Juez oficial.',
  puente_desactivado:
    'El puente local está desactivado en Algora. Habilítalo solo en un entorno autorizado o usa el flujo manual D+.',
  demasiadas_solicitudes:
    'Demasiadas solicitudes en poco tiempo. Espera unos segundos antes de volver a intentarlo.',
  limite_nonces:
    'Se alcanzó el límite de solicitudes de esta sesión. Desvincula y vuelve a emparejar desde Ajustes.',
  nonce_repetido:
    'Algora detectó una solicitud duplicada y la descartó por seguridad. Inténtalo de nuevo si hace falta.',
  perfil_cambiado:
    'El perfil de Acepta el Reto cambió durante el emparejamiento. Genera un código nuevo y vuelve a vincular.',
  espacio_cambiado:
    'El espacio de trabajo de Algora cambió o fue restaurado. Vuelve a vincular la extensión para continuar.',
  tamano:
    'Los datos enviados o recibidos superaron el tamaño máximo permitido por Algora.',
  formato:
    'La estructura JSON de la solicitud no es compatible con el puente local.',
  origen_invalido:
    'La solicitud no provino del origen de extensión esperado y fue rechazada.',
  cabecera_puente:
    'Falta la cabecera obligatoria de seguridad del puente local. Reinstala la extensión.',
  metodo_no_permitido:
    'El puente local rechazó un método de solicitud no permitido.',
  ruta_invalida:
    'La ruta solicitada no está permitida en el puente local.',
  solo_puente:
    'Esta acción solo puede ejecutarse desde la extensión vinculada.',
});

export function describeError(code) {
  const key = typeof code === 'string' ? code.trim() : '';
  if (key && Object.prototype.hasOwnProperty.call(ERROR_MESSAGES, key)) {
    return ERROR_MESSAGES[key];
  }
  if (key) {
    const safeKey = key.length > 64 ? `${key.slice(0, 64)}…` : key;
    return `No se pudo completar la operación (${safeKey}). Puedes continuar manualmente con el flujo D+ en Algora.`;
  }
  return 'No se pudo completar la operación. Puedes continuar manualmente con el flujo D+ en Algora.';
}

export function formatLanguageLabel(language) {
  if (typeof language !== 'string') return '—';
  const normalized = language.trim().toUpperCase();
  return LANGUAGE_LABELS[normalized] || '—';
}

export function formatShortHash(hex) {
  if (typeof hex !== 'string' || !SHA256_HEX_RE.test(hex.trim())) {
    return null;
  }
  return hex.trim().toLowerCase().slice(0, 12);
}

export function formatChangeReportLabel(report) {
  if (typeof report !== 'string') return null;
  const normalized = report.trim().toUpperCase();
  return CHANGE_REPORT_LABELS[normalized] || null;
}

export function formatObservedErrorNotice(code, remoteId) {
  const key = typeof code === 'string' ? code.trim() : '';
  if (!key) return null;
  const reason = describeError(key);
  const idText = typeof remoteId === 'string' && remoteId.trim() ? remoteId.trim() : null;
  return {
    title: 'No se pudo registrar el envío automáticamente',
    detail: idText
      ? `Envío detectado #${idText}. ${reason}`
      : reason,
    recovery:
      'Puedes registrar el resultado tú mismo en Algora con Confirmar AC o continuar con el flujo manual D+.',
  };
}

export function formatRemainingSession(iso, nowMs = Date.now()) {
  if (!iso) return null;
  const expiresMs = Date.parse(iso);
  if (!Number.isFinite(expiresMs)) return null;
  const diffMs = expiresMs - nowMs;
  if (diffMs <= 0) return 'Sesión caducada';
  const totalMinutes = Math.ceil(diffMs / 60_000);
  if (diffMs < 60_000) return 'Menos de 1 min';
  if (totalMinutes < 60) return `${totalMinutes} min`;
  const hours = Math.floor(totalMinutes / 60);
  const minutes = totalMinutes % 60;
  return minutes === 0 ? `${hours} h` : `${hours} h ${minutes} min`;
}
