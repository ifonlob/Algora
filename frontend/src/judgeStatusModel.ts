// Modelo puro de los 12 estados honestos de la integración Algora ↔ navegador personal ↔ ¡Acepta el reto!.
// Sin dependencias de DOM para poder verificarse directamente con `node --test`.

export type JudgeIntegrationState =
  | 'SERVICE_ERROR'
  | 'DISABLED_G1'
  | 'NO_BROWSER'
  | 'BROWSER_MISSING'
  | 'BROWSER_NOT_SELECTED'
  | 'MANUALLY_REVOKED'
  | 'PAIRING_PENDING'
  | 'SESSION_EXPIRED'
  | 'NOT_PAIRED'
  | 'PAIRED_G2A'
  | 'PAIRED_G2A_PLUS'
  | 'PAIRED_G2A_PLUS_PLUS';

export type JudgeAuthState = 'AUTH_UNKNOWN' | 'LOGIN_REQUIRED';

export type StatusTone = 'neutral' | 'ok' | 'warn' | 'danger' | 'blue';

export interface BrowserTierInput {
  id: string;
  label: string;
  tier: string;
  available: boolean;
}

export interface JudgeStatusInput {
  serviceError?: boolean;
  bridgeEnabled: boolean;
  paired: boolean;
  manuallyRevoked?: boolean;
  pendingPairing?: boolean;
  pairingExpired?: boolean;
  sessionExpired?: boolean;
  verdictObserve?: boolean;
  autoSubmit?: boolean;
  backgroundTab?: boolean;
  loginRequired?: boolean;
  browsers?: readonly BrowserTierInput[];
  selectedBrowserId?: string | null;
  selectedMissing?: boolean;
}

export interface DerivedJudgeStatus {
  state: JudgeIntegrationState;
  label: string;
  summary: string;
  tone: StatusTone;
  judgeAuthState: JudgeAuthState;
  judgeAuthLabel: string;
}

export const TIER_LABELS: Record<string, string> = {
  CERTIFIED: 'Certificado',
  COMPATIBLE: 'Compatible (no certificado)',
  EXPERIMENTAL: 'Experimental',
  UNSUPPORTED: 'No admitido',
};

export function tierLabel(tier: string): string {
  return TIER_LABELS[tier] ?? 'No admitido';
}

export function deriveJudgeIntegrationStatus(input: JudgeStatusInput): DerivedJudgeStatus {
  const judgeAuthState: JudgeAuthState = input.loginRequired ? 'LOGIN_REQUIRED' : 'AUTH_UNKNOWN';
  const judgeAuthLabel = judgeAuthState === 'LOGIN_REQUIRED'
    ? 'Sesión requerida en el juez (inicia sesión en tu navegador)'
    : 'Sesión en el juez no comprobada (Algora no lee cookies ni credenciales)';

  if (input.serviceError) {
    return {
      state: 'SERVICE_ERROR',
      label: 'Error de conexión local',
      summary: 'No se pudo consultar el estado del puente local. El modo sin conexión y el flujo manual D+ siguen disponibles.',
      tone: 'danger',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  if (!input.bridgeEnabled) {
    return {
      state: 'DISABLED_G1',
      label: 'Puente desactivado (G1)',
      summary: 'La integración con la extensión permanece apagada hasta completar la autorización G1. El flujo manual D+ sigue disponible.',
      tone: 'neutral',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  if (input.paired) {
    const hasVerdict = input.verdictObserve === true;
    const hasAutoSubmit = hasVerdict && input.autoSubmit === true && input.backgroundTab === true;
    if (hasAutoSubmit) {
      return {
        state: 'PAIRED_G2A_PLUS_PLUS',
        label: 'Conectada · G2-A++ (1 clic autorizado)',
        summary: 'La extensión puede enviar tras tu clic expreso en «Enviar al juez», observar el veredicto en página y mantener D+ como respaldo.',
        tone: 'ok',
        judgeAuthState,
        judgeAuthLabel,
      };
    }
    if (hasVerdict) {
      return {
        state: 'PAIRED_G2A_PLUS',
        label: 'Conectada · G2-A+ (veredicto pasivo)',
        summary: 'La extensión prepara código y lenguaje y observa el veredicto visible tras tu envío manual en el juez.',
        tone: 'ok',
        judgeAuthState,
        judgeAuthLabel,
      };
    }
    return {
      state: 'PAIRED_G2A',
      label: 'Conectada · G2-A (asistencia manual)',
      summary: 'La extensión prepara código y lenguaje y captura el identificador tras tu envío manual en el juez.',
      tone: 'ok',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  if (input.pendingPairing) {
    return {
      state: 'PAIRING_PENDING',
      label: 'Emparejamiento en curso',
      summary: 'Hay un código de un solo uso activo (90 s). Introdúcelo en el popup de Algora Judge Bridge en tu navegador.',
      tone: 'blue',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  if (input.selectedMissing) {
    return {
      state: 'BROWSER_MISSING',
      label: 'Navegador seleccionado no disponible',
      summary: 'El navegador que elegiste ya no se encuentra en este equipo. Algora no cambia a otro automáticamente; elige uno disponible o usa D+.',
      tone: 'warn',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  const hasBrowserCatalog = Array.isArray(input.browsers);
  const availableCount = hasBrowserCatalog
    ? input.browsers!.filter(browser => browser.available).length
    : 0;
  if (hasBrowserCatalog && availableCount === 0) {
    return {
      state: 'NO_BROWSER',
      label: 'Sin navegador detectado',
      summary: 'No se ha detectado ningún navegador compatible instalado. Algora funciona al 100 % sin conexión y el flujo manual D+ sigue disponible.',
      tone: 'warn',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  if (input.manuallyRevoked) {
    return {
      state: 'MANUALLY_REVOKED',
      label: 'Desvinculada manualmente',
      summary: 'Has revocado la conexión. El auto-emparejamiento está pausado hasta que vuelvas a vincularla manualmente.',
      tone: 'warn',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  if (input.pairingExpired || input.sessionExpired) {
    return {
      state: 'SESSION_EXPIRED',
      label: 'Sesión o código caducado',
      summary: 'La sesión operativa o el código temporal han expirado. Vuelve a emparejar o reconecta la extensión para continuar.',
      tone: 'warn',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  if (hasBrowserCatalog && !input.selectedBrowserId) {
    return {
      state: 'BROWSER_NOT_SELECTED',
      label: 'Navegador pendiente de elegir',
      summary: 'Hay navegadores compatibles instalados, pero aún no has seleccionado cuál usar para ¡Acepta el reto!.',
      tone: 'blue',
      judgeAuthState,
      judgeAuthLabel,
    };
  }

  return {
    state: 'NOT_PAIRED',
    label: 'No emparejada',
    summary: 'Instala Algora Judge Bridge en tu navegador y genera un código de emparejamiento (o usa el flujo manual D+).',
    tone: 'neutral',
    judgeAuthState,
    judgeAuthLabel,
  };
}
