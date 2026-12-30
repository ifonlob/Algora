// Content script aislado (document_idle, all_frames: false) para /problem/send.php.
// Diseño clean-room: no importa módulos externos, no usa recursos web accesibles,
// no escucha mensajes de la página y solo dispara un único requestSubmit tras
// autorización explícita del service worker y del backend (G2-A++).

(() => {
  'use strict';

  const SEND_PATH = '/problem/send.php';
  const MAX_CODE_UTF8_BYTES = 65536;
  const CANONICAL_ID_RE = /^[1-9][0-9]{0,15}$/;
  const RAW_QUERY_RE = /^\?id=[1-9][0-9]{0,15}$/;
  const SHA256_RE = /^[0-9a-f]{64}$/;
  const SAFE_ID_RE = /^[A-Za-z0-9._-]{1,128}$/;
  const ALLOWED_LANGS = new Set(['JAVA', 'C', 'CPP']);
  const LOOPBACK_SEND_MATCH_RE = /^(http:\/\/127\.0\.0\.1:[1-9][0-9]{0,4})\/problem\/send\.php\*$/;
  const CHALLENGE_SRC_RE = /recaptcha|hcaptcha|turnstile|captcha|challenge/i;
  const CHALLENGE_TEXT_RE =
    /\b(?:captcha|recaptcha|hcaptcha|turnstile)\b|verifica(?:r)?\s+que\s+eres\s+humano|verify\s+you\s+are\s+human/i;
  const TEXT_LOGIN_RE =
    /debes\s+hacer\s+login|inicia(?:r)?\s+sesi[oó]n\s+para\s+enviar|must\s+log\s*in/i;
  const PROBLEM_HIDDEN_KEY_RE = /^(?:id|problem|problemid|problema)$/i;
  const COMMENT_FIELD_RE = /(?:^|[^a-z])(comment|coment|comentario|note|nota|search|buscar)(?:$|[^a-z])/i;
  const CODE_FIELD_RE =
    /(?:^|[^a-z])(code|codigo|source|fuente|solution|solucion|program|programa|immediatecode)(?:$|[^a-z])/i;

  const encoder = new TextEncoder();

  function getAllowedTestOrigin() {
    try {
      const manifest = chrome.runtime.getManifest();
      const firstMatch = manifest.content_scripts?.[0]?.matches?.[0];
      if (typeof firstMatch !== 'string') return null;
      const match = LOOPBACK_SEND_MATCH_RE.exec(firstMatch);
      return match ? match[1] : null;
    } catch {
      return null;
    }
  }

  function parseAllowedSendUrl(rawUrl) {
    if (typeof rawUrl !== 'string' || rawUrl.includes('#') || /[\s\\\u0000-\u001f\u007f]/.test(rawUrl)) {
      return null;
    }
    let parsed;
    try {
      parsed = new URL(rawUrl);
    } catch {
      return null;
    }
    if (parsed.username !== '' || parsed.password !== '') return null;
    if (parsed.pathname !== SEND_PATH) return null;
    if (!RAW_QUERY_RE.test(parsed.search)) return null;

    const testOrigin = getAllowedTestOrigin();
    if (testOrigin) {
      if (parsed.origin !== testOrigin) return null;
    } else {
      if (parsed.protocol !== 'https:' || parsed.hostname !== 'aceptaelreto.com' || parsed.port !== '') {
        return null;
      }
    }

    const keys = Array.from(parsed.searchParams.keys());
    if (keys.length !== 1 || keys[0] !== 'id') return null;
    const problemId = parsed.searchParams.get('id');
    if (!CANONICAL_ID_RE.test(problemId || '')) return null;
    return problemId;
  }

  function isVisible(el) {
    if (!(el instanceof Element)) return false;
    let node = el;
    while (node instanceof Element) {
      if (node.hasAttribute('hidden')) return false;
      const style = window.getComputedStyle(node);
      if (style && (style.display === 'none' || style.opacity === '0' || (node === el && style.visibility === 'hidden'))) {
        return false;
      }
      node = node.parentElement;
    }
    const rootRect = document.documentElement?.getBoundingClientRect?.();
    if (typeof el.getClientRects === 'function' && rootRect && rootRect.width > 0) {
      return el.getClientRects().length > 0;
    }
    return true;
  }

  function detectChallenge() {
    const iframes = document.querySelectorAll('iframe[src]');
    for (const frame of iframes) {
      if (CHALLENGE_SRC_RE.test(frame.getAttribute('src') || '') && isVisible(frame)) {
        return true;
      }
    }

    const markers = document.querySelectorAll(
      '[data-sitekey], .g-recaptcha, .h-captcha, .cf-turnstile, [id*="captcha" i], [class*="captcha" i], [data-testid*="captcha" i]',
    );
    for (const marker of markers) {
      if (isVisible(marker)) return true;
    }

    const headings = document.querySelectorAll('h1, h2, [role="alert"]');
    for (const node of headings) {
      if (isVisible(node) && CHALLENGE_TEXT_RE.test(node.textContent || '')) {
        return true;
      }
    }
    return false;
  }

  function detectLoginRequired() {
    const passwords = document.querySelectorAll('input[type="password"]');
    for (const field of passwords) {
      if (isVisible(field)) return true;
    }
    const loginForms = document.querySelectorAll('form[action*="login" i], form[action*="signin" i]');
    for (const form of loginForms) {
      if (isVisible(form)) return true;
    }
    return false;
  }

  function detectTextLoginRequired() {
    const nodes = document.querySelectorAll('h1, h2, h3, p, [role="alert"], .alert, .error, .warning, main');
    for (const node of nodes) {
      if (isVisible(node) && TEXT_LOGIN_RE.test(node.textContent || '')) {
        return true;
      }
    }
    return false;
  }

  function classifyOptionLanguage(option) {
    const value = (option.value || '').trim().toLowerCase();
    const label = (option.textContent || '').trim().toLowerCase();

    if (value === 'cpp' || value === 'c++' || value === 'cxx' || /c\+\+|\bg\+\+\b|\bcpp\b/.test(label)) {
      return 'CPP';
    }
    if (value === 'java' || /\bjava\b/.test(label)) {
      return 'JAVA';
    }
    if (
      value === 'c' ||
      label === 'c' ||
      /\b(?:ansi|gnu|iso)\s*c\b|\bc(?:89|90|99|11|17|23)\b/.test(label) ||
      /^c\s*\([^)]*\)$/.test(label)
    ) {
      return 'C';
    }
    return null;
  }

  function findLanguageOption(selectEl, targetLang) {
    const matches = [];
    for (const option of selectEl.options) {
      if (classifyOptionLanguage(option) === targetLang) {
        matches.push(option);
      }
    }
    if (matches.length === 1) return { ok: true, option: matches[0] };
    if (matches.length > 1) return { ok: false, reason: 'AMBIGUOUS_LANGUAGE_OPTION' };
    return { ok: false, reason: 'LANGUAGE_OPTION_NOT_FOUND' };
  }

  function detectSelectedLanguage(selectEl) {
    if (!selectEl) return null;
    const selected = selectEl.options[selectEl.selectedIndex];
    return selected ? classifyOptionLanguage(selected) : null;
  }

  function fieldTokens(el) {
    return [
      el.name,
      el.id,
      el.getAttribute('aria-label'),
      el.getAttribute('placeholder'),
    ].filter(Boolean).join(' ');
  }

  function hasMismatchedProblemId(form, expectedProblemId) {
    if (!expectedProblemId) return false;
    const hiddenInputs = form.querySelectorAll('input[type="hidden"]');
    for (const input of hiddenInputs) {
      const key = (input.name || input.id || '').trim();
      if (!PROBLEM_HIDDEN_KEY_RE.test(key)) continue;
      const val = (input.value || '').trim();
      if (CANONICAL_ID_RE.test(val) && val !== expectedProblemId) {
        return true;
      }
    }
    return false;
  }

  function hasAttachedFile(form) {
    const fileInputs = form.querySelectorAll('input[type="file"]');
    for (const input of fileInputs) {
      if (input.files && input.files.length > 0) return true;
    }
    return false;
  }

  function locateSubmitControl(form) {
    const candidates = Array.from(
      form.querySelectorAll('button[type="submit"], button:not([type]), input[type="submit"]'),
    ).filter((el) => el.form === form && !el.disabled && isVisible(el));
    if (candidates.length === 1) {
      return { ok: true, control: candidates[0] };
    }
    return {
      ok: false,
      reason: candidates.length === 0 ? 'SUBMIT_CONTROL_NOT_FOUND' : 'AMBIGUOUS_SUBMIT_CONTROL',
    };
  }

  function selectCodeTextarea(textareas) {
    if (textareas.length === 0) return null;
    if (textareas.length === 1) {
      return COMMENT_FIELD_RE.test(fieldTokens(textareas[0])) ? null : textareas[0];
    }
    const codeCandidates = [];
    for (const ta of textareas) {
      const tokens = fieldTokens(ta);
      const isComment = COMMENT_FIELD_RE.test(tokens);
      const isCode = CODE_FIELD_RE.test(tokens);
      if (isCode && !isComment) {
        codeCandidates.push(ta);
      } else if (!isComment) {
        return null;
      }
    }
    return codeCandidates.length === 1 ? codeCandidates[0] : null;
  }

  function locateCodeMirrorEditor(form) {
    const backingCandidates = Array.from(form.querySelectorAll('textarea')).filter((ta) => {
      if (ta.disabled || ta.readOnly || ta.form !== form || isVisible(ta)) return false;
      const tokens = fieldTokens(ta);
      return CODE_FIELD_RE.test(tokens) && !COMMENT_FIELD_RE.test(tokens);
    });
    if (backingCandidates.length === 0) {
      return { status: 'NONE', editor: null };
    }
    if (backingCandidates.length !== 1) {
      return { status: 'INVALID', editor: null };
    }
    const backingTextarea = backingCandidates[0];
    const parent = backingTextarea.parentElement;
    if (!parent) {
      return { status: 'INVALID', editor: null };
    }
    const cmContainers = Array.from(parent.children).filter(
      (child) => child.classList.contains('CodeMirror') && isVisible(child),
    );
    if (cmContainers.length !== 1) {
      return { status: 'INVALID', editor: null };
    }
    const cmContainer = cmContainers[0];
    const cmTextareas = Array.from(cmContainer.querySelectorAll('textarea')).filter(
      (t) => !t.disabled && !t.name && !t.id && t.form === form,
    );
    if (cmTextareas.length !== 1) {
      return { status: 'INVALID', editor: null };
    }
    return {
      status: 'FOUND',
      editor: { backingTextarea, cmTextarea: cmTextareas[0], cmContainer },
    };
  }

  function locateInlineCodeRadio(form) {
    const radios = Array.from(form.querySelectorAll('input[type="radio"][name="sentCode"]'));
    if (radios.length === 0) {
      return { ok: true, radio: null };
    }
    const matches = radios.filter(
      (r) =>
        r.form === form &&
        !r.disabled &&
        (r.id === 'inlineSentCode' || r.value === 'inlineSentCode') &&
        (!r.id || r.id === 'inlineSentCode') &&
        (!r.value || r.value === 'inlineSentCode'),
    );
    return matches.length === 1 ? { ok: true, radio: matches[0] } : { ok: false, radio: null };
  }

  function locateCandidateForm(expectedProblemId) {
    const forms = Array.from(document.querySelectorAll('form')).filter((form) => isVisible(form));
    const matches = [];
    for (const form of forms) {
      if (hasMismatchedProblemId(form, expectedProblemId)) continue;
      const selects = Array.from(form.querySelectorAll('select')).filter((s) => isVisible(s) && !s.disabled);
      if (selects.length < 1) continue;

      const langSelects = selects.filter((s) => {
        const opts = Array.from(s.options);
        return opts.some((opt) => classifyOptionLanguage(opt) !== null);
      });
      if (langSelects.length !== 1) continue;

      const visibleTextareas = Array.from(form.querySelectorAll('textarea')).filter(
        (t) => isVisible(t) && !t.disabled,
      );
      const cmResult = locateCodeMirrorEditor(form);
      if (cmResult.status === 'INVALID') continue;

      if (cmResult.status === 'FOUND') {
        const { editor } = cmResult;
        const outsideTextareas = visibleTextareas.filter((t) => t !== editor.cmTextarea);
        if (outsideTextareas.some((t) => !COMMENT_FIELD_RE.test(fieldTokens(t)))) continue;

        const radioResult = locateInlineCodeRadio(form);
        if (!radioResult.ok) continue;

        matches.push({
          form,
          textarea: editor.backingTextarea,
          select: langSelects[0],
          codeMirror: editor,
          inlineRadio: radioResult.radio,
        });
        continue;
      }

      if (visibleTextareas.length < 1) continue;
      const codeTextarea = selectCodeTextarea(visibleTextareas);
      if (!codeTextarea) continue;

      matches.push({
        form,
        textarea: codeTextarea,
        select: langSelects[0],
        codeMirror: null,
        inlineRadio: null,
      });
    }
    return matches.length === 1 ? matches[0] : null;
  }

  function classifyPage(expectedProblemId) {
    if (detectChallenge()) {
      return { pageState: 'CHALLENGE_DETECTED', target: null };
    }
    if (detectLoginRequired()) {
      return { pageState: 'LOGIN_REQUIRED', target: null };
    }
    const target = locateCandidateForm(expectedProblemId);
    if (!target) {
      if (detectTextLoginRequired()) {
        return { pageState: 'LOGIN_REQUIRED', target: null };
      }
      return { pageState: 'UNKNOWN_FORM', target: null };
    }
    return { pageState: 'FORM_READY', target };
  }

  async function sha256Hex(text) {
    const digest = await crypto.subtle.digest('SHA-256', encoder.encode(text));
    return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('');
  }

  function setNativeValue(element, value) {
    const proto =
      element instanceof HTMLTextAreaElement
        ? HTMLTextAreaElement.prototype
        : HTMLSelectElement.prototype;
    const descriptor = Object.getOwnPropertyDescriptor(proto, 'value');
    if (descriptor && typeof descriptor.set === 'function') {
      descriptor.set.call(element, value);
    } else {
      element.value = value;
    }
    element.dispatchEvent(new Event('input', { bubbles: true }));
    element.dispatchEvent(new Event('change', { bubbles: true }));
  }

  const problemId = parseAllowedSendUrl(window.location.href);
  if (!problemId) {
    return;
  }

  let navigationEpoch = 1;
  let filledSnapshot = null;
  let boundForm = null;
  let fillInProgress = false;
  let activeAutoSubmitToken = null;
  let lateMountObserver = null;
  let lateMountTimer = null;
  let lateMountRecheckTimer = null;

  function stopLateMountObserver() {
    if (lateMountObserver) {
      lateMountObserver.disconnect();
      lateMountObserver = null;
    }
    if (lateMountTimer !== null) {
      clearTimeout(lateMountTimer);
      lateMountTimer = null;
    }
    if (lateMountRecheckTimer !== null) {
      clearTimeout(lateMountRecheckTimer);
      lateMountRecheckTimer = null;
    }
  }

  function startLateMountObserver() {
    if (lateMountObserver || typeof MutationObserver !== 'function') return;
    const root = document.documentElement || document.body;
    if (!root) return;
    lateMountObserver = new MutationObserver(() => {
      if (lateMountRecheckTimer !== null) return;
      lateMountRecheckTimer = setTimeout(() => {
        lateMountRecheckTimer = null;
        const classified = classifyPage(problemId);
        if (classified.pageState !== 'UNKNOWN_FORM') {
          stopLateMountObserver();
          const detectedLanguage = classified.target ? detectSelectedLanguage(classified.target.select) : null;
          void chrome.runtime.sendMessage({
            type: 'SEND_PAGE_READY',
            problemId,
            pageState: classified.pageState,
            navigationEpoch,
            detectedLanguage,
          }).catch(() => {});
        }
      }, 50);
    });
    lateMountObserver.observe(root, { childList: true, subtree: true });
    lateMountTimer = setTimeout(() => stopLateMountObserver(), 3000);
  }

  function reportPageReady() {
    const classified = classifyPage(problemId);
    const detectedLanguage = classified.target ? detectSelectedLanguage(classified.target.select) : null;
    if (classified.pageState === 'UNKNOWN_FORM') {
      startLateMountObserver();
    } else {
      stopLateMountObserver();
    }
    void chrome.runtime.sendMessage({
      type: 'SEND_PAGE_READY',
      problemId,
      pageState: classified.pageState,
      navigationEpoch,
      detectedLanguage,
    }).catch(() => {});
  }

  function delay(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  function isTargetStillValid(form, textarea, select, codeMirror, inlineRadio, expectedNavEpoch) {
    if (navigationEpoch !== expectedNavEpoch) return false;
    if (!document.contains(form) || !document.contains(textarea) || !document.contains(select)) {
      return false;
    }
    if (textarea.form !== form || select.form !== form || hasAttachedFile(form)) {
      return false;
    }
    if (codeMirror) {
      if (
        !document.contains(codeMirror.cmContainer) ||
        !document.contains(codeMirror.cmTextarea) ||
        codeMirror.cmTextarea.form !== form
      ) {
        return false;
      }
    }
    if (inlineRadio) {
      if (!document.contains(inlineRadio) || inlineRadio.form !== form || !inlineRadio.checked) {
        return false;
      }
    }
    return true;
  }

  // Contrato de canonicalización del formulario HTML / CodeMirror 3:
  // solo se normalizan saltos de línea (\r\n y \r -> \n). La integridad criptográfica
  // inicial siempre se valida contra msg.sourceCode original y msg.sha256; cualquier
  // otra diferencia (espacios, tabulaciones, líneas vacías, BOM, $, etc.) sigue
  // siendo estrictamente significativa.
  function canonicalizeFormCode(code) {
    return code.replace(/\r\n?/g, '\n');
  }

  async function fillCodeMirror3(cm, sourceCode, validateStillValid) {
    cm.cmTextarea.focus();
    const isMac = /Mac/i.test(navigator.platform || '');
    cm.cmTextarea.dispatchEvent(
      new KeyboardEvent('keydown', {
        key: 'a',
        code: 'KeyA',
        keyCode: 65,
        which: 65,
        ctrlKey: !isMac,
        metaKey: isMac,
        bubbles: true,
        cancelable: true,
      }),
    );
    await delay(30);
    if (!validateStillValid()) return { ok: false, reason: 'FILL_ABORTED' };
    // CodeMirror 3.18.1 en WebKit/Blink añade '$' al final en paste y activa fakedLastChar,
    // recortando el último carácter en readInput(). Compensamos solo si se observa ese '$'.
    const beforePaste = cm.cmTextarea.value;
    cm.cmTextarea.dispatchEvent(new Event('paste', { bubbles: true }));
    const fakedLastChar = cm.cmTextarea.value === `${beforePaste}$`;
    const injected = fakedLastChar ? `${sourceCode}$` : sourceCode;
    setNativeValue(cm.cmTextarea, injected);
    cm.cmTextarea.selectionStart = injected.length;
    cm.cmTextarea.selectionEnd = injected.length;
    await delay(150);
    // Revalidar tras fastPoll de CodeMirror 3 antes de aceptar la entrega.
    if (!validateStillValid()) {
      return { ok: false, reason: 'FILL_ABORTED' };
    }
    // RES-05: en pestañas en segundo plano con throttling, esperar confirmación de absorción
    // multilínea (hasta 3 líneas deduplicadas de la ventana superior con espacios normalizados).
    // La garantía autoritativa byte a byte sigue siendo integrityGate tras cm.save().
    const cmLines = cm.cmContainer?.querySelector?.('.CodeMirror-code');
    if (cmLines && sourceCode.length > 0) {
      const deadline = Date.now() + 1050;
      const probeLines = buildCodeMirrorProbeLines(sourceCode);
      const isAbsorbed = () => {
        if (probeLines.length === 0) return true;
        const text = normalizeCodeMirrorText(cmLines.textContent || '');
        return probeLines.every((probe) => text.includes(probe));
      };
      while (!isAbsorbed() && Date.now() < deadline) {
        await delay(50);
        if (!validateStillValid()) {
          return { ok: false, reason: 'FILL_ABORTED' };
        }
      }
    }
    return { ok: true };
  }

  function normalizeCodeMirrorText(text) {
    return String(text || '').replace(/[\u00a0\t ]+/g, ' ');
  }

  function buildCodeMirrorProbeLines(sourceCode) {
    const probes = [];
    const lines = String(sourceCode || '').split('\n').slice(0, 12);
    for (const rawLine of lines) {
      const normalized = normalizeCodeMirrorText(rawLine).trim().slice(0, 64);
      if (!normalized || probes.includes(normalized)) continue;
      probes.push(normalized);
      if (probes.length >= 3) break;
    }
    return probes;
  }

  function computeChangeReport(form, snapshot) {
    const {
      textarea,
      select,
      expectedCode,
      expectedLanguage,
      inlineRadio,
    } = snapshot;
    if (
      hasAttachedFile(form) ||
      (inlineRadio && (!document.contains(inlineRadio) || inlineRadio.form !== form || !inlineRadio.checked))
    ) {
      return 'CHANGED';
    }
    if (textarea && select && document.contains(textarea) && document.contains(select)) {
      const currentLang = detectSelectedLanguage(select);
      return textarea.value === expectedCode && currentLang === expectedLanguage ? 'UNCHANGED' : 'CHANGED';
    }
    return 'UNKNOWN';
  }

  function bindSubmitObserver(form) {
    if (boundForm === form) return;
    boundForm = form;
    form.addEventListener(
      'submit',
      (event) => {
        if (!filledSnapshot || event.target !== form || filledSnapshot.textarea.form !== form) return;
        const humanSubmit = event.isTrusted && navigator.userActivation.isActive;
        const authorizedAutoSubmit =
          activeAutoSubmitToken !== null &&
          activeAutoSubmitToken === filledSnapshot.intentId &&
          filledSnapshot.autoSubmitConsumed === true;
        if (!humanSubmit && !authorizedAutoSubmit) return;
        // Si el usuario interviene en la pestaña, no reutilizar la revisión
        // preparada para disparar otro envío, aunque el formulario no navegue.
        if (humanSubmit) filledSnapshot.autoSubmitConsumed = true;
        const snapshot = filledSnapshot;
        // El navegador construye el formulario tras submit (y CodeMirror 3 vuelca el código en
        // bubble submit antes de formdata). No leer ni cambiar event.formData.
        const observe = (dataEvent) => {
          if (event.defaultPrevented || !dataEvent.isTrusted || event.eventPhase !== Event.NONE ||
              snapshot !== filledSnapshot) return;
          const report = computeChangeReport(form, snapshot);
          if (snapshot.entryId && snapshot.entryId === navigation.currentEntry?.id) {
            try {
              // Transporte no fiable: solo una referencia aleatoria, sin IDs ni diagnóstico.
              sessionStorage.setItem(`algora:s8:${snapshot.entryId}`, snapshot.receipts[report]);
            } catch { /* Si el origen bloquea almacenamiento, queda el canal directo. */ }
          }
          void chrome.runtime.sendMessage({
            type: 'SEND_CHANGE_REPORT', problemId, navigationEpoch, report, intentId: snapshot.intentId,
          }).catch(() => {});
        };
        form.addEventListener('formdata', observe, { once: true, capture: true });
        setTimeout(() => form.removeEventListener('formdata', observe, true), 0);
      },
      { capture: true },
    );
  }

  async function executeAuthorizedAutoSubmit(msg) {
    const allowedKeys = new Set([
      'type',
      'intentId',
      'problemId',
      'language',
      'sha256',
      'pairEpoch',
      'navigationEpoch',
      'deadlineMs',
    ]);
    const keys = Object.keys(msg);
    if (keys.length !== allowedKeys.size || keys.some((k) => !allowedKeys.has(k))) {
      return { ok: false, reason: 'INVALID_AUTO_SUBMIT_KEYS', preSubmitAborted: true };
    }
    if (fillInProgress) {
      return { ok: false, reason: 'FILL_IN_PROGRESS', preSubmitAborted: true };
    }
    if (!filledSnapshot) {
      return { ok: false, reason: 'NOT_FILLED', preSubmitAborted: true };
    }
    if (filledSnapshot.autoSubmitConsumed) {
      return { ok: false, reason: 'AUTO_SUBMIT_ALREADY_CONSUMED', preSubmitAborted: true };
    }
    if (
      !SAFE_ID_RE.test(msg.intentId || '') ||
      msg.intentId !== filledSnapshot.intentId ||
      msg.problemId !== problemId ||
      msg.navigationEpoch !== navigationEpoch ||
      msg.pairEpoch !== filledSnapshot.pairEpoch ||
      msg.language !== filledSnapshot.expectedLanguage ||
      !SHA256_RE.test(msg.sha256 || '') ||
      msg.sha256 !== filledSnapshot.expectedSha256
    ) {
      return { ok: false, reason: 'AUTO_SUBMIT_SNAPSHOT_MISMATCH', preSubmitAborted: true };
    }
    if (detectChallenge()) {
      return { ok: false, reason: 'CHALLENGE_DETECTED', preSubmitAborted: true };
    }
    if (detectLoginRequired()) {
      return { ok: false, reason: 'LOGIN_REQUIRED', preSubmitAborted: true };
    }
    const { form, textarea, select, codeMirror, inlineRadio, expectedCode, expectedLanguage } = filledSnapshot;
    if (hasMismatchedProblemId(form, problemId)) {
      return { ok: false, reason: 'PROBLEM_ID_MISMATCH', preSubmitAborted: true };
    }
    if (!isTargetStillValid(form, textarea, select, codeMirror, inlineRadio, navigationEpoch)) {
      return { ok: false, reason: 'TARGET_INVALID_BEFORE_SUBMIT', preSubmitAborted: true };
    }
    if (detectSelectedLanguage(select) !== expectedLanguage) {
      return { ok: false, reason: 'LANGUAGE_CHANGED_BEFORE_SUBMIT', preSubmitAborted: true };
    }
    const computedDigest = await sha256Hex(expectedCode);
    if (
      computedDigest !== filledSnapshot.canonicalSha256 ||
      msg.sha256 !== filledSnapshot.originalSha256
    ) {
      return { ok: false, reason: 'DIGEST_MISMATCH', preSubmitAborted: true };
    }
    if (!filledSnapshot || filledSnapshot.intentId !== msg.intentId || filledSnapshot.autoSubmitConsumed) {
      return { ok: false, reason: 'AUTO_SUBMIT_STATE_CHANGED', preSubmitAborted: true };
    }
    const submitControlResult = locateSubmitControl(form);
    if (!submitControlResult.ok) {
      return { ok: false, reason: submitControlResult.reason, preSubmitAborted: true };
    }
    if (!Number.isSafeInteger(msg.deadlineMs) || Date.now() >= msg.deadlineMs) {
      return { ok: false, reason: 'AUTO_SUBMIT_AUTHORIZATION_EXPIRED', preSubmitAborted: true };
    }

    // Bloqueo de un solo disparo en memoria antes de invocar requestSubmit.
    filledSnapshot.autoSubmitConsumed = true;
    let gateFailure = null;
    let gateExecuted = false;
    let submitPrevented = false;
    // Compuerta bubble post-CodeMirror 3: se ejecuta DESPUÉS del listener submit de CodeMirror 3
    // (cm.save()) y ANTES de formdata/POST. Si el textarea oculto no coincide byte a byte con
    // expectedCode o falta alguna garantía, aborta con event.preventDefault() (0 POST enviados).
    const integrityGate = (event) => {
      if (event.target !== form) return;
      gateExecuted = true;
      if (Date.now() >= msg.deadlineMs) {
        gateFailure = 'AUTO_SUBMIT_AUTHORIZATION_EXPIRED';
      } else if (detectChallenge()) {
        gateFailure = 'CHALLENGE_DETECTED';
      } else if (detectLoginRequired()) {
        gateFailure = 'LOGIN_REQUIRED';
      } else if (hasMismatchedProblemId(form, problemId)) {
        gateFailure = 'PROBLEM_ID_MISMATCH';
      } else if (hasAttachedFile(form)) {
        gateFailure = 'FILE_INPUT_OCCUPIED';
      } else if (inlineRadio && (!document.contains(inlineRadio) || inlineRadio.form !== form || !inlineRadio.checked)) {
        gateFailure = 'INLINE_RADIO_UNCHECKED';
      } else if (detectSelectedLanguage(select) !== expectedLanguage) {
        gateFailure = 'LANGUAGE_MISMATCH_ON_SUBMIT';
      } else if (textarea.value !== expectedCode) {
        gateFailure = 'CODE_DESYNC_ON_SUBMIT';
      }
      if (gateFailure !== null) {
        event.preventDefault();
      } else if (event.defaultPrevented) {
        submitPrevented = true;
      }
    };

    form.addEventListener('submit', integrityGate, { once: true, capture: false });
    activeAutoSubmitToken = msg.intentId;
    try {
      form.requestSubmit(submitControlResult.control);
    } catch {
      return { ok: false, reason: 'REQUEST_SUBMIT_FAILED', preSubmitAborted: true };
    } finally {
      activeAutoSubmitToken = null;
      form.removeEventListener('submit', integrityGate, false);
    }
    if (gateFailure !== null) {
      return { ok: false, reason: gateFailure, preSubmitAborted: true };
    }
    if (submitPrevented) {
      return { ok: false, reason: 'SUBMIT_NOT_DISPATCHED', preSubmitAborted: true };
    }
    if (!gateExecuted) {
      // H-13: si un listener cortó la propagación (stopImmediatePropagation / stopPropagation)
      // sin preventDefault(), el POST puede haber salido; nunca afirmar abortado pre-envío.
      return { ok: false, reason: 'SUBMIT_GATE_NOT_OBSERVED', preSubmitAborted: false };
    }
    return { ok: true, submitted: true, intentId: msg.intentId };
  }

  chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
    if (!sender || sender.id !== chrome.runtime.id || sender.tab !== undefined) {
      return false;
    }
    if (!msg || typeof msg !== 'object') {
      return false;
    }
    if (msg.type === 'PING_DOCUMENT') {
      const keys = Object.keys(msg);
      if (keys.length === 1 && keys[0] === 'type') {
        sendResponse({ ok: true, alive: true, navigationEpoch });
        return false;
      }
      sendResponse({ ok: false, reason: 'INVALID_PING_KEYS' });
      return false;
    }
    if (msg.type === 'EXECUTE_AUTO_SUBMIT') {
      executeAuthorizedAutoSubmit(msg)
        .then((res) => sendResponse(res))
        .catch(() => sendResponse({ ok: false, reason: 'AUTO_SUBMIT_ERROR' }));
      return true;
    }
    if (msg.type !== 'FILL_INTENT') {
      return false;
    }

    (async () => {
      const allowedKeys = new Set([
        'type',
        'intentId',
        'problemId',
        'language',
        'sourceCode',
        'sha256',
        'pairEpoch',
        'navigationEpoch',
      ]);
      const keys = Object.keys(msg);
      if (keys.length !== allowedKeys.size || keys.some((k) => !allowedKeys.has(k))) {
        return { ok: false, reason: 'INVALID_FILL_KEYS' };
      }
      if (!SAFE_ID_RE.test(msg.intentId || '')) {
        return { ok: false, reason: 'INVALID_INTENT_ID' };
      }
      if (msg.problemId !== problemId) {
        return { ok: false, reason: 'PROBLEM_ID_MISMATCH' };
      }
      if (msg.navigationEpoch !== navigationEpoch) {
        return { ok: false, reason: 'NAVIGATION_EPOCH_MISMATCH' };
      }
      if (!ALLOWED_LANGS.has(msg.language)) {
        return { ok: false, reason: 'INVALID_LANGUAGE' };
      }
      if (typeof msg.sourceCode !== 'string' || msg.sourceCode.length === 0) {
        return { ok: false, reason: 'EMPTY_SOURCE_CODE' };
      }
      if (encoder.encode(msg.sourceCode).byteLength > MAX_CODE_UTF8_BYTES) {
        return { ok: false, reason: 'SOURCE_CODE_TOO_LARGE' };
      }
      if (!SHA256_RE.test(msg.sha256 || '')) {
        return { ok: false, reason: 'INVALID_SHA256' };
      }
      if (fillInProgress) {
        return { ok: false, reason: 'FILL_IN_PROGRESS' };
      }
      fillInProgress = true;
      try {
        const expectedNavEpoch = msg.navigationEpoch;
        const computed = await sha256Hex(msg.sourceCode);
        if (computed !== msg.sha256) {
          return { ok: false, reason: 'DIGEST_MISMATCH' };
        }
        const canonicalCode = canonicalizeFormCode(msg.sourceCode);
        const canonicalSha256 = await sha256Hex(canonicalCode);

        const classified = classifyPage(problemId);
        if (classified.pageState !== 'FORM_READY' || !classified.target) {
          return { ok: false, reason: classified.pageState };
        }

        const { form, textarea, select, codeMirror, inlineRadio } = classified.target;
        if (hasAttachedFile(form)) {
          return { ok: false, reason: 'FILE_INPUT_OCCUPIED' };
        }
        const langResult = findLanguageOption(select, msg.language);
        if (!langResult.ok) {
          return { ok: false, reason: langResult.reason };
        }

        // Rellenar exclusivamente el selector de código (y radio inlineSentCode si procede)
        // y el select de lenguaje. Nunca tocar campos ocultos, CSRF, contraseñas ni comentarios;
        // nunca autoenviar.
        if (inlineRadio && !inlineRadio.checked) {
          inlineRadio.checked = true;
          inlineRadio.dispatchEvent(new Event('input', { bubbles: true }));
          inlineRadio.dispatchEvent(new Event('change', { bubbles: true }));
        }
        setNativeValue(select, langResult.option.value);
        const validateStillValid = () =>
          isTargetStillValid(form, textarea, select, codeMirror, inlineRadio, expectedNavEpoch);
        if (codeMirror) {
          const fillResult = await fillCodeMirror3(codeMirror, canonicalCode, validateStillValid);
          if (!fillResult.ok) {
            return fillResult;
          }
        } else {
          setNativeValue(textarea, canonicalCode);
          if (!validateStillValid()) {
            return { ok: false, reason: 'FILL_ABORTED' };
          }
        }

        const entryId = window.navigation?.currentEntry?.id;
        const receipts = {
          CHANGED: crypto.randomUUID(), UNCHANGED: crypto.randomUUID(), UNKNOWN: crypto.randomUUID(),
        };
        filledSnapshot = {
          entryId,
          receipts,
          intentId: msg.intentId,
          pairEpoch: msg.pairEpoch,
          form,
          textarea,
          select,
          codeMirror,
          expectedCode: canonicalCode,
          originalSha256: msg.sha256,
          canonicalSha256,
          expectedSha256: msg.sha256,
          expectedLanguage: msg.language,
          inlineRadio,
          autoSubmitConsumed: false,
        };
        bindSubmitObserver(form);
        // R1: informar al SW antes de /authorize-submit si el control de envío es inequívoco.
        const submitControlCheck = locateSubmitControl(form);

        return {
          ok: true,
          filled: true,
          problemId,
          language: msg.language,
          entryId,
          receipts,
          hasUniqueSubmitControl: submitControlCheck.ok,
          submitControlReason: submitControlCheck.ok ? null : submitControlCheck.reason,
        };
      } finally {
        fillInProgress = false;
      }
    })()
      .then((res) => sendResponse(res))
      .catch(() => sendResponse({ ok: false, reason: 'FILL_ERROR' }));

    return true;
  });

  window.addEventListener('pagehide', () => {
    stopLateMountObserver();
  });

  window.addEventListener('pageshow', (event) => {
    if (event.persisted) {
      navigationEpoch += 1;
      filledSnapshot = null;
      reportPageReady();
    }
  });

  reportPageReady();
})();
