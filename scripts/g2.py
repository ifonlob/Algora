"""Laboratorio local desechable V23.

Por defecto arranca en modo offline (assist=false, lookup=false, RETOLAB_LOAD_SAMPLES=false).
Solo permite activar el puente MV3 (--assist) bajo autorización G1 vigente, no revocada y
exclusivamente dentro del laboratorio V23 aislado. lookup permanece siempre desactivado
mientras G2-B y JudgeOwnership sigan bloqueados.
"""

from __future__ import annotations

import argparse
from datetime import date, datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess as sp
import sys
import tempfile
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
os.chdir(ROOT)
os.umask(0o077)
LAB = ROOT / ".retolab/g2"
LAB.mkdir(parents=True, exist_ok=True)
STATE = LAB / "state.json"
AUDIT_LOG = LAB / "audit.jsonl"
HISTORY = "0691dc0ccdd2506fcf786ec7b6712185e1a243fc"
HOST = "127.0.0.1"
PERSONAL_DB_PORT = 55432
ENV = {k: os.environ[k] for k in ("PATH", "HOME", "XDG_RUNTIME_DIR", "DBUS_SESSION_BUS_ADDRESS")
       if k in os.environ}
ENV["LANG"] = "C.UTF-8"

G1_OPERATOR = "aceptaelreto.com"
G1_PROVENANCE = "https://aceptaelreto.com/doc/contact.php"
G1_MAX_EXPERIMENTAL_DAYS = 90
G1_MAX_FILE_BYTES = 16384
G1_REQUIRED_SCOPES_G2A = frozenset({
    "form_autofill",
    "passive_submission_id",
    "local_private_storage",
    "direct_ce_only",
})
G1_SCOPE_PASSIVE_VERDICT = "passive_submission_verdict"
G1_SCOPE_AUTO_SUBMIT = "user_initiated_auto_submit"
G1_SCOPE_BACKGROUND_TAB = "background_submission_tab"
G1_REQUIRED_SCOPES_G2A_PLUS = G1_REQUIRED_SCOPES_G2A | frozenset({G1_SCOPE_PASSIVE_VERDICT})
G1_REQUIRED_SCOPES_G2A_PLUS_PLUS = G1_REQUIRED_SCOPES_G2A_PLUS | frozenset({
    G1_SCOPE_AUTO_SUBMIT,
    G1_SCOPE_BACKGROUND_TAB,
})
G1_FORBIDDEN_SCOPES = frozenset({
    "ws_lookup",
    "auto_submit",
    "ce_scraping",
    "public_distribution",
    "credential_capture",
})
G1_ALLOWED_BROWSERS = frozenset({"chrome", "chromium", "brave"})
G1_ALLOWED_LANGUAGES = frozenset({"JAVA", "C", "CPP"})
EXTENSION_ID_RE = re.compile(r"^[a-p]{32}$")
MIGRATION_RE = re.compile(r"^V(\d+)__.*\.sql$")
ISO_DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
FORBIDDEN_KEY_FRAGMENTS = (
    "cookie",
    "password",
    "passwd",
    "token",
    "bearer",
    "secret",
    "email",
    "username",
    "personalname",
    "recipient",
    "privatekey",
    "authorization",
    "apikey",
    "sessionid",
)
FORBIDDEN_VALUE_RE = re.compile(
    r"(?:(?:/home|/Users)/[^\s'\"\\,;]+|[A-Za-z]:\\Users\\[^\s'\"/;]+|BEGIN (?:[A-Z0-9]+ )*PRIVATE KEY"
    r"|\bgh[pousr]_[A-Za-z0-9]{20,}\b|\bgithub_pat_[A-Za-z0-9_]{20,}\b"
    r"|\bsk-[A-Za-z0-9_-]{20,}\b|\b(?:AKIA|ASIA)[A-Z0-9]{16}\b|JSESSIONID"
    r"|\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b)",
    re.IGNORECASE,
)
BRIDGE_STATUS_PATH = "/judge/bridge/pair"


class G2ConfigError(ValueError):
    """Error fail-closed de configuración, autorización G1 o aislamiento V23."""


def _utc_now(now: datetime | None = None) -> datetime:
    if now is None:
        return datetime.now(timezone.utc)
    if now.tzinfo is None:
        return now.replace(tzinfo=timezone.utc)
    return now.astimezone(timezone.utc)


def _check_no_pii_or_secrets(obj, *, field: str = "root") -> None:
    if isinstance(obj, dict):
        for k, v in obj.items():
            if not isinstance(k, str):
                raise G2ConfigError(f"Clave no textual en manifiesto G1 ({field}).")
            norm = re.sub(r"[^a-z0-9]", "", k.lower())
            if any(frag in norm for frag in FORBIDDEN_KEY_FRAGMENTS):
                raise G2ConfigError(f"Clave prohibida de PII o secreto en manifiesto G1: {k!r}.")
            _check_no_pii_or_secrets(v, field=f"{field}.{k}")
    elif isinstance(obj, list):
        for idx, item in enumerate(obj):
            _check_no_pii_or_secrets(item, field=f"{field}[{idx}]")
    elif isinstance(obj, str):
        if FORBIDDEN_VALUE_RE.search(obj):
            raise G2ConfigError(f"Contenido prohibido de PII, ruta personal o secreto en {field}.")


def _parse_iso_date(raw, field_name: str) -> date:
    if not isinstance(raw, str) or not ISO_DATE_RE.fullmatch(raw):
        raise G2ConfigError(f"Campo {field_name} debe tener formato YYYY-MM-DD.")
    try:
        return date.fromisoformat(raw)
    except ValueError as exc:
        raise G2ConfigError(f"Fecha inválida en {field_name}: {raw!r}.") from exc


def _parse_valid_until(raw) -> tuple[datetime, str]:
    if not isinstance(raw, str) or not raw.strip():
        raise G2ConfigError("Campo validUntil ausente o inválido en manifiesto G1.")
    value = raw.strip()
    if ISO_DATE_RE.fullmatch(value):
        d = _parse_iso_date(value, "validUntil")
        return datetime(d.year, d.month, d.day, 23, 59, 59, tzinfo=timezone.utc), value
    if not re.fullmatch(
        r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?(?:Z|[+-]\d{2}:\d{2})",
        value,
    ):
        raise G2ConfigError(f"Timestamp validUntil inválido (exige ISO-8601 con 'T' y zona 'Z'/offset): {value!r}.")
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError as exc:
        raise G2ConfigError(f"Timestamp validUntil inválido: {value!r}.") from exc
    if parsed.tzinfo is None:
        raise G2ConfigError("validUntil debe incluir zona horaria UTC explícita o ser YYYY-MM-DD.")
    parsed_utc = parsed.astimezone(timezone.utc)
    return parsed_utc, parsed_utc.strftime("%Y-%m-%dT%H:%M:%SZ")


def validate_extension_ids(raw_ids) -> tuple[str, ...]:
    if raw_ids is None:
        raise G2ConfigError("Se requiere al menos un --extension-id de 32 letras [a-p] para --assist.")
    if isinstance(raw_ids, str):
        items = [raw_ids]
    else:
        items = list(raw_ids)
    validated: list[str] = []
    seen: set[str] = set()
    for item in items:
        if not isinstance(item, str):
            raise G2ConfigError("ID de extensión inválido: se esperaba cadena.")
        for part in item.split(","):
            candidate = part.strip()
            if not candidate or not EXTENSION_ID_RE.fullmatch(candidate):
                raise G2ConfigError(f"ID de extensión MV3 inválido (debe cumplir ^[a-p]{{32}}$): {candidate!r}.")
            if candidate not in seen:
                seen.add(candidate)
                validated.append(candidate)
    if not validated:
        raise G2ConfigError("Se requiere al menos un ID de extensión MV3 válido para --assist.")
    return tuple(validated)


def _reject_duplicate_json_keys(pairs: list[tuple[str, object]]) -> dict:
    result: dict = {}
    for key, value in pairs:
        if key in result:
            raise G2ConfigError(f"Clave JSON duplicada en manifiesto G1: {key!r}.")
        result[key] = value
    return result


def _reject_nonstandard_json_constant(token: str) -> object:
    raise G2ConfigError(f"Constante JSON no estándar prohibida en manifiesto G1: {token!r}.")


def validate_g1_authorization(
    path: Path | str,
    *,
    now: datetime | None = None,
    extension_ids: tuple[str, ...] | list[str] | None = None,
    require_verdict_observe: bool = False,
    require_background_tab: bool = False,
    require_auto_submit: bool = False,
) -> dict:
    auth_path = Path(path)
    if auth_path.is_symlink():
        raise G2ConfigError("Manifiesto G1 no puede ser un enlace simbólico.")
    if not auth_path.is_file():
        raise G2ConfigError("Manifiesto de autorización G1 inexistente o no accesible.")
    if auth_path.stat().st_size > G1_MAX_FILE_BYTES:
        raise G2ConfigError("Manifiesto G1 vacío o excede el tamaño máximo permitido.")
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0)
    try:
        fd = os.open(auth_path, flags)
    except OSError as exc:
        raise G2ConfigError("No se pudo abrir el manifiesto G1 de forma segura.") from exc
    with os.fdopen(fd, "rb") as fh:
        raw_bytes = fh.read(G1_MAX_FILE_BYTES + 1)
    if len(raw_bytes) == 0 or len(raw_bytes) > G1_MAX_FILE_BYTES:
        raise G2ConfigError("Manifiesto G1 vacío o excede el tamaño máximo permitido.")
    try:
        data = json.loads(
            raw_bytes.decode("utf-8"),
            object_pairs_hook=_reject_duplicate_json_keys,
            parse_constant=_reject_nonstandard_json_constant,
        )
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise G2ConfigError("Manifiesto G1 no es un JSON UTF-8 válido.") from exc
    if not isinstance(data, dict):
        raise G2ConfigError("Manifiesto G1 debe ser un objeto JSON.")

    _check_no_pii_or_secrets(data)

    if type(data.get("schemaVersion")) is not int or data.get("schemaVersion") != 1:
        raise G2ConfigError("Manifiesto G1: schemaVersion debe ser el entero 1.")
    if data.get("gate") != "G1":
        raise G2ConfigError("Manifiesto G1: gate debe ser 'G1'.")

    status = data.get("status")
    revoked = data.get("revoked")
    revoked_at = data.get("revokedAt")
    if status != "ACTIVE" or type(revoked) is not bool or revoked is not False or revoked_at is not None:
        raise G2ConfigError("Autorización G1 revocada o no activa; no se permite activar --assist.")

    if data.get("mode") != "G2_A_EXPERIMENTAL":
        raise G2ConfigError("Manifiesto G1: solo se admite mode='G2_A_EXPERIMENTAL'.")
    if data.get("operator") != G1_OPERATOR:
        raise G2ConfigError(f"Manifiesto G1: operator debe ser {G1_OPERATOR!r}.")
    if data.get("provenance") != G1_PROVENANCE:
        raise G2ConfigError(f"Manifiesto G1: provenance debe ser {G1_PROVENANCE!r}.")
    if type(data.get("manualSubmitOnly")) is not bool or data.get("manualSubmitOnly") is not True:
        raise G2ConfigError("Manifiesto G1: manualSubmitOnly debe ser true.")
    if type(data.get("lookupAllowed")) is not bool or data.get("lookupAllowed") is not False:
        raise G2ConfigError("Activación de lookup prohibida: G2-B sigue bloqueada por JudgeOwnership.")
    for forbidden_lookup_key in ("lookup", "lookupEnabled", "enableLookup"):
        if forbidden_lookup_key in data:
            val = data[forbidden_lookup_key]
            if val is not None and (type(val) is not bool or val is not False):
                raise G2ConfigError("Activación de lookup prohibida en manifiesto G1.")

    now_utc = _utc_now(now)
    received = _parse_iso_date(data.get("receivedDate"), "receivedDate")
    if received > now_utc.date():
        raise G2ConfigError("Manifiesto G1: receivedDate no puede estar en el futuro.")
    valid_until_dt, valid_until_str = _parse_valid_until(data.get("validUntil"))
    received_dt = datetime(received.year, received.month, received.day, 0, 0, 0, tzinfo=timezone.utc)
    if valid_until_dt < received_dt:
        raise G2ConfigError("Manifiesto G1: validUntil anterior a receivedDate.")
    if (valid_until_dt.date() - received).days > G1_MAX_EXPERIMENTAL_DAYS:
        raise G2ConfigError(
            f"Manifiesto G1: vigencia supera el máximo experimental de {G1_MAX_EXPERIMENTAL_DAYS} días."
        )
    if now_utc > valid_until_dt:
        raise G2ConfigError("Autorización G1 expirada; no se permite activar --assist.")

    scopes = data.get("scopes")
    if not isinstance(scopes, list) or not scopes or not all(isinstance(s, str) for s in scopes):
        raise G2ConfigError("Manifiesto G1: scopes debe ser una lista no vacía de cadenas.")
    scope_set = set(scopes)
    missing_scopes = sorted(G1_REQUIRED_SCOPES_G2A - scope_set)
    if missing_scopes:
        raise G2ConfigError(f"Manifiesto G1: alcance insuficiente para G2-A (faltan {missing_scopes}).")
    forbidden_present = sorted(G1_FORBIDDEN_SCOPES & scope_set)
    if forbidden_present:
        raise G2ConfigError(f"Manifiesto G1: alcances prohibidos presentes ({forbidden_present}).")
    unknown_scopes = sorted(scope_set - G1_REQUIRED_SCOPES_G2A_PLUS_PLUS)
    if unknown_scopes:
        raise G2ConfigError(f"Manifiesto G1: alcances no admitidos en allowlist G2-A/G2-A+/G2-A++ ({unknown_scopes}).")
    g2app_extras = scope_set & frozenset({G1_SCOPE_AUTO_SUBMIT, G1_SCOPE_BACKGROUND_TAB})
    if g2app_extras and (
        g2app_extras != frozenset({G1_SCOPE_AUTO_SUBMIT, G1_SCOPE_BACKGROUND_TAB})
        or G1_SCOPE_PASSIVE_VERDICT not in scope_set
    ):
        raise G2ConfigError(
            "Manifiesto G1: combinación parcial de alcances G2-A++ no admitida; se requieren los 7 alcances completos."
        )
    if require_verdict_observe and G1_SCOPE_PASSIVE_VERDICT not in scope_set:
        raise G2ConfigError(
            "Manifiesto G1: falta el alcance 'passive_submission_verdict' requerido para --verdict-observe."
        )
    if require_background_tab and G1_SCOPE_BACKGROUND_TAB not in scope_set:
        raise G2ConfigError(
            "Manifiesto G1: falta el alcance 'background_submission_tab' requerido para --background-tab."
        )
    if require_auto_submit and G1_SCOPE_AUTO_SUBMIT not in scope_set:
        raise G2ConfigError(
            "Manifiesto G1: falta el alcance 'user_initiated_auto_submit' requerido para --auto-submit."
        )

    browsers = data.get("browsers")
    if (not isinstance(browsers, list) or not browsers
            or not all(isinstance(b, str) and b in G1_ALLOWED_BROWSERS for b in browsers)):
        raise G2ConfigError("Manifiesto G1: browsers debe ser un subconjunto no vacío de chrome/chromium/brave.")

    languages = data.get("languages")
    if (not isinstance(languages, list) or not languages
            or not all(isinstance(lang, str) and lang in G1_ALLOWED_LANGUAGES for lang in languages)):
        raise G2ConfigError("Manifiesto G1: languages debe ser un subconjunto no vacío de JAVA/C/CPP.")

    allowed_ext: tuple[str, ...] | None = None
    if "allowedExtensionIds" in data and data["allowedExtensionIds"] is not None:
        raw_allowed = data["allowedExtensionIds"]
        if not isinstance(raw_allowed, list) or not raw_allowed:
            raise G2ConfigError("Manifiesto G1: allowedExtensionIds debe ser una lista no vacía.")
        manifest_ids: list[str] = []
        seen_manifest_ids: set[str] = set()
        for item in raw_allowed:
            if not isinstance(item, str) or not EXTENSION_ID_RE.fullmatch(item):
                raise G2ConfigError(
                    f"Manifiesto G1: elemento inválido en allowedExtensionIds ({item!r}); debe ser 32 letras [a-p] sin comas ni espacios."
                )
            if item not in seen_manifest_ids:
                seen_manifest_ids.add(item)
                manifest_ids.append(item)
        allowed_ext = tuple(manifest_ids)
        if extension_ids is not None:
            requested = validate_extension_ids(extension_ids)
            unauthorized = [eid for eid in requested if eid not in allowed_ext]
            if unauthorized:
                raise G2ConfigError(
                    f"ID de extensión no incluido en allowedExtensionIds del manifiesto G1: {unauthorized}."
                )

    return {
        "digest_sha256": hashlib.sha256(raw_bytes).hexdigest(),
        "operator": G1_OPERATOR,
        "provenance": G1_PROVENANCE,
        "mode": "G2_A_EXPERIMENTAL",
        "received_date": received.isoformat(),
        "valid_until": valid_until_str,
        "scopes": sorted(scope_set),
        "verdict_observe_allowed": G1_SCOPE_PASSIVE_VERDICT in scope_set,
        "background_tab_allowed": G1_SCOPE_BACKGROUND_TAB in scope_set,
        "auto_submit_allowed": G1_SCOPE_AUTO_SUBMIT in scope_set,
        "browsers": sorted(set(browsers)),
        "languages": sorted(set(languages)),
        "allowed_extension_ids": list(allowed_ext) if allowed_ext is not None else None,
    }


def _verify_sha256sums_file(sums_file: Path) -> None:
    if not sums_file.is_file():
        raise G2ConfigError("Falta .retolab/g2/extension/SHA256SUMS; ejecuta 'python3 scripts/g2.py prepare' en V23.")
    lines = [line.strip() for line in sums_file.read_text(encoding="utf-8").splitlines() if line.strip()]
    if not lines:
        raise G2ConfigError("SHA256SUMS de extensiones MV3 está vacío.")
    for line in lines:
        parts = line.split(None, 1)
        if len(parts) != 2 or not re.fullmatch(r"[0-9a-f]{64}", parts[0]):
            raise G2ConfigError("Formato inválido en SHA256SUMS de extensiones MV3.")
        expected_hash, rel_name = parts[0], parts[1].lstrip("*")
        if "/" in rel_name or "\\" in rel_name or rel_name in (".", ".."):
            raise G2ConfigError("Entrada de ruta inválida en SHA256SUMS.")
        target = sums_file.parent / rel_name
        if target.is_symlink() or not target.is_file():
            raise G2ConfigError(f"Falta paquete MV3 regular listado en SHA256SUMS: {rel_name}.")
        actual_hash = hashlib.sha256(target.read_bytes()).hexdigest()
        if actual_hash != expected_hash:
            raise G2ConfigError(f"Checksum MV3 no coincide para {rel_name}.")


def active_personal_compose_dirs() -> set[str]:
    dirs: set[str] = set()
    ids_raw = output("docker", "ps", "-aq")
    if not ids_raw:
        return dirs
    for cid in ids_raw.splitlines():
        cid = cid.strip()
        if not cid:
            continue
        info = output(
            "docker", "inspect", cid, "--format",
            '{{index .Config.Labels "algora.g2"}}|{{index .Config.Labels "com.docker.compose.project.working_dir"}}',
        )
        g2_label, workdir = (info.split("|", 1) + [""])[:2]
        if not g2_label and workdir:
            dirs.add(str(Path(workdir).resolve()))
    return dirs


def validate_v23_environment(
    root: Path = ROOT,
    *,
    lab: Path | None = None,
    assist: bool = False,
    database: str = "g2",
    active_compose_dirs: set[str] | None = None,
    verify_mv3_sums: bool = True,
) -> None:
    if database not in ("g2", "editor_flow", "editor_resume"):
        raise ValueError("Base de ensayo desconocida")
    if (root / ".env").exists() or list((root / "frontend").glob(".env*")):
        raise G2ConfigError("Se requiere worktree limpio sin .env.")
    if not assist:
        return

    if database != "g2":
        raise G2ConfigError("La modalidad --assist solo está permitida en la base desechable 'g2'.")

    mig_dir = root / "backend/src/main/resources/db/migration"
    v23_file = mig_dir / "V23__judge_request_budget.sql"
    if not v23_file.is_file():
        raise G2ConfigError("Entorno fuera de V23: falta la migración V23__judge_request_budget.sql.")
    versions = [
        int(m.group(1))
        for p in mig_dir.glob("V*__*.sql")
        if (m := MIGRATION_RE.fullmatch(p.name))
    ]
    if not versions or max(versions) != 23:
        raise G2ConfigError(f"Entorno fuera de V23: versión de esquema detectada={max(versions) if versions else 0}.")

    compose_dirs = active_personal_compose_dirs() if active_compose_dirs is None else active_compose_dirs
    if str(root.resolve()) in {str(Path(d).resolve()) for d in compose_dirs}:
        raise G2ConfigError("Aislamiento violado: no se permite activar --assist en el directorio de la instalación personal.")

    lab_dir = lab if lab is not None else (root / ".retolab/g2")
    if verify_mv3_sums:
        _verify_sha256sums_file(lab_dir / "extension/SHA256SUMS")


def build_api_command(
    jar: Path,
    *,
    assist: bool = False,
    verdict_observe: bool = False,
    background_tab: bool = False,
    auto_submit: bool = False,
    extension_ids: tuple[str, ...] | list[str] = (),
    lookup: bool = False,
    g1_auth: Path | str | None = None,
) -> list[str]:
    if lookup:
        raise G2ConfigError("Activación de lookup prohibida: G2-B bloqueada hasta acordar e implementar JudgeOwnership.")
    if verdict_observe and not assist:
        raise G2ConfigError("--verdict-observe exige --assist, --g1-auth y alcance G1 passive_submission_verdict.")
    if background_tab and not assist:
        raise G2ConfigError("--background-tab exige --assist, --g1-auth y alcance G1 background_submission_tab.")
    if auto_submit and not (assist and verdict_observe and background_tab):
        raise G2ConfigError(
            "--auto-submit exige --assist, --verdict-observe, --background-tab y los 7 alcances G1 de G2-A++."
        )
    cmd = [
        "java",
        "-jar",
        str(jar),
        f"--server.address={HOST}",
        "--retolab.judge.lookup-enabled=false",
        "--retolab.judge.receipt.enabled=false",
        (
            "--retolab.judge.bridge-verdict-observe-enabled=true"
            if (assist and verdict_observe)
            else "--retolab.judge.bridge-verdict-observe-enabled=false"
        ),
        (
            "--retolab.judge.bridge-background-tab-enabled=true"
            if (assist and background_tab)
            else "--retolab.judge.bridge-background-tab-enabled=false"
        ),
        (
            "--retolab.judge.bridge-auto-submit-enabled=true"
            if (assist and verdict_observe and background_tab and auto_submit)
            else "--retolab.judge.bridge-auto-submit-enabled=false"
        ),
    ]
    if assist:
        if g1_auth is None or not str(g1_auth).strip():
            raise G2ConfigError("Se requiere g1_auth para --assist.")
        auth_path = Path(g1_auth)
        if auth_path.is_symlink():
            raise G2ConfigError("Manifiesto G1 no puede ser un enlace simbólico.")
        validated = validate_extension_ids(extension_ids)
        cmd.append("--retolab.judge.bridge-enabled=true")
        cmd.append(f"--retolab.judge.bridge-extension-ids={','.join(validated)}")
        cmd.append(f"--retolab.judge.bridge-g1-auth-file={auth_path.resolve()}")
    else:
        cmd.append("--retolab.judge.bridge-enabled=false")
    return cmd


def record_audit_event(
    action: str,
    *,
    mode: str = "offline",
    result: str = "ok",
    reason: str | None = None,
    g1_summary: dict | None = None,
    extension_ids: tuple[str, ...] | list[str] = (),
    lab_name: str | None = None,
    api_port: int | None = None,
    verdict_observe: bool | None = None,
    background_tab: bool | None = None,
    auto_submit: bool | None = None,
    now: datetime | None = None,
    audit_log: Path | None = None,
) -> None:
    log_path = audit_log if audit_log is not None else (LAB / "audit.jsonl")
    log_path.parent.mkdir(parents=True, exist_ok=True)
    def _redact(value) -> str | None:
        if value is None:
            return None
        return FORBIDDEN_VALUE_RE.sub("<redacted>", str(value))

    assist_flag = mode in ("g2a_assist", "g2a_plus_assist", "g2a_plus_plus_assist")
    vo_flag = (mode in ("g2a_plus_assist", "g2a_plus_plus_assist")) if verdict_observe is None else bool(verdict_observe)
    bg_flag = (mode == "g2a_plus_plus_assist") if background_tab is None else bool(background_tab)
    as_flag = (mode == "g2a_plus_plus_assist") if auto_submit is None else bool(auto_submit)
    entry = {
        "timestamp_utc": _utc_now(now).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "action": action,
        "mode": mode,
        "assist": assist_flag,
        "verdict_observe": vo_flag,
        "background_tab": bg_flag,
        "auto_submit": as_flag,
        "lookup": False,
        "receipt": False,
        "result": result,
        "reason": _redact(reason),
        "lab_name": lab_name,
        "api_port": api_port,
        "extension_ids": list(extension_ids),
        "g1_provenance": _redact(g1_summary.get("provenance")) if g1_summary else None,
        "g1_valid_until": _redact(g1_summary.get("valid_until")) if g1_summary else None,
        "g1_digest_sha256": g1_summary.get("digest_sha256") if g1_summary else None,
    }
    line = json.dumps(entry, ensure_ascii=False) + "\n"
    fd = os.open(log_path, os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
    try:
        os.write(fd, line.encode("utf-8"))
    finally:
        os.close(fd)


def output(*args):
    return sp.check_output(args, text=True, env=ENV).strip()


def run(*args, cwd=ROOT, env=ENV):
    sp.run(args, cwd=cwd, env=env, check=True)


def jdk():
    for base in (LAB / "java/usr/lib/jvm", Path("/usr/lib/jvm")):
        for p in base.glob("java-17-openjdk-*"):
            if (p / "bin/javac").is_file():
                return p
    with tempfile.TemporaryDirectory(dir=LAB) as tmp:
        tmp = Path(tmp)
        run("apt-get", "download", "openjdk-17-jdk-headless", "openjdk-17-jre-headless", cwd=tmp)
        for deb in tmp.glob("*.deb"):
            run("dpkg-deb", "-x", deb, tmp / "java")
        # Los enlaces absolutos de Debian no existen dentro de Bubblewrap.
        for link in (tmp / "java/usr/lib/jvm").rglob("*"):
            if link.is_symlink() and str(link.readlink()).startswith("/etc/java-17-openjdk/"):
                source = tmp / "java" / link.readlink().relative_to("/")
                if source.is_file():
                    link.unlink()
                    shutil.copyfile(source, link)
        (tmp / "java").rename(LAB / "java")
    return next((LAB / "java/usr/lib/jvm").glob("java-17-openjdk-*"))


def package():
    run("scripts/package-extension.sh", "--out", LAB / "extension")
    run("sha256sum", "-c", "SHA256SUMS", cwd=LAB / "extension")


def prepare():
    if STATE.exists():
        sys.exit("Detén primero el laboratorio.")
    if (ROOT / ".env").exists() or list((ROOT / "frontend").glob(".env*")):
        sys.exit("Usa un worktree limpio sin .env.")
    for tool in "java javac gcc g++ docker systemctl systemd-run bwrap node npm git tar".split():
        if not shutil.which(tool):
            sys.exit(f"Falta {tool}")
    print("JDK de soluciones:", jdk())
    run("./mvnw", "-B", "-ntp", "-DskipTests", "clean", "package", cwd=ROOT / "backend")
    run("npm", "ci", "--no-audit", "--no-fund", cwd=ROOT / "frontend")
    run("npm", "run", "build", cwd=ROOT / "frontend")
    run("frontend/node_modules/.bin/playwright", "install", "chromium")
    archive = LAB / "historico"
    archive.mkdir(exist_ok=True)
    if not (archive / "AGENTS.md").exists():
        run("git", "archive", "-o", LAB / "local.tar", HISTORY, "AGENTS.md", ".agents",
            ".opencode", "docs/agentes.md", "docs/skills.md", "skills-lock.json")
        run("tar", "-xf", LAB / "local.tar", "-C", archive)
        (LAB / "local.tar").unlink()
    package()


def preflight_loopback_ports(
    *,
    api_options: tuple[int, ...] = (8741, 18741),
    web_options: tuple[int, ...] = (5173,),
    strict_web: bool = False,
) -> tuple[int, int]:
    """Comprueba puertos loopback antes de iniciar Docker o modificar estado (R4)."""
    api_port: int | None = None
    web_port: int | None = None
    occupied_api: list[int] = []
    occupied_web: list[int] = []

    for candidate in api_options:
        with socket.socket() as sock:
            try:
                sock.bind((HOST, candidate))
                api_port = sock.getsockname()[1]
                break
            except OSError:
                occupied_api.append(candidate)

    for candidate in web_options:
        with socket.socket() as sock:
            try:
                sock.bind((HOST, candidate))
                web_port = sock.getsockname()[1]
                break
            except OSError:
                occupied_web.append(candidate)

    if web_port is None and not strict_web:
        with socket.socket() as sock:
            sock.bind((HOST, 0))
            web_port = sock.getsockname()[1]

    errors: list[str] = []
    if api_port is None:
        errors.append(
            f"puertos API loopback ocupados {occupied_api} (requeridos para puente MV3/nativo o portátil)"
        )
    if web_port is None:
        errors.append(
            f"puertos web loopback ocupados {occupied_web} (requerido http://127.0.0.1:5173 para origen autorizado MV3)"
        )
    if errors:
        raise G2ConfigError(
            "Preflight de puertos fallido antes de iniciar servicios: "
            + "; ".join(errors)
            + ". Detén el proceso previo o la instancia existente y vuelve a intentarlo."
        )
    return api_port, web_port


def port(*options):
    for n in options:
        with socket.socket() as sock:
            try:
                sock.bind((HOST, n))
                return sock.getsockname()[1]
            except OSError:
                print("Ocupado:", n)
    sys.exit("Ambos puertos MV3 ocupados; no se modificó ningún servicio.")


def fetch(url):
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(url, timeout=3) as r:
        return r.read()


def inspect(state, *, now: datetime | None = None):
    for role in ("web", "api", "runner"):
        if sp.call(["systemctl", "--user", "is-active", "--quiet", f"{state['name']}-{role}"]):
            raise RuntimeError(f"No está activo: {role}")
    expected_assist = bool(state.get("assist", False))
    expected_verdict_observe = bool(state.get("verdict_observe", False))
    expected_background_tab = bool(state.get("background_tab", False))
    expected_auto_submit = bool(state.get("auto_submit", False))
    expected_ext_ids = tuple(state.get("extension_ids", ()))
    if expected_verdict_observe and not expected_assist:
        raise G2ConfigError("Estado inválido: verdict_observe=true requiere assist=true.")
    if expected_background_tab and not expected_assist:
        raise G2ConfigError("Estado inválido: background_tab=true requiere assist=true.")
    if expected_auto_submit and not (expected_assist and expected_verdict_observe and expected_background_tab):
        raise G2ConfigError("Estado inválido: auto_submit=true requiere assist, verdict_observe y background_tab.")
    if expected_assist:
        g1_auth = state.get("g1_auth")
        if not g1_auth:
            raise G2ConfigError("Estado --assist incompleto: falta referencia a manifiesto G1.")
        validated_ext_ids = validate_extension_ids(expected_ext_ids)
        summary = validate_g1_authorization(
            Path(g1_auth),
            now=now,
            extension_ids=validated_ext_ids,
            require_verdict_observe=expected_verdict_observe,
            require_background_tab=expected_background_tab,
            require_auto_submit=expected_auto_submit,
        )
        recorded_digest = state.get("g1_digest")
        if recorded_digest and summary["digest_sha256"] != recorded_digest:
            raise G2ConfigError("Manifiesto G1 modificado después del arranque; detén y reinicia el laboratorio.")

    api = f"http://{HOST}:{state['api']}/api/v1"
    web = f"http://{HOST}:{state['web']}"
    services = json.loads(fetch(api + "/services"))
    judge = services["judge"]
    profiles = sorted(services["runner"]["profiles"])
    if (not judge["manual"] or judge["lookup"] is not False
            or judge.get("receipt", False) is not False
            or bool(judge["assist"]) is not expected_assist
            or bool(judge.get("verdictObserve", False)) is not expected_verdict_observe
            or bool(judge.get("backgroundTab", False)) is not expected_background_tab
            or bool(judge.get("autoSubmit", False)) is not expected_auto_submit
            or profiles != ["C", "CPP", "JAVA"]):
        raise RuntimeError("Capacidades inesperadas")

    if expected_assist:
        bridge = json.loads(fetch(api + BRIDGE_STATUS_PATH))
        allowed = set(bridge.get("allowedExtensionIds", []))
        if not bridge.get("enabled") or allowed != set(expected_ext_ids):
            raise RuntimeError("Estado del puente MV3 no coincide con los IDs autorizados")

    fetch(web + "/api/v1/problems/116")
    print(web, api + "/services", profiles, judge)
    print("MV3:", {8741: "native", 18741: "portable"}.get(state["api"], "sin extensión (pruebas locales)"))


def local_docker():
    if os.environ.get("DOCKER_HOST") or os.environ.get("DOCKER_CONTEXT") or not output(
            "docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}").startswith("unix://"):
        sys.exit("Se requiere Docker local.")


def stop(state_file: Path = STATE, *, audit_log: Path | None = None):
    local_docker()
    if not state_file.exists():
        return
    state = json.loads(state_file.read_text(encoding="utf-8"))
    name = state.get("name", "")
    if not name.startswith("algora-g2-") or len(name) != 34 or not name[10:].isalnum():
        sys.exit("Estado no reconocido")

    errors: list[str] = []
    for role in ("web", "api", "runner"):
        unit = f"{name}-{role}.service"
        try:
            load_state = output("systemctl", "--user", "show", "-p", "LoadState", "--value", unit)
            if load_state == "loaded":
                run("systemctl", "--user", "stop", unit)
        except sp.CalledProcessError as exc:
            errors.append(f"unit:{role}:{exc.returncode}")
        sp.call(["systemctl", "--user", "reset-failed", unit], env=ENV, stdout=sp.DEVNULL, stderr=sp.DEVNULL)

    docker_rm_failed = False
    try:
        ids = output("docker", "ps", "-aq", "--no-trunc", "--filter", f"label=algora.g2={name}")
        if ids:
            for cid in ids.splitlines():
                cid = cid.strip()
                if cid:
                    try:
                        run("docker", "rm", "-f", cid)
                    except sp.CalledProcessError:
                        docker_rm_failed = True
    except sp.CalledProcessError as exc:
        errors.append(f"docker:{exc.returncode}")

    for role in ("web", "api", "runner"):
        (state_file.parent / (role + ".env")).unlink(missing_ok=True)

    # Verificar que no quedaron unidades activas ni contenedores del laboratorio antes de retirar state.json
    remaining_units = [
        role for role in ("web", "api", "runner")
        if sp.call(["systemctl", "--user", "is-active", "--quiet", f"{name}-{role}"], env=ENV) == 0
    ]
    remaining_containers = output("docker", "ps", "-aq", "--no-trunc", "--filter", f"label=algora.g2={name}")
    if docker_rm_failed and remaining_containers:
        errors.append("docker:rm_failed")
    mode = (
        "g2a_plus_plus_assist"
        if (state.get("assist") and (state.get("auto_submit") or state.get("background_tab")))
        else (
            "g2a_plus_assist"
            if (state.get("assist") and state.get("verdict_observe"))
            else ("g2a_assist" if state.get("assist") else "offline")
        )
    )
    if errors or remaining_units or remaining_containers:
        record_audit_event(
            "stop",
            mode=mode,
            result="incomplete",
            reason=f"errors={errors} units={remaining_units} containers={bool(remaining_containers)}",
            lab_name=name,
            api_port=state.get("api"),
            verdict_observe=bool(state.get("verdict_observe", False)),
            background_tab=bool(state.get("background_tab", False)),
            auto_submit=bool(state.get("auto_submit", False)),
            audit_log=audit_log,
        )
        raise RuntimeError(
            f"Parada incompleta de {name}: errors={errors}, unidades={remaining_units}, "
            f"contenedores={remaining_containers!r}. Conservado {state_file} para reintento."
        )

    state_file.unlink()
    record_audit_event(
        "stop",
        mode=mode,
        result="ok",
        lab_name=name,
        api_port=state.get("api"),
        verdict_observe=bool(state.get("verdict_observe", False)),
        background_tab=bool(state.get("background_tab", False)),
        auto_submit=bool(state.get("auto_submit", False)),
        audit_log=audit_log,
    )


def revoke(
    *,
    g1_auth: Path | str | None = None,
    reason: str = "revocacion_manual",
    state_file: Path = STATE,
    now: datetime | None = None,
    audit_log: Path | None = None,
) -> None:
    if not isinstance(reason, str) or not reason.strip():
        raise G2ConfigError("Se requiere un motivo anonimizado no vacío para revocar.")
    _check_no_pii_or_secrets(reason, field="reason")

    state_data = json.loads(state_file.read_text(encoding="utf-8")) if state_file.is_file() else None
    auth_path_raw = g1_auth or (state_data.get("g1_auth") if state_data else None)
    if auth_path_raw is None and state_data is None:
        raise G2ConfigError("No hay manifiesto G1 indicado ni laboratorio activo que revocar.")

    lab_name = state_data.get("name") if state_data else None
    api_port = state_data.get("api") if state_data else None
    g1_summary = None
    manifest_error: Exception | None = None
    try:
        if auth_path_raw is not None:
            auth_path = Path(auth_path_raw)
            if auth_path.is_symlink():
                raise G2ConfigError("Manifiesto G1 a revocar no puede ser un enlace simbólico.")
            if not auth_path.is_file():
                raise G2ConfigError("Manifiesto G1 a revocar inexistente.")
            if auth_path.stat().st_size > G1_MAX_FILE_BYTES:
                raise G2ConfigError("Manifiesto G1 a revocar excede el tamaño máximo permitido.")
            try:
                data = json.loads(
                    auth_path.read_text(encoding="utf-8"),
                    object_pairs_hook=_reject_duplicate_json_keys,
                    parse_constant=_reject_nonstandard_json_constant,
                )
            except (UnicodeDecodeError, json.JSONDecodeError) as exc:
                raise G2ConfigError("Manifiesto G1 inválido al revocar.") from exc
            if not isinstance(data, dict):
                raise G2ConfigError("Manifiesto G1 inválido al revocar.")
            _check_no_pii_or_secrets(data)
            now_iso = _utc_now(now).strftime("%Y-%m-%dT%H:%M:%SZ")
            data["status"] = "REVOKED"
            data["revoked"] = True
            data["revokedAt"] = now_iso
            data["revocationReason"] = reason.strip()
            encoded = (json.dumps(data, indent=2, ensure_ascii=False, allow_nan=False) + "\n").encode("utf-8")
            tmp_path = auth_path.with_suffix(auth_path.suffix + f".tmp.{secrets.token_hex(6)}")
            fd = os.open(tmp_path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            try:
                with os.fdopen(fd, "wb") as fh:
                    fh.write(encoded)
                    fh.flush()
                    os.fsync(fh.fileno())
                os.replace(tmp_path, auth_path)
            except BaseException:
                tmp_path.unlink(missing_ok=True)
                raise
            g1_summary = {
                "provenance": data.get("provenance"),
                "valid_until": data.get("validUntil"),
                "digest_sha256": hashlib.sha256(encoded).hexdigest(),
            }
    except Exception as exc:
        manifest_error = exc
    finally:
        if state_file.is_file():
            stop(state_file=state_file, audit_log=audit_log)

    revoke_mode = (
        "g2a_plus_plus_assist"
        if (state_data and state_data.get("assist") and (state_data.get("auto_submit") or state_data.get("background_tab")))
        else ("g2a_plus_assist" if (state_data and state_data.get("assist") and state_data.get("verdict_observe")) else "g2a_assist")
    )
    record_audit_event(
        "revoke",
        mode=revoke_mode,
        result="ok" if manifest_error is None else "stopped_with_manifest_error",
        reason=reason.strip() if manifest_error is None else str(manifest_error),
        g1_summary=g1_summary,
        lab_name=lab_name,
        api_port=api_port,
        verdict_observe=bool(state_data.get("verdict_observe", False)) if state_data else False,
        background_tab=bool(state_data.get("background_tab", False)) if state_data else False,
        auto_submit=bool(state_data.get("auto_submit", False)) if state_data else False,
        now=now,
        audit_log=audit_log,
    )
    if manifest_error is not None:
        raise manifest_error


def start(
    database: str = "g2",
    state_file: Path = STATE,
    *,
    assist: bool = False,
    verdict_observe: bool = False,
    background_tab: bool = False,
    auto_submit: bool = False,
    g1_auth: Path | str | None = None,
    extension_ids: tuple[str, ...] | list[str] = (),
    lookup: bool = False,
    now: datetime | None = None,
    audit_log: Path | None = None,
):
    if lookup:
        raise G2ConfigError("Activación de lookup prohibida: G2-B bloqueada hasta acordar e implementar JudgeOwnership.")
    if verdict_observe and not assist:
        raise G2ConfigError("--verdict-observe exige --assist, --g1-auth y alcance G1 passive_submission_verdict.")
    if background_tab and not assist:
        raise G2ConfigError("--background-tab exige --assist, --g1-auth y alcance G1 background_submission_tab.")
    if auto_submit and not (assist and verdict_observe and background_tab):
        raise G2ConfigError(
            "--auto-submit exige --assist, --verdict-observe, --background-tab y los 7 alcances G1 de G2-A++."
        )
    local_docker()
    mode = (
        "g2a_plus_plus_assist"
        if (assist and (auto_submit or background_tab))
        else ("g2a_plus_assist" if (assist and verdict_observe) else ("g2a_assist" if assist else "offline"))
    )

    validated_ext_ids: tuple[str, ...] = ()
    g1_summary: dict | None = None
    g1_auth_resolved: Path | None = None
    try:
        if state_file.exists():
            raise G2ConfigError("El laboratorio ya está activo (existe state.json); ejecuta stop primero.")
        validate_v23_environment(ROOT, lab=LAB, assist=assist, database=database)
        if assist:
            if g1_auth is None:
                raise G2ConfigError("Se requiere --g1-auth <manifiesto.json> para activar --assist.")
            validated_ext_ids = validate_extension_ids(extension_ids)
            auth_candidate = Path(g1_auth)
            if auth_candidate.is_symlink():
                raise G2ConfigError("Manifiesto G1 no puede ser un enlace simbólico.")
            g1_auth_resolved = auth_candidate.resolve()
            g1_summary = validate_g1_authorization(
                g1_auth_resolved,
                now=now,
                extension_ids=validated_ext_ids,
                require_verdict_observe=verdict_observe,
                require_background_tab=background_tab,
                require_auto_submit=auto_submit,
            )
    except G2ConfigError as exc:
        record_audit_event(
            "start_rejected",
            mode=mode,
            result="rejected",
            reason=str(exc),
            extension_ids=validated_ext_ids,
            verdict_observe=bool(assist and verdict_observe),
            background_tab=bool(assist and background_tab),
            auto_submit=bool(assist and verdict_observe and background_tab and auto_submit),
            now=now,
            audit_log=audit_log,
        )
        raise

    jars = [p for p in (ROOT / "backend/target").glob("retolab-*.jar") if not p.name.endswith(".original")]
    if len(jars) != 1:
        raise G2ConfigError("Se esperaba exactamente un JAR en backend/target/retolab-*.jar; ejecuta prepare.")
    jar = jars[0]
    java = jdk()
    name = "algora-g2-" + secrets.token_hex(12)
    # La vista de pruebas tiene su propia raíz, salida y puertos, separados del laboratorio activo.
    preview = [] if database == "g2" else [str(state_file.parent), "--config", str(ROOT / "frontend/vite.config.ts")]
    if not preview:
        api_port, web_port = preflight_loopback_ports(
            api_options=(8741, 18741),
            web_options=(5173,),
            strict_web=bool(assist),
        )
    else:
        api_port, web_port = preflight_loopback_ports(
            api_options=(0,),
            web_options=(0,),
            strict_web=True,
        )
    state = dict(
        name=name,
        api=api_port,
        web=web_port,
        runner=port(0),
        assist=bool(assist),
        verdict_observe=bool(assist and verdict_observe),
        background_tab=bool(assist and background_tab),
        auto_submit=bool(assist and verdict_observe and background_tab and auto_submit),
        lookup=False,
        receipt=False,
    )
    if assist:
        state["g1_auth"] = str(g1_auth_resolved)
        state["g1_digest"] = g1_summary["digest_sha256"]
        state["g1_valid_until"] = g1_summary["valid_until"]
        state["extension_ids"] = list(validated_ext_ids)

    with state_file.open("x", encoding="utf-8") as f:
        json.dump(state, f)
    try:
        password = secrets.token_hex(24)
        run("docker", "run", "-d", "--rm", "--label", f"algora.g2={name}", "--name", name,
            "--tmpfs", "/var/lib/postgresql/data", "-p", "127.0.0.1::5432",
            "-e", "POSTGRES_USER=g2", "-e", f"POSTGRES_DB={database}", "-e", "POSTGRES_PASSWORD", "postgres:17-alpine",
            env=ENV | {"POSTGRES_PASSWORD": password})
        db = output("docker", "port", name, "5432/tcp")
        if not db.startswith(HOST + ":") or not db.split(":")[1].isdigit():
            raise RuntimeError("Puerto de base no local")
        if int(db.split(":")[1]) == PERSONAL_DB_PORT:
            raise RuntimeError("Aislamiento violado: puerto reservado para base personal (55432).")
        for _ in range(60):
            if sp.call(["docker", "exec", name, "pg_isready", "-h", HOST, "-U", "g2", "-d", database],
                       env=ENV, stdout=sp.DEVNULL) == 0:
                break
            time.sleep(.5)
        else:
            raise RuntimeError("PG17 no disponible")

        def launch(role, extra, *cmd):
            # Los secretos no se pasan por argv; el lanzador filtra el entorno.
            env = ENV | extra
            file = state_file.parent / (role + ".env")
            file.unlink(missing_ok=True)
            flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0)
            fd = os.open(file, flags, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                fh.write("".join(f"{k}={v}\n" for k, v in extra.items()))
                fh.flush()
            run("systemd-run", "--user", "--collect", "--quiet", f"--unit={name}-{role}",
                "--setenv=PATH", f"--working-directory={ROOT / 'frontend' if role == 'web' else ROOT}",
                "-p", f"EnvironmentFile={file}",
                "python3", "-c", "import os,sys; os.execvpe(sys.argv[2],sys.argv[2:],"
                "{k:os.environ[k] for k in sys.argv[1].split(',')})", ",".join(env), *cmd)

        shared = dict(RETOLAB_RUNNER_TOKEN=secrets.token_hex(32), RETOLAB_RUNNER_PORT=str(state["runner"]))
        ports = dict(RETOLAB_API_PORT=str(state["api"]), RETOLAB_WEB_PORT=str(state["web"]))
        launch("runner", shared | dict(RETOLAB_SANDBOX_JDK=str(java)), "python3", "runner/server.py")
        api_cmd = build_api_command(
            jar,
            assist=assist,
            verdict_observe=verdict_observe,
            background_tab=background_tab,
            auto_submit=auto_submit,
            extension_ids=validated_ext_ids,
            lookup=False,
            g1_auth=g1_auth_resolved,
        )
        launch("api", shared | ports | dict(RETOLAB_JDBC_URL=f"jdbc:postgresql://{db}/{database}",
               RETOLAB_DB_USER="g2", RETOLAB_DB_PASSWORD=password, RETOLAB_LOAD_SAMPLES="false",
               RETOLAB_AI_URL="http://127.0.0.1:1"), *api_cmd)
        launch("web", ports, str(Path(shutil.which("node")).resolve()), "node_modules/vite/bin/vite.js",
               "preview", *preview, "--host", HOST, "--port", ports["RETOLAB_WEB_PORT"], "--strictPort")
        for _ in range(60):
            time.sleep(1)
            try:
                inspect(state, now=now)
                if assist:
                    fv = output(
                        "docker", "exec", name, "psql", "-XAt", "-U", "g2", "-d", database,
                        "-c", "SELECT max(version::int), bool_and(success) FROM flyway_schema_history;",
                    )
                    if fv != "23|t":
                        raise RuntimeError(f"Esquema Flyway inesperado en V23: {fv}")
                record_audit_event(
                    "start",
                    mode=mode,
                    result="ok",
                    g1_summary=g1_summary,
                    extension_ids=validated_ext_ids,
                    lab_name=name,
                    api_port=state["api"],
                    verdict_observe=bool(assist and verdict_observe),
                    background_tab=bool(assist and background_tab),
                    auto_submit=bool(assist and verdict_observe and background_tab and auto_submit),
                    now=now,
                    audit_log=audit_log,
                )
                return state
            except (OSError, RuntimeError):
                pass
        raise RuntimeError("Laboratorio incompleto; revisa journalctl --user -u " + name + "-*")
    except BaseException:
        stop(state_file, audit_log=audit_log)
        raise
    finally:
        for role in ("web", "api", "runner"):
            (state_file.parent / (role + ".env")).unlink(missing_ok=True)


def parse_cli(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        prog="python3 scripts/g2.py",
        description="Laboratorio local desechable V23 (offline por defecto; --assist solo bajo G1 G2-A).",
    )
    sub = parser.add_subparsers(dest="action", required=True)
    sub.add_parser("prepare", help="Compila JAR, frontend y extensiones MV3")
    sub.add_parser("package", help="Empaqueta extensiones MV3 y verifica SHA256SUMS")
    sub.add_parser("status", help="Inspecciona el laboratorio activo")
    sub.add_parser("stop", help="Detiene y limpia el laboratorio activo")

    p_start = sub.add_parser("start", help="Inicia el laboratorio V23")
    p_start.add_argument("--assist", action="store_true", help="Activa puente MV3 en modo G2-A experimental")
    p_start.add_argument(
        "--verdict-observe",
        action="store_true",
        help="Activa observación pasiva de veredicto en página (G2-A+); exige --assist y alcance G1 passive_submission_verdict",
    )
    p_start.add_argument(
        "--background-tab",
        action="store_true",
        help="Activa pestaña secundaria del juez gestionada por la extensión (G2-A++); exige --assist y alcance G1 background_submission_tab",
    )
    p_start.add_argument(
        "--auto-submit",
        action="store_true",
        help="Activa envío único iniciado desde Algora (G2-A++); exige --assist, --verdict-observe, --background-tab y los 7 alcances G1",
    )
    p_start.add_argument("--g1-auth", type=Path, default=None, help="Ruta al manifiesto JSON de autorización G1")
    p_start.add_argument("--extension-id", action="append", default=None, help="ID de 32 letras [a-p] autorizado")
    p_start.add_argument("--lookup", "--lookup-enabled", dest="lookup", action="store_true",
                         help="Prohibido: rechazado fail-closed mientras G2-B esté bloqueada")

    p_revoke = sub.add_parser("revoke", help="Revoca manifiesto G1 y detiene el laboratorio inmediatamente")
    p_revoke.add_argument("--g1-auth", type=Path, default=None, help="Ruta al manifiesto JSON G1 a revocar")
    p_revoke.add_argument("--reason", default="revocacion_manual", help="Motivo anonimizado de la revocación")

    p_verify = sub.add_parser("verify-g1", help="Valida un manifiesto G1 sin arrancar el laboratorio")
    p_verify.add_argument("--g1-auth", type=Path, required=True, help="Ruta al manifiesto JSON G1")
    p_verify.add_argument("--extension-id", action="append", default=None, help="ID(s) de extensión opcionales")
    p_verify.add_argument(
        "--verdict-observe",
        action="store_true",
        help="Exige el alcance G1 passive_submission_verdict (G2-A+)",
    )
    p_verify.add_argument(
        "--background-tab",
        action="store_true",
        help="Exige el alcance G1 background_submission_tab (G2-A++)",
    )
    p_verify.add_argument(
        "--auto-submit",
        action="store_true",
        help="Exige el alcance G1 user_initiated_auto_submit (G2-A++)",
    )

    args = parser.parse_args(argv)
    if args.action == "start":
        if args.lookup:
            raise G2ConfigError("Activación de lookup prohibida: G2-B bloqueada hasta acordar e implementar JudgeOwnership.")
        if args.verdict_observe and not args.assist:
            raise G2ConfigError("--verdict-observe exige --assist, --g1-auth y alcance G1 passive_submission_verdict.")
        if args.background_tab and not args.assist:
            raise G2ConfigError("--background-tab exige --assist, --g1-auth y alcance G1 background_submission_tab.")
        if args.auto_submit and not (args.assist and args.verdict_observe and args.background_tab):
            raise G2ConfigError(
                "--auto-submit exige --assist, --verdict-observe, --background-tab y los 7 alcances G1 de G2-A++."
            )
        if args.assist:
            if args.g1_auth is None:
                raise G2ConfigError("--assist exige --g1-auth <manifiesto.json>.")
            if not args.extension_id:
                raise G2ConfigError("--assist exige al menos un --extension-id de 32 letras [a-p].")
            args.extension_ids = validate_extension_ids(args.extension_id)
        else:
            if args.g1_auth is not None or args.extension_id is not None:
                raise G2ConfigError("--g1-auth y --extension-id solo pueden usarse junto con --assist.")
            args.extension_ids = ()
    elif args.action == "verify-g1":
        args.extension_ids = validate_extension_ids(args.extension_id) if args.extension_id else None
    return args


def main(argv: list[str] | None = None) -> int:
    import fcntl
    lock = (LAB / "lock").open("a")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    try:
        args = parse_cli(sys.argv[1:] if argv is None else argv)
        if args.action == "prepare":
            prepare()
        elif args.action == "package":
            package()
        elif args.action == "status":
            if not STATE.is_file():
                sys.exit("Laboratorio V23 detenido (no existe .retolab/g2/state.json).")
            inspect(json.loads(STATE.read_text(encoding="utf-8")))
        elif args.action == "stop":
            stop()
        elif args.action == "start":
            start(
                assist=args.assist,
                verdict_observe=args.verdict_observe,
                background_tab=args.background_tab,
                auto_submit=args.auto_submit,
                g1_auth=args.g1_auth,
                extension_ids=args.extension_ids,
                lookup=args.lookup,
            )
        elif args.action == "revoke":
            revoke(g1_auth=args.g1_auth, reason=args.reason)
        elif args.action == "verify-g1":
            summary = validate_g1_authorization(
                args.g1_auth,
                extension_ids=args.extension_ids,
                require_verdict_observe=args.verdict_observe,
                require_background_tab=args.background_tab,
                require_auto_submit=args.auto_submit,
            )
            print(json.dumps(summary, indent=2, ensure_ascii=False))
        return 0
    except G2ConfigError as exc:
        sys.exit(f"BLOQUEADO: {exc}")


if __name__ == "__main__":
    raise SystemExit(main())
