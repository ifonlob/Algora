#!/usr/bin/env python3
"""Protocolo interactivo G2 para Java, C y C++ con envío humano y verificación de aprendizaje adaptativo.

Sin acceso automático al juez real, sin credenciales/cookies y sin modificar flags.
Mantiene G1 pendiente por defecto: exige acreditación explícita antes de continuar.
"""

import argparse
from datetime import date, datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import uuid

ROOT = Path(__file__).resolve().parents[2]
LAB = ROOT / ".retolab/g2"
STATE_FILE = LAB / "state.json"
LANGUAGES = ("JAVA", "C", "CPP")
BROWSERS = (
    ("chrome", "Google Chrome (aislado)"),
    ("brave", "Brave Browser (Shields activo)"),
    ("chromium", "Playwright Chromium"),
)

FORBIDDEN_BACKUP_TABLES = {
    "judge_profile",
    "judge_intent",
    "judge_intent_event",
    "judge_poll_scope",
    "judge_request_gate",
    "judge_submission_budget",
}


def fetch_json(url: str) -> dict:
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(url, timeout=5) as resp:
        return json.loads(resp.read().decode("utf-8"))


def psql_query(container: str, dbname: str, user: str, query: str) -> str:
    return subprocess.check_output(
        ["docker", "exec", container, "psql", "-XAt", "-U", user, "-d", dbname, "-c", query],
        text=True,
    ).strip()


def snapshot_db(container: str, dbname: str, user: str) -> dict:
    tables = (
        "official_result",
        "judge_link",
        "practice_session",
        "learning_observation",
        "bkt_shadow_snapshot",
        "elo_shadow_snapshot",
        "fsrs_shadow_snapshot",
        "elo_anchor",
        "adaptive_decision",
        "adaptive_choice",
    )
    sql = "SELECT " + ", ".join(f"(SELECT count(*) FROM {t})" for t in tables) + ";"
    counts_raw = psql_query(container, dbname, user, sql).split("|")
    counts = {t: int(v) for t, v in zip(tables, counts_raw)}

    latest_link = psql_query(
        container,
        dbname,
        user,
        "SELECT COALESCE(json_agg(row_to_json(x)), '[]'::json)::text FROM ("
        "SELECT problem_id, language, channel, remote_evidence, binding, verdict "
        "FROM judge_link ORDER BY observed_at DESC NULLS LAST, official_result_id DESC LIMIT 5"
        ") x;",
    )
    return {"counts": counts, "latest_links": json.loads(latest_link or "[]")}


def verify_pre_attestation(before: dict, current: dict) -> list[str]:
    errors = []
    if current["counts"]["official_result"] != before["counts"]["official_result"]:
        errors.append("INV-04/INV-15 violado: official_result cambió antes de la atestación humana.")
    if current["counts"]["learning_observation"] != before["counts"]["learning_observation"]:
        errors.append("INV-04/INV-15 violado: learning_observation cambió antes de la atestación humana.")
    if current["counts"]["judge_link"] != before["counts"]["judge_link"]:
        errors.append("judge_link no debe escribirse antes de la confirmación humana.")
    return errors


def verify_adaptive_learning(
    api_base: str,
    before: dict,
    after: dict,
    *,
    expected_language: str,
    expected_channel: str,
) -> dict:
    errors = []
    deltas = {k: after["counts"][k] - before["counts"][k] for k in before["counts"]}

    if deltas["official_result"] != 1:
        errors.append(f"Se esperaba delta +1 en official_result, obtenido {deltas['official_result']}")
    if deltas["judge_link"] != 1:
        errors.append(f"Se esperaba delta +1 en judge_link, obtenido {deltas['judge_link']}")
    if deltas["learning_observation"] != 1:
        errors.append(f"Se esperaba delta +1 en learning_observation, obtenido {deltas['learning_observation']}")

    links = after["latest_links"]
    matched = [
        lnk for lnk in links
        if lnk.get("language") == expected_language
        and lnk.get("channel") == expected_channel
        and lnk.get("binding") == "DECLARADO"
    ]
    if not matched:
        errors.append(
            f"No se encontró judge_link reciente con language={expected_language}, "
            f"channel={expected_channel}, binding=DECLARADO (links={links})"
        )

    progress = fetch_json(f"{api_base}/progress")
    recommendations = fetch_json(f"{api_base}/recommendations")
    backup = fetch_json(f"{api_base}/backup")
    if backup.get("version") != 6:
        errors.append(f"Se esperaba backup versión 6 con judge_link, obtenido {backup.get('version')}")
    leaked = FORBIDDEN_BACKUP_TABLES.intersection(backup.get("tables", {}).keys())
    if leaked:
        errors.append(f"Backup v6 expone tablas operativas/secretas prohibidas: {sorted(leaked)}")
    for link_row in backup.get("tables", {}).get("judge_link", []):
        if "imported_history" in link_row:
            errors.append("Backup v6 no debe exportar imported_history.")

    return {
        "ok": not errors,
        "errors": errors,
        "deltas": deltas,
        "backup_version": backup.get("version"),
        "progress_keys": sorted(progress.keys()),
        "recommendations_count": len(recommendations.get("items", recommendations))
        if isinstance(recommendations, (dict, list)) else 0,
    }


def detect_browsers() -> dict:
    chrome_bin = LAB / "chrome/opt/google/chrome/google-chrome"
    brave_bin = next(
        (p for p in (shutil.which("brave-browser"), "/usr/bin/brave-browser", "/usr/bin/brave") if p and Path(p).is_file()),
        None,
    )
    chromium_bin = next(
        iter(sorted((Path.home() / ".cache/ms-playwright").glob("chromium-*/chrome-linux*/chrome"), reverse=True)),
        None,
    )
    return {
        "chrome": str(chrome_bin) if chrome_bin.is_file() else None,
        "brave": brave_bin,
        "chromium": str(chromium_bin) if chromium_bin and chromium_bin.is_file() else None,
    }


def check_v23_lab(api_base: str, container: str, dbname: str, user: str) -> dict:
    if ":55432" in api_base:
        raise SystemExit("BLOQUEADO: no se permite usar la base personal (puerto 55432).")
    fv = psql_query(container, dbname, user, "SELECT max(version::int), bool_and(success) FROM flyway_schema_history;")
    ver_s, ok_s = fv.split("|")
    if int(ver_s) != 23 or ok_s != "t":
        raise SystemExit(f"BLOQUEADO: se requiere esquema Flyway V23 íntegro, detectado {fv}.")
    services = fetch_json(f"{api_base}/services")
    judge = services.get("judge", {})
    if not judge.get("manual"):
        raise SystemExit("BLOQUEADO: D+ manual no está activo en la instancia.")
    profiles = sorted(services.get("runner", {}).get("profiles", []))
    return {"flyway": int(ver_s), "profiles": profiles, "judge": judge}


def ask_yes_no(prompt: str, *, gate_name: str = "") -> bool:
    ans = input(f"{prompt} [sí/NO] ").strip().lower()
    if ans not in ("sí", "si", "s"):
        if gate_name:
            print(f"\nDETENIDO ({gate_name}). Sin acceso al juez real. Mantener D+ y G1 pendiente.")
        else:
            print("\nDETENIDO. Registrar paso y causa anonimizados. Mantener D+.")
        return False
    return True


def render_anonymized_report(records: list[dict], *, mode: str) -> str:
    now = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    lines = [
        f"# Evidencia anonimizada — Protocolo interactivo G2 ({mode})",
        "",
        f"- **Fecha UTC:** `{now}`",
        "- **Privacidad:** sin cookies, sin tokens, sin credenciales, sin rutas personales ni IDs remotos reales.",
        "",
        "| Navegador | Lenguaje | Envío humano | Pre-atestación (0 escrituras) | Δ `official_result` | Δ `judge_link` | Δ `learning_observation` | Backup v6 limpio | Resultado |",
        "|---|---|---|---|---|---|---|---|---|",
    ]
    for rec in records:
        v = rec["verification"]
        d = v["deltas"]
        lines.append(
            f"| {rec['browser']} | `{rec['language']}` | {rec['human_submit']} | "
            f"{'OK' if rec['pre_attestation_ok'] else 'FALLO'} | "
            f"+{d['official_result']} | +{d['judge_link']} | +{d['learning_observation']} | "
            f"v{v['backup_version']} | {'PASS' if v['ok'] else 'FAIL'} |"
        )
    lines.append("")
    return "\n".join(lines)


def run_self_test() -> int:
    """Valida el protocolo G2 en local sin juez real: (1) parada G1 pendiente y (2) verificación adaptativa JAVA/C/CPP."""
    sys.path[:0] = [str(ROOT / "scripts/ci")]
    import upgrade  # noqa: E402

    # 1) Verificar que el bloqueo G1 detiene antes de cualquier interacción real.
    saved_stdin = sys.stdin
    try:
        sys.stdin = io.StringIO("sí\nno\n")
        assert ask_yes_no("¿G0 ratificada?", gate_name="G0") is True
        assert ask_yes_no("¿G1 auténtica acreditada?", gate_name="G1 PENDIENTE") is False
    finally:
        sys.stdin = saved_stdin

    # 2) Verificar lógica de comprobación adaptativa JAVA, C y CPP en contenedor PG17 efímero (sin tocar V23 activo).
    jars = [p for p in (ROOT / "backend/target").glob("retolab-*.jar") if not p.name.endswith(".original")]
    if not jars:
        raise RuntimeError("No se encontró backend/target/retolab-*.jar para --self-test.")
    jar = jars[0]

    secret = secrets.token_hex(24)
    cid = upgrade.command(
        "docker", "run", "--rm", "-d", "--tmpfs", "/var/lib/postgresql/data",
        "-e", f"POSTGRES_PASSWORD={secret}", "-p", "127.0.0.1::5432", upgrade.POSTGRES,
    )
    records = []
    try:
        upgrade.wait(lambda: subprocess.call(
            ["docker", "exec", cid, "pg_isready", "-h", "127.0.0.1", "-U", "postgres"],
            stdout=subprocess.DEVNULL,
        ) == 0)
        upgrade.command("docker", "exec", "-u", "postgres", cid, "createdb", "-U", "postgres", "g2_selftest")

        with upgrade.backend(jar, cid, secret, "g2_selftest") as api:
            # Extraer URL base del closure de upgrade.backend no es necesario; comprobamos en puerto directo via helper:
            ws = api("workspace")
            # Usar la misma lógica de comprobación sobre API directa + SQL
            # Re-leemos el puerto desde el backend levantado buscando qué API responde:
            fv = psql_query(cid, "g2_selftest", "postgres", "SELECT max(version::int), bool_and(success) FROM flyway_schema_history;")
            assert fv == "23|t", fv

            samples = {
                "JAVA": (116, "class Main { public static void main(String[] a) {} }\n"),
                "C": (117, "#include <stdio.h>\nint main(void){return 0;}\n"),
                "CPP": (621, "#include <iostream>\nint main(){return 0;}\n"),
            }
            for idx, (lang, (pid, code)) in enumerate(samples.items(), start=1):
                before = snapshot_db(cid, "g2_selftest", "postgres")
                is_review = (idx == 3)
                session = api("sessions", "POST", {"problemId": pid, "goal": f"G2 self-test {lang}", "minutes": 25, "review": is_review}, ws)
                api(f"problems/{pid}/draft?language={lang}", "PUT", {"code": code, "language": lang, "version": None}, ws)
                rev = api(f"problems/{pid}/revisions", "POST", {"code": code, "language": lang, "name": f"Rev {lang}"}, ws)
                intent = api(
                    f"problems/{pid}/judge-submissions",
                    "POST",
                    {
                        "clientOperationId": str(uuid.uuid4()),
                        "revisionId": rev["id"],
                        "language": lang,
                        "channel": "D_PLUS",
                        "sessionId": session["id"],
                    },
                    ws,
                )
                # Antes de atestación humana: 0 escrituras académicas (INV-04 / INV-15)
                mid = snapshot_db(cid, "g2_selftest", "postgres")
                pre_errors = verify_pre_attestation(before, mid)
                assert not pre_errors, pre_errors

                # Confirmación humana explícita (con valoración manual FSRS en sesión de repaso)
                api(
                    f"judge-submissions/{intent['id']}/confirm",
                    "POST",
                    {
                        "version": intent["version"],
                        "clientOperationId": str(uuid.uuid4()),
                        "attested": True,
                        "remoteId": str(700000 + idx),
                        "verdict": "AC",
                        "date": date.today().isoformat(),
                        "reference": f"G2 self-test {lang}",
                        "sessionId": session["id"],
                        "close": True,
                        "reflection": f"Self-test adaptativo {lang}",
                        "autonomous": True,
                        "scheduleReview": True,
                        "reviewRating": "GOOD" if is_review else None,
                    },
                    ws,
                )
                after = snapshot_db(cid, "g2_selftest", "postgres")
                # Verificación de invariantes adaptativos y backup v6
                deltas = {k: after["counts"][k] - before["counts"][k] for k in before["counts"]}
                assert deltas["official_result"] == 1, (lang, deltas)
                assert deltas["judge_link"] == 1, (lang, deltas)
                assert deltas["learning_observation"] == 1, (lang, deltas)
                b6 = api("backup")
                assert b6["version"] == 6, b6["version"]
                assert FORBIDDEN_BACKUP_TABLES.isdisjoint(b6["tables"].keys())
                matched = [
                    lnk for lnk in after["latest_links"]
                    if lnk["language"] == lang and lnk["binding"] == "DECLARADO"
                ]
                assert matched, (lang, after["latest_links"])
                records.append({
                    "browser": "Self-test sintético (sin juez real)",
                    "language": lang,
                    "human_submit": "Simulado (D_PLUS)",
                    "pre_attestation_ok": True,
                    "verification": {"ok": True, "deltas": deltas, "backup_version": b6["version"], "errors": []},
                })

        report = render_anonymized_report(records, mode="self-test")
        assert "700001" not in report and "700002" not in report and "700003" not in report
        assert "/home/" not in report
        print("[SELF-TEST PASS] Bloqueo G1 pendiente OK · Invariantes pre/post atestación JAVA/C/CPP OK · Backup v6 limpio OK")
        print(report)
        return 0
    finally:
        upgrade.command("docker", "rm", "-f", cid)


def run_interactive(args) -> int:
    if args.api and args.container:
        api_base = args.api.rstrip("/") + "/api/v1"
        container = args.container
        dbname = args.db
        dbuser = args.db_user
    else:
        if not STATE_FILE.is_file():
            raise SystemExit("No existe .retolab/g2/state.json. Inicia antes el laboratorio V23 con python3 scripts/g2.py start.")
        st = json.loads(STATE_FILE.read_text())
        api_base = f"http://127.0.0.1:{st['api']}/api/v1"
        container = st["name"]
        dbname = "g2"
        dbuser = "g2"

    print("=== Protocolo interactivo G2 — Algora v1.2.0 (V23) ===")
    print("Cero envío automático · Cero captura de cookies/credenciales · G1 pendiente por defecto.")
    lab_info = check_v23_lab(api_base, container, dbname, dbuser)
    print(f"Laboratorio V23 verificado: Flyway=V{lab_info['flyway']}, perfiles={lab_info['profiles']}, judge={lab_info['judge']}")

    browsers = detect_browsers()
    print("\nNavegadores detectados:")
    for key, label in BROWSERS:
        print(f"  - {label}: {browsers[key] or 'NO DETECTADO'}")

    ext_sums = LAB / "extension/SHA256SUMS"
    if ext_sums.is_file():
        print("\nExtensiones MV3 empaquetadas (SHA-256):")
        for line in ext_sums.read_text().strip().splitlines():
            print(f"  {line}")

    print("\n--- Puertas obligatorias antes de cualquier interacción con el juez ---")
    if not ask_yes_no("1. ¿G0 ratificada expresamente (D+ independiente, sin autoenvío, binding=DECLARADO)?", gate_name="G0"):
        return 2
    if not ask_yes_no("2. ¿G1 auténtica acreditada (procedencia, vigencia, cuotas, revocación)?", gate_name="G1 PENDIENTE"):
        return 2
    if not ask_yes_no("3. ¿Fuente legítima de titularidad o autorización G1 ampliada + enmienda G0 resuelta (o modo sin WS)?", gate_name="TITULARIDAD PENDIENTE"):
        return 2
    if not ask_yes_no("4. ¿Instancia V23 aislada sin datos personales ni bloqueo HTTP 403/429 previo?", gate_name="ENTORNO"):
        return 2

    records = []
    for b_key, b_label in BROWSERS:
        if args.browsers and b_key not in args.browsers:
            continue
        print(f"\n================ {b_label} ================")
        print(f"Sugerencia de arranque aislado: bash scripts/cert/launch-g2-browser.sh {b_key} --reset-profile")
        if not ask_yes_no(f"[{b_label}] ¿Extensión MV3 cargada con perfil aislado, puerto coincidente y emparejada (90 s, Ajustes → Emparejada)?"):
            return 1
        for lang in LANGUAGES:
            print(f"\n--- {b_label} · {lang} ---")
            before = snapshot_db(container, dbname, dbuser)
            if not ask_yes_no(f"[{b_label} · {lang}] ¿Problema propio permitido, ejecución local en Bubblewrap OK y sesión práctica activa?"):
                return 1
            if not ask_yes_no(f"[{b_label} · {lang}] ¿Intento BRIDGE preparado, selectores send.php inequívocos y precarga confirmada en popup (submitCount=0, SHA-256 igual, sin tocar archivo/comentario)?"):
                return 1
            if not ask_yes_no(f"[{b_label} · {lang}] ¿Revisaste y pulsaste Enviar TÚ manualmente una sola vez, con redirección exacta a /problem/submission.php?id=<numérico>?"):
                return 1

            mid = snapshot_db(container, dbname, dbuser)
            pre_errors = verify_pre_attestation(before, mid)
            if pre_errors:
                for err in pre_errors:
                    print("ERROR PRE-ATESTACIÓN:", err)
                return 1
            print(f"[OK] Pre-atestación verificada: 0 escrituras en official_result/learning_observation antes de confirmación humana.")

            if not ask_yes_no(f"[{b_label} · {lang}] ¿Marcaste atestación humana explícita (attested: true), confirmaste el veredicto y elegiste valoración manual FSRS (sin auto-FSRS ni raspado CE)?"):
                return 1

            after = snapshot_db(container, dbname, dbuser)
            verification = verify_adaptive_learning(
                api_base, before, after, expected_language=lang, expected_channel="BRIDGE"
            )
            print(f"Verificación adaptativa local ({lang}):", json.dumps(verification, ensure_ascii=False))
            records.append({
                "browser": b_label,
                "language": lang,
                "human_submit": "Confirmado (1 envío manual)",
                "pre_attestation_ok": True,
                "verification": verification,
            })
            if not verification["ok"]:
                print("ERROR: falló la verificación adaptativa local.")
                return 1

        if not ask_yes_no(f"[{b_label}] ¿Estados negativos (LOGIN_REQUIRED/UNKNOWN_FORM/CHANGED), desvinculación (204→401) y fallback D+ comprobados?"):
            return 1

    report = render_anonymized_report(records, mode="interactivo")
    if args.out:
        Path(args.out).write_text(report, encoding="utf-8")
        print(f"\nEvidencia anonimizada escrita en: {args.out}")
    else:
        print("\n" + report)
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--self-test", action="store_true", help="Valida el protocolo en local sin juez real")
    parser.add_argument("--api", help="URL base de la API local (ej. http://127.0.0.1:8741)")
    parser.add_argument("--container", help="Contenedor PostgreSQL 17 del laboratorio V23")
    parser.add_argument("--db", default="g2")
    parser.add_argument("--db-user", default="g2")
    parser.add_argument("--browsers", nargs="+", choices=["chrome", "brave", "chromium"])
    parser.add_argument("--out", help="Ruta para guardar el informe anonimizado en Markdown")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()
    return run_interactive(args)


if __name__ == "__main__":
    import io
    raise SystemExit(main())
