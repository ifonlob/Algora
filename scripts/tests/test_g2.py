"""Pruebas TDD y adversariales para scripts/g2.py (modalidad G2-A fail-closed)."""

from __future__ import annotations

from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import g2  # noqa: E402

VALID_EXT_1 = "a" * 32
VALID_EXT_2 = "bcdefghijklmnopabcdefghijklmnopa"
NOW_OK = datetime(2026, 12, 29, 12, 0, 0, tzinfo=timezone.utc)


def make_g1_manifest(**overrides) -> dict:
    data = {
        "schemaVersion": 1,
        "gate": "G1",
        "status": "ACTIVE",
        "revoked": False,
        "revokedAt": None,
        "mode": "G2_A_EXPERIMENTAL",
        "operator": "aceptaelreto.com",
        "provenance": "https://aceptaelreto.com/doc/contact.php",
        "receivedDate": "2026-12-28",
        "validUntil": "2027-03-28",
        "manualSubmitOnly": True,
        "lookupAllowed": False,
        "scopes": [
            "form_autofill",
            "passive_submission_id",
            "local_private_storage",
            "direct_ce_only",
        ],
        "browsers": ["chrome", "chromium", "brave"],
        "languages": ["JAVA", "C", "CPP"],
    }
    data.update(overrides)
    return data


def write_manifest(directory: Path, data: dict, name: str = "g1-auth.json") -> Path:
    path = directory / name
    path.write_text(json.dumps(data, indent=2), encoding="utf-8")
    return path


def make_fake_v23_root(base: Path, *, with_v23: bool = True, with_mv3: bool = True) -> tuple[Path, Path]:
    root = base / "Algora-G2-V23"
    mig = root / "backend/src/main/resources/db/migration"
    mig.mkdir(parents=True)
    (mig / "V22__judge_poll_scope.sql").write_text("-- v22\n", encoding="utf-8")
    if with_v23:
        (mig / "V23__judge_request_budget.sql").write_text("-- v23\n", encoding="utf-8")
    (root / "frontend").mkdir(parents=True)
    lab = root / ".retolab/g2"
    ext_dir = lab / "extension"
    ext_dir.mkdir(parents=True)
    if with_mv3:
        z = ext_dir / "algora-judge-bridge-native-0.1.0.zip"
        z.write_bytes(b"zip-demo")
        digest = hashlib.sha256(b"zip-demo").hexdigest()
        (ext_dir / "SHA256SUMS").write_text(f"{digest}  {z.name}\n", encoding="utf-8")
    return root, lab


class G2DefaultsAndCliTest(unittest.TestCase):
    def test_default_start_keeps_assist_and_lookup_disabled(self):
        args = g2.parse_cli(["start"])
        self.assertEqual(args.action, "start")
        self.assertFalse(args.assist)
        self.assertFalse(args.lookup)
        cmd = g2.build_api_command(Path("backend/target/retolab-1.1.0.jar"))
        self.assertIn("--server.address=127.0.0.1", cmd)
        self.assertIn("--retolab.judge.lookup-enabled=false", cmd)
        self.assertIn("--retolab.judge.bridge-enabled=false", cmd)
        self.assertFalse(any("bridge-enabled=true" in part for part in cmd))
        self.assertFalse(any("lookup-enabled=true" in part for part in cmd))
        self.assertFalse(any("bridge-g1-auth-file" in part for part in cmd))

    def test_assist_command_enables_only_bridge_with_validated_ids_and_lookup_false(self):
        args = g2.parse_cli([
            "start",
            "--assist",
            "--g1-auth",
            "/tmp/g1.json",
            "--extension-id",
            VALID_EXT_1,
            "--extension-id",
            VALID_EXT_2,
        ])
        self.assertTrue(args.assist)
        g1_path = Path("/tmp/g1.json")
        cmd = g2.build_api_command(
            Path("backend/target/retolab-1.1.0.jar"),
            assist=True,
            extension_ids=(VALID_EXT_1, VALID_EXT_2),
            g1_auth=g1_path,
        )
        self.assertIn("--retolab.judge.bridge-enabled=true", cmd)
        self.assertIn(f"--retolab.judge.bridge-extension-ids={VALID_EXT_1},{VALID_EXT_2}", cmd)
        self.assertIn(f"--retolab.judge.bridge-g1-auth-file={g1_path.resolve()}", cmd)
        self.assertIn("--retolab.judge.lookup-enabled=false", cmd)
        with self.assertRaises(g2.G2ConfigError):
            g2.build_api_command(
                Path("backend/target/retolab-1.1.0.jar"),
                assist=True,
                extension_ids=(VALID_EXT_1,),
            )
        with self.assertRaises(g2.G2ConfigError):
            g2.build_api_command(
                Path("backend/target/retolab-1.1.0.jar"),
                assist=True,
                extension_ids=(VALID_EXT_1,),
                g1_auth="   ",
            )

    def test_accidental_lookup_flag_is_rejected_everywhere(self):
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--lookup"])
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--assist", "--lookup", "--g1-auth", "a.json", "--extension-id", VALID_EXT_1])
        with self.assertRaises(g2.G2ConfigError):
            g2.build_api_command(Path("a.jar"), assist=False, lookup=True)
        with self.assertRaises(g2.G2ConfigError):
            g2.build_api_command(Path("a.jar"), assist=True, extension_ids=(VALID_EXT_1,), lookup=True)

    def test_incomplete_assist_cli_is_rejected(self):
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--assist"])
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--assist", "--g1-auth", "a.json"])
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--assist", "--extension-id", VALID_EXT_1])
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--g1-auth", "a.json"])
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--extension-id", VALID_EXT_1])


class G1ValidationAdversarialTest(unittest.TestCase):
    def test_valid_g1_manifest_passes_and_computes_digest(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = write_manifest(Path(tmp), make_g1_manifest())
            summary = g2.validate_g1_authorization(path, now=NOW_OK, extension_ids=(VALID_EXT_1,))
            self.assertEqual(summary["operator"], "aceptaelreto.com")
            self.assertEqual(summary["valid_until"], "2027-03-28")
            self.assertEqual(len(summary["digest_sha256"]), 64)

    def test_missing_authorization_file_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(Path(tmp) / "no-existe.json", now=NOW_OK)

    def test_expired_authorization_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = write_manifest(Path(tmp), make_g1_manifest(validUntil="2027-03-28"))
            # Justo 1 segundo después del vencimiento UTC
            expired_now = datetime(2027, 3, 29, 0, 0, 0, tzinfo=timezone.utc)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(path, now=expired_now)
            # Último segundo del día 90 sigue vigente
            boundary_ok = datetime(2027, 3, 28, 23, 59, 59, tzinfo=timezone.utc)
            summary = g2.validate_g1_authorization(path, now=boundary_ok)
            self.assertEqual(summary["valid_until"], "2027-03-28")

    def test_validity_exceeding_90_day_experimental_cap_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = write_manifest(Path(tmp), make_g1_manifest(validUntil="2027-03-29"))
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(path, now=NOW_OK)

    def test_revoked_authorization_is_rejected_by_flag_status_or_timestamp(self):
        with tempfile.TemporaryDirectory() as tmp:
            p1 = write_manifest(Path(tmp), make_g1_manifest(revoked=True), "r1.json")
            p2 = write_manifest(Path(tmp), make_g1_manifest(status="REVOKED"), "r2.json")
            p3 = write_manifest(Path(tmp), make_g1_manifest(status="PENDING"), "r3.json")
            p4 = write_manifest(Path(tmp), make_g1_manifest(revokedAt="2026-12-29T00:00:00Z"), "r4.json")
            for p in (p1, p2, p3, p4):
                with self.assertRaises(g2.G2ConfigError, msg=f"Debió rechazar {p.name}"):
                    g2.validate_g1_authorization(p, now=NOW_OK)

    def test_insufficient_or_forbidden_scopes_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            for missing in ("form_autofill", "passive_submission_id", "local_private_storage", "direct_ce_only"):
                scopes = [s for s in make_g1_manifest()["scopes"] if s != missing]
                p = write_manifest(Path(tmp), make_g1_manifest(scopes=scopes), f"miss_{missing}.json")
                with self.assertRaises(g2.G2ConfigError, msg=f"Falta alcance {missing}"):
                    g2.validate_g1_authorization(p, now=NOW_OK)
            for forbidden in ("ws_lookup", "auto_submit", "ce_scraping", "public_distribution", "unknown_extra_scope"):
                scopes = make_g1_manifest()["scopes"] + [forbidden]
                p = write_manifest(Path(tmp), make_g1_manifest(scopes=scopes), f"forb_{forbidden}.json")
                with self.assertRaises(g2.G2ConfigError, msg=f"Alcance no permitido {forbidden}"):
                    g2.validate_g1_authorization(p, now=NOW_OK)

    def test_lookup_allowed_true_or_manual_submit_false_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            p1 = write_manifest(Path(tmp), make_g1_manifest(lookupAllowed=True), "l1.json")
            p2 = write_manifest(Path(tmp), make_g1_manifest(manualSubmitOnly=False), "l2.json")
            p3 = write_manifest(Path(tmp), make_g1_manifest(lookup=True), "l3.json")
            p4 = write_manifest(Path(tmp), make_g1_manifest(lookupEnabled=0), "l4.json")
            for p in (p1, p2, p3, p4):
                with self.assertRaises(g2.G2ConfigError):
                    g2.validate_g1_authorization(p, now=NOW_OK)
            dup = Path(tmp) / "dup.json"
            dup.write_text(json.dumps(make_g1_manifest()).replace('"revoked": false', '"revoked": true, "revoked": false'), encoding="utf-8")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(dup, now=NOW_OK)

    def test_invalid_extension_ids_and_manifest_allowlist_enforced(self):
        for bad in ("", "abc", "q" * 32, "A" * 32, "a" * 31, "a" * 33, f"{VALID_EXT_1};rm"):
            with self.assertRaises(g2.G2ConfigError, msg=f"ID inválido {bad!r}"):
                g2.validate_extension_ids([bad])
        with tempfile.TemporaryDirectory() as tmp:
            p = write_manifest(Path(tmp), make_g1_manifest(allowedExtensionIds=[VALID_EXT_1]))
            g2.validate_g1_authorization(p, now=NOW_OK, extension_ids=(VALID_EXT_1,))
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(p, now=NOW_OK, extension_ids=(VALID_EXT_2,))

    def test_manifest_rejects_pii_or_secrets(self):
        with tempfile.TemporaryDirectory() as tmp:
            p1 = write_manifest(Path(tmp), make_g1_manifest(cookie="JSESSIONID=123"), "pii1.json")
            p2 = write_manifest(Path(tmp), make_g1_manifest(recipientName="Nombre Real"), "pii2.json")
            p3 = write_manifest(Path(tmp), make_g1_manifest(notes="/home/user/privado"), "pii3.json")
            p4 = write_manifest(Path(tmp), make_g1_manifest(notes="contacto persona@ejemplo.org"), "pii4.json")
            for p in (p1, p2, p3, p4):
                with self.assertRaises(g2.G2ConfigError):
                    g2.validate_g1_authorization(p, now=NOW_OK)
            real = write_manifest(Path(tmp), make_g1_manifest(), "real.json")
            link = Path(tmp) / "link.json"
            link.symlink_to(real)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(link, now=NOW_OK)


class V23IsolationAndLifecycleTest(unittest.TestCase):
    def test_rejects_assist_outside_v23_or_in_personal_worktree(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            # Sin migración V23 (ej. V22)
            v22_root, v22_lab = make_fake_v23_root(base / "case_v22", with_v23=False, with_mv3=True)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(
                    v22_root, lab=v22_lab, assist=True, active_compose_dirs=set()
                )

            # Con V23 falsa (mata M16: max(versions)==23 pero falta V23__judge_request_budget.sql)
            fake_v23_root, fake_v23_lab = make_fake_v23_root(base / "case_fake_v23", with_v23=False, with_mv3=True)
            (fake_v23_root / "backend/src/main/resources/db/migration/V23__otra_migracion.sql").write_text("-- fake\n")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(
                    fake_v23_root, lab=fake_v23_lab, assist=True, active_compose_dirs=set()
                )

            # Con migración superior V24
            v24_root, v24_lab = make_fake_v23_root(base / "case_v24", with_v23=True, with_mv3=True)
            (v24_root / "backend/src/main/resources/db/migration/V24__futura.sql").write_text("-- v24\n")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(
                    v24_root, lab=v24_lab, assist=True, active_compose_dirs=set()
                )

            # Sin paquetes MV3 preparados
            unprep_root, unprep_lab = make_fake_v23_root(base / "case_unprep", with_v23=True, with_mv3=False)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(
                    unprep_root, lab=unprep_lab, assist=True, active_compose_dirs=set()
                )

            # Worktree que aloja contenedor personal (retolab-db-1)
            v23_root, v23_lab = make_fake_v23_root(base / "case_personal", with_v23=True, with_mv3=True)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(
                    v23_root,
                    lab=v23_lab,
                    assist=True,
                    active_compose_dirs={str(v23_root.resolve())},
                )

            # Con archivo .env
            (v23_root / ".env").write_text("RETOLAB_DB_PASSWORD=x\n", encoding="utf-8")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(
                    v23_root, lab=v23_lab, assist=True, active_compose_dirs=set()
                )
            (v23_root / ".env").unlink()

            # Con base distinta de g2
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(
                    v23_root, lab=v23_lab, assist=True, database="editor_flow", active_compose_dirs=set()
                )

            # V23 limpio y aislado sí pasa
            g2.validate_v23_environment(
                v23_root, lab=v23_lab, assist=True, active_compose_dirs={"/otro/directorio"}
            )

    def test_start_failure_rolls_back_and_cleans_env_and_state(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            root, lab = make_fake_v23_root(base, with_v23=True, with_mv3=True)
            (root / "backend/target").mkdir(parents=True)
            (root / "backend/target/retolab-1.1.0.jar").write_bytes(b"jar")
            state_file = lab / "state.json"
            manifest = write_manifest(lab, make_g1_manifest())
            stop_calls = []

            def fake_run(*args, **kwargs):
                if args and args[0] == "systemd-run" and any("api" in str(a) for a in args):
                    raise subprocess.CalledProcessError(1, args)
                return None

            def fake_stop(sf=g2.STATE, **kwargs):
                stop_calls.append(sf)
                sf.unlink(missing_ok=True)

            with (
                mock.patch.object(g2, "ROOT", root),
                mock.patch.object(g2, "LAB", lab),
                mock.patch.object(g2, "local_docker"),
                mock.patch.object(g2, "active_personal_compose_dirs", return_value=set()),
                mock.patch.object(g2, "jdk", return_value=Path("/usr/lib/jvm/java-17")),
                mock.patch.object(g2, "preflight_loopback_ports", return_value=(8741, 5173)),
                mock.patch.object(g2, "port", return_value=45001),
                mock.patch.object(g2, "run", side_effect=fake_run),
                mock.patch.object(g2, "output", return_value="127.0.0.1:49999"),
                mock.patch.object(g2.sp, "call", return_value=0),
                mock.patch.object(g2, "stop", side_effect=fake_stop),
            ):
                with self.assertRaises(subprocess.CalledProcessError):
                    g2.start(
                        database="g2",
                        state_file=state_file,
                        assist=True,
                        g1_auth=manifest,
                        extension_ids=(VALID_EXT_1,),
                        now=NOW_OK,
                    )

            self.assertEqual(stop_calls, [state_file])
            self.assertFalse(state_file.exists())
            for role in ("web", "api", "runner"):
                self.assertFalse((lab / f"{role}.env").exists())

    def test_incomplete_stop_keeps_state_file_and_retry_completes_cleanup(self):
        with tempfile.TemporaryDirectory() as tmp:
            lab = Path(tmp)
            state_file = lab / "state.json"
            audit_log = lab / "audit.jsonl"
            name = "algora-g2-" + "a1" * 12
            state_file.write_text(json.dumps({"name": name, "api": 8741, "web": 5173, "runner": 45000}))
            (lab / "api.env").write_text("SECRET=1\n")

            # Primer intento: docker rm falla -> state_file se conserva para permitir reintento
            def fake_output(*args):
                if args[:3] == ("systemctl", "--user", "show"):
                    return "loaded"
                if args[:3] == ("docker", "ps", "-aq"):
                    return "container123"
                return ""

            def fake_run_fail_docker(*args, **kwargs):
                if args[:2] == ("docker", "rm"):
                    raise subprocess.CalledProcessError(1, args)

            with (
                mock.patch.object(g2, "local_docker"),
                mock.patch.object(g2, "output", side_effect=fake_output),
                mock.patch.object(g2, "run", side_effect=fake_run_fail_docker),
                mock.patch.object(g2.sp, "call", return_value=3),
            ):
                with self.assertRaises(RuntimeError):
                    g2.stop(state_file=state_file, audit_log=audit_log)
            self.assertTrue(state_file.exists())
            self.assertFalse((lab / "api.env").exists())

            # Segundo intento: todo limpio -> state_file se elimina
            docker_calls = {"n": 0}

            def fake_output_retry(*args):
                if args[:3] == ("systemctl", "--user", "show"):
                    return "not-found"
                if args[:3] == ("docker", "ps", "-aq"):
                    docker_calls["n"] += 1
                    return "container123" if docker_calls["n"] == 1 else ""
                return ""

            with (
                mock.patch.object(g2, "local_docker"),
                mock.patch.object(g2, "output", side_effect=fake_output_retry),
                mock.patch.object(g2, "run"),
                mock.patch.object(g2.sp, "call", return_value=3),
            ):
                g2.stop(state_file=state_file, audit_log=audit_log)
            self.assertFalse(state_file.exists())

    def test_revoke_marks_manifest_revoked_stops_lab_and_blocks_restart(self):
        with tempfile.TemporaryDirectory() as tmp:
            lab = Path(tmp)
            manifest = write_manifest(lab, make_g1_manifest())
            state_file = lab / "state.json"
            audit_log = lab / "audit.jsonl"
            name = "algora-g2-" + "b2" * 12
            state_file.write_text(
                json.dumps({
                    "name": name,
                    "api": 8741,
                    "web": 5173,
                    "runner": 45000,
                    "assist": True,
                    "g1_auth": str(manifest),
                    "extension_ids": [VALID_EXT_1],
                })
            )

            with (
                mock.patch.object(g2, "local_docker"),
                mock.patch.object(g2, "output", return_value=""),
                mock.patch.object(g2, "run"),
                mock.patch.object(g2.sp, "call", return_value=3),
            ):
                g2.revoke(
                    g1_auth=manifest,
                    reason="aviso_operador",
                    state_file=state_file,
                    now=NOW_OK,
                    audit_log=audit_log,
                )

            self.assertFalse(state_file.exists())
            updated = json.loads(manifest.read_text(encoding="utf-8"))
            self.assertEqual(updated["status"], "REVOKED")
            self.assertTrue(updated["revoked"])
            self.assertIsNotNone(updated["revokedAt"])
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(manifest, now=NOW_OK)

            log_text = audit_log.read_text(encoding="utf-8")
            self.assertIn('"action": "revoke"', log_text)
            self.assertNotIn("/home/", log_text)
            self.assertNotIn(str(tmp), log_text)

    def test_inspect_rejects_lookup_true_or_revoked_manifest_in_assist_mode(self):
        with tempfile.TemporaryDirectory() as tmp:
            lab = Path(tmp)
            manifest = write_manifest(lab, make_g1_manifest())
            state = {
                "name": "algora-g2-" + "c3" * 12,
                "api": 8741,
                "web": 5173,
                "runner": 45000,
                "assist": True,
                "g1_auth": str(manifest),
                "extension_ids": [VALID_EXT_1],
            }

            def make_fetch(lookup_val=False, assist_val=True, ext_ids=(VALID_EXT_1,)):
                def _fetch(url):
                    if url.endswith("/services"):
                        return json.dumps({
                            "judge": {"manual": True, "lookup": lookup_val, "assist": assist_val},
                            "runner": {"profiles": ["C", "CPP", "JAVA"]},
                        }).encode()
                    if url.endswith(g2.BRIDGE_STATUS_PATH):
                        return json.dumps({
                            "enabled": assist_val,
                            "allowedExtensionIds": list(ext_ids),
                        }).encode()
                    return b"{}"
                return _fetch

            state["g1_digest"] = g2.validate_g1_authorization(manifest, now=NOW_OK)["digest_sha256"]

            with mock.patch.object(g2.sp, "call", return_value=0):
                # Estado correcto G2-A
                with mock.patch.object(g2, "fetch", side_effect=make_fetch()):
                    g2.inspect(state, now=NOW_OK)

                # Si el backend reporta lookup=True -> fallo inmediato
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(lookup_val=True)):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(state, now=NOW_OK)

                # Si la lista de extensiones del backend no coincide -> fallo inmediato
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(ext_ids=(VALID_EXT_2,))):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(state, now=NOW_OK)

                # Si el manifiesto se altera tras el arranque (digest distinto aunque siga ACTIVE) -> fallo inmediato
                manifest.write_text(json.dumps(make_g1_manifest(validUntil="2027-02-01")))
                with mock.patch.object(g2, "fetch", side_effect=make_fetch()):
                    with self.assertRaises(g2.G2ConfigError):
                        g2.inspect(state, now=NOW_OK)

                # Si el manifiesto se revocó después de arrancar -> fallo inmediato
                manifest.write_text(json.dumps(make_g1_manifest(status="REVOKED", revoked=True)))
                with mock.patch.object(g2, "fetch", side_effect=make_fetch()):
                    with self.assertRaises(g2.G2ConfigError):
                        g2.inspect(state, now=NOW_OK)

    def test_bridge_status_endpoint_matches_backend_judge_bridge_api_contract(self):
        api_file = SCRIPTS_DIR.parent / "backend/src/main/java/es/retolab/JudgeBridgeApi.java"
        src = api_file.read_text(encoding="utf-8")
        self.assertEqual(g2.BRIDGE_STATUS_PATH, "/judge/bridge/pair")
        self.assertIn(f'@GetMapping("{g2.BRIDGE_STATUS_PATH}")', src)

    def test_revoke_still_stops_active_lab_even_if_manifest_missing_or_corrupt(self):
        with tempfile.TemporaryDirectory() as tmp:
            lab = Path(tmp)
            corrupt = lab / "corrupt.json"
            corrupt.write_text("{corrupt", encoding="utf-8")
            state_file = lab / "state.json"
            audit_log = lab / "audit.jsonl"
            name = "algora-g2-" + "d4" * 12
            state_file.write_text(json.dumps({
                "name": name, "api": 8741, "web": 5173, "runner": 45000,
                "assist": True, "g1_auth": str(corrupt), "extension_ids": [VALID_EXT_1],
            }))

            with (
                mock.patch.object(g2, "local_docker"),
                mock.patch.object(g2, "output", return_value=""),
                mock.patch.object(g2, "run"),
                mock.patch.object(g2.sp, "call", return_value=3),
            ):
                with self.assertRaises(g2.G2ConfigError):
                    g2.revoke(g1_auth=corrupt, reason="incidente", state_file=state_file, now=NOW_OK, audit_log=audit_log)
            # Crítico: el laboratorio activo SÍ se detuvo pese al error del manifiesto
            self.assertFalse(state_file.exists())

    def test_stop_succeeds_when_auto_removed_container_vanishes_before_docker_rm(self):
        with tempfile.TemporaryDirectory() as tmp:
            lab = Path(tmp)
            state_file = lab / "state.json"
            audit_log = lab / "audit.jsonl"
            name = "algora-g2-" + "e5" * 12
            state_file.write_text(json.dumps({"name": name, "api": 8741, "web": 5173, "runner": 45000}))

            calls = {"ps": 0}

            def fake_output(*args):
                if args[:3] == ("systemctl", "--user", "show"):
                    return "not-found"
                if args[:3] == ("docker", "ps", "-aq"):
                    calls["ps"] += 1
                    return "gone123" if calls["ps"] == 1 else ""
                return ""

            def fake_run(*args, **kwargs):
                if args[:2] == ("docker", "rm"):
                    raise subprocess.CalledProcessError(1, args)

            with (
                mock.patch.object(g2, "local_docker"),
                mock.patch.object(g2, "output", side_effect=fake_output),
                mock.patch.object(g2, "run", side_effect=fake_run),
                mock.patch.object(g2.sp, "call", return_value=3),
            ):
                g2.stop(state_file=state_file, audit_log=audit_log)
            self.assertFalse(state_file.exists())

    def test_start_rejects_existing_state_file_with_g2_config_error(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, lab = make_fake_v23_root(Path(tmp), with_v23=True, with_mv3=True)
            state_file = lab / "state.json"
            state_file.write_text('{"name":"algora-g2-000000000000000000000000"}')
            audit_log = lab / "audit.jsonl"
            with (
                mock.patch.object(g2, "ROOT", root),
                mock.patch.object(g2, "LAB", lab),
                mock.patch.object(g2, "local_docker"),
            ):
                with self.assertRaises(g2.G2ConfigError):
                    g2.start(state_file=state_file, audit_log=audit_log)
            self.assertIn('"action": "start_rejected"', audit_log.read_text(encoding="utf-8"))

    def test_adversarial_manifest_edge_cases_and_types(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            cases = [
                ("bool_schema", make_g1_manifest(schemaVersion=True)),
                ("future_received", make_g1_manifest(receivedDate="2026-12-30")),
                ("valid_before_received", make_g1_manifest(validUntil="2026-12-27")),
                ("naive_timestamp", make_g1_manifest(validUntil="2027-02-01T10:00:00")),
                ("wrong_operator", make_g1_manifest(operator="otro.example")),
                ("wrong_provenance", make_g1_manifest(provenance="https://otro.example/contact")),
                ("wrong_browser", make_g1_manifest(browsers=["chrome", "firefox"])),
                ("wrong_language", make_g1_manifest(languages=["JAVA", "PYTHON"])),
                ("wrong_mode", make_g1_manifest(mode="G2_B_WS")),
            ]
            for name, payload in cases:
                p = write_manifest(base, payload, f"{name}.json")
                with self.assertRaises(g2.G2ConfigError, msg=f"Debió rechazar {name}"):
                    g2.validate_g1_authorization(p, now=NOW_OK)

            bad_json = base / "bad.json"
            bad_json.write_text("{not-json", encoding="utf-8")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(bad_json, now=NOW_OK)

            oversized = base / "big.json"
            oversized.write_text(" " * (g2.G1_MAX_FILE_BYTES + 10), encoding="utf-8")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(oversized, now=NOW_OK)

    def test_corrupted_mv3_checksum_or_traversal_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, lab = make_fake_v23_root(Path(tmp), with_v23=True, with_mv3=True)
            ext = lab / "extension"
            (ext / "algora-judge-bridge-native-0.1.0.zip").write_bytes(b"corrupted")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(root, lab=lab, assist=True, active_compose_dirs=set())

            (ext / "SHA256SUMS").write_text(("a" * 64) + "  ../escape.zip\n", encoding="utf-8")
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_v23_environment(root, lab=lab, assist=True, active_compose_dirs=set())

    def test_personal_db_port_55432_or_non_loopback_aborts_and_cleans_up(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, lab = make_fake_v23_root(Path(tmp), with_v23=True, with_mv3=True)
            (root / "backend/target").mkdir(parents=True)
            (root / "backend/target/retolab-1.1.0.jar").write_bytes(b"jar")
            manifest = write_manifest(lab, make_g1_manifest())

            for bad_port in ("127.0.0.1:55432", "0.0.0.0:54321"):
                state_file = lab / "state.json"
                stop_called = []

                def fake_stop(sf=g2.STATE, **kwargs):
                    stop_called.append(True)
                    sf.unlink(missing_ok=True)

                with (
                    mock.patch.object(g2, "ROOT", root),
                    mock.patch.object(g2, "LAB", lab),
                    mock.patch.object(g2, "local_docker"),
                    mock.patch.object(g2, "active_personal_compose_dirs", return_value=set()),
                    mock.patch.object(g2, "jdk", return_value=Path("/usr/lib/jvm/java-17")),
                    mock.patch.object(g2, "preflight_loopback_ports", return_value=(8741, 5173)),
                    mock.patch.object(g2, "port", return_value=45001),
                    mock.patch.object(g2, "run"),
                    mock.patch.object(g2, "output", return_value=bad_port),
                    mock.patch.object(g2, "stop", side_effect=fake_stop),
                ):
                    with self.assertRaises(RuntimeError):
                        g2.start(
                            database="g2",
                            state_file=state_file,
                            assist=True,
                            g1_auth=manifest,
                            extension_ids=(VALID_EXT_1,),
                            now=NOW_OK,
                        )
                self.assertEqual(stop_called, [True])
                self.assertFalse(state_file.exists())

    def test_env_whitelist_blocks_spring_and_retolab_injection(self):
        for key in g2.ENV:
            self.assertNotIn("RETOLAB", key)
            self.assertNotIn("SPRING", key)
            self.assertNotIn("JAVA_TOOL_OPTIONS", key)

    def test_audit_log_redacts_home_paths_and_records_rejection_without_starting_docker(self):
        with tempfile.TemporaryDirectory() as tmp:
            root, lab = make_fake_v23_root(Path(tmp), with_v23=True, with_mv3=True)
            audit_log = lab / "audit.jsonl"
            g2.record_audit_event(
                "start_rejected",
                mode="g2a_assist",
                result="rejected",
                reason="Fallo leyendo /home/usuario_privado/secreto.json",
                audit_log=audit_log,
                now=NOW_OK,
            )
            content = audit_log.read_text(encoding="utf-8")
            self.assertNotIn("/home/", content)
            self.assertNotIn("usuario_privado", content)
            self.assertIn("<redacted>", content)

            # Rechazo de start con archivo inexistente no crea state.json ni llama a docker run
            state_file = lab / "state.json"
            with (
                mock.patch.object(g2, "ROOT", root),
                mock.patch.object(g2, "LAB", lab),
                mock.patch.object(g2, "local_docker"),
                mock.patch.object(g2, "active_personal_compose_dirs", return_value=set()),
                mock.patch.object(g2, "run") as mock_run,
            ):
                with self.assertRaises(g2.G2ConfigError):
                    g2.start(
                        database="g2",
                        state_file=state_file,
                        assist=True,
                        g1_auth=lab / "inexistente.json",
                        extension_ids=(VALID_EXT_1,),
                        now=NOW_OK,
                        audit_log=audit_log,
                    )
            mock_run.assert_not_called()
            self.assertFalse(state_file.exists())

    def test_cli_verify_g1_and_lookup_rejection_end_to_end(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            valid = write_manifest(base, make_g1_manifest(), "ok.json")
            revoked = write_manifest(base, make_g1_manifest(status="REVOKED", revoked=True), "rev.json")

            p_ok = subprocess.run(
                [sys.executable, str(SCRIPTS_DIR / "g2.py"), "verify-g1", "--g1-auth", str(valid)],
                capture_output=True,
                text=True,
            )
            self.assertEqual(p_ok.returncode, 0, p_ok.stderr)
            self.assertIn('"operator": "aceptaelreto.com"', p_ok.stdout)

            p_rev = subprocess.run(
                [sys.executable, str(SCRIPTS_DIR / "g2.py"), "verify-g1", "--g1-auth", str(revoked)],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(p_rev.returncode, 0)
            self.assertIn("BLOQUEADO", p_rev.stderr)

            p_lookup = subprocess.run(
                [sys.executable, str(SCRIPTS_DIR / "g2.py"), "start", "--lookup"],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(p_lookup.returncode, 0)
            self.assertIn("lookup", p_lookup.stderr.lower())


class G2APlusVerdictObserveTest(unittest.TestCase):
    def _manifest_g2a_plus(self, **overrides) -> dict:
        base = make_g1_manifest(
            validUntil="2027-03-27T23:00:00Z",
            scopes=[
                "form_autofill",
                "passive_submission_id",
                "passive_submission_verdict",
                "local_private_storage",
                "direct_ce_only",
            ],
            allowedExtensionIds=[VALID_EXT_1],
        )
        base.update(overrides)
        return base

    def test_verdict_observe_disabled_by_default_and_requires_assist(self):
        # Por defecto y con --assist solo, verdictObserve permanece en false
        args_default = g2.parse_cli(["start"])
        self.assertFalse(args_default.verdict_observe)
        cmd_default = g2.build_api_command(Path("backend/target/retolab-1.1.0.jar"))
        self.assertIn("--retolab.judge.bridge-verdict-observe-enabled=false", cmd_default)
        self.assertIn("--retolab.judge.lookup-enabled=false", cmd_default)
        self.assertIn("--retolab.judge.receipt.enabled=false", cmd_default)

        args_assist = g2.parse_cli([
            "start", "--assist", "--g1-auth", "/tmp/g1.json", "--extension-id", VALID_EXT_1,
        ])
        self.assertFalse(args_assist.verdict_observe)
        cmd_assist = g2.build_api_command(
            Path("backend/target/retolab-1.1.0.jar"),
            assist=True,
            extension_ids=(VALID_EXT_1,),
            g1_auth=Path("/tmp/g1.json"),
        )
        self.assertIn("--retolab.judge.bridge-verdict-observe-enabled=false", cmd_assist)
        self.assertNotIn("--retolab.judge.bridge-verdict-observe-enabled=true", cmd_assist)

        # --verdict-observe sin --assist se rechaza fail-closed en CLI, build_api_command y start
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--verdict-observe"])
        with self.assertRaises(g2.G2ConfigError):
            g2.build_api_command(Path("backend/target/retolab-1.1.0.jar"), assist=False, verdict_observe=True)
        with self.assertRaises(g2.G2ConfigError):
            g2.start(assist=False, verdict_observe=True)

    def test_verdict_observe_manifest_scope_90d_cap_and_g2a_compatibility(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            m_g2a = write_manifest(base, make_g1_manifest(validUntil="2027-03-27T23:00:00Z"), "g2a.json")
            m_g2ap = write_manifest(base, self._manifest_g2a_plus(), "g2ap.json")
            m_too_long = write_manifest(
                base,
                self._manifest_g2a_plus(validUntil="2027-12-31T23:00:00Z"),
                "g2ap_long.json",
            )
            m_unknown = write_manifest(
                base,
                self._manifest_g2a_plus(scopes=[
                    "form_autofill",
                    "passive_submission_id",
                    "passive_submission_verdict",
                    "local_private_storage",
                    "direct_ce_only",
                    "extra_unapproved",
                ]),
                "g2ap_unknown.json",
            )
            m_revoked = write_manifest(
                base,
                self._manifest_g2a_plus(status="REVOKED", revoked=True),
                "g2ap_revoked.json",
            )
            m_expired = write_manifest(
                base,
                self._manifest_g2a_plus(validUntil="2026-12-28T23:00:00Z"),
                "g2ap_expired.json",
            )
            m_lookup = write_manifest(
                base,
                self._manifest_g2a_plus(lookupAllowed=True),
                "g2ap_lookup.json",
            )

            # G2-A (4 alcances) sigue funcionando sin --verdict-observe, pero se rechaza con require_verdict_observe=True
            s_g2a = g2.validate_g1_authorization(m_g2a, now=NOW_OK)
            self.assertFalse(s_g2a["verdict_observe_allowed"])
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(m_g2a, now=NOW_OK, require_verdict_observe=True)

            # G2-A+ (5 alcances, cota conservadora <= 90 días) pasa tanto en G2-A como con require_verdict_observe=True
            s_g2ap = g2.validate_g1_authorization(
                m_g2ap, now=NOW_OK, extension_ids=(VALID_EXT_1,), require_verdict_observe=True,
            )
            self.assertTrue(s_g2ap["verdict_observe_allowed"])
            self.assertIn("passive_submission_verdict", s_g2ap["scopes"])

            # Tope estricto de 90 días intacto (2027-12-31 rechazado), scopes desconocidos, revocado, expirado y lookup=true rechazados
            for bad in (m_too_long, m_unknown, m_revoked, m_expired, m_lookup):
                with self.assertRaises(g2.G2ConfigError, msg=f"Debió rechazar {bad.name}"):
                    g2.validate_g1_authorization(bad, now=NOW_OK, require_verdict_observe=True)

            # Comando con --assist --verdict-observe mantiene lookup=false y receipt=false
            args = g2.parse_cli([
                "start", "--assist", "--verdict-observe",
                "--g1-auth", str(m_g2ap), "--extension-id", VALID_EXT_1,
            ])
            self.assertTrue(args.assist)
            self.assertTrue(args.verdict_observe)
            cmd = g2.build_api_command(
                Path("backend/target/retolab-1.1.0.jar"),
                assist=True,
                verdict_observe=True,
                extension_ids=(VALID_EXT_1,),
                g1_auth=m_g2ap,
            )
            self.assertIn("--retolab.judge.bridge-enabled=true", cmd)
            self.assertIn("--retolab.judge.bridge-verdict-observe-enabled=true", cmd)
            self.assertIn("--retolab.judge.lookup-enabled=false", cmd)
            self.assertIn("--retolab.judge.receipt.enabled=false", cmd)

            # CLI verify-g1 --verdict-observe pasa en 5 alcances y bloquea en 4 alcances
            p_ok = subprocess.run(
                [sys.executable, str(SCRIPTS_DIR / "g2.py"), "verify-g1", "--verdict-observe",
                 "--g1-auth", str(m_g2ap), "--extension-id", VALID_EXT_1],
                capture_output=True, text=True,
            )
            self.assertEqual(p_ok.returncode, 0, p_ok.stderr)
            self.assertIn('"verdict_observe_allowed": true', p_ok.stdout)

            p_missing = subprocess.run(
                [sys.executable, str(SCRIPTS_DIR / "g2.py"), "verify-g1", "--verdict-observe",
                 "--g1-auth", str(m_g2a)],
                capture_output=True, text=True,
            )
            self.assertNotEqual(p_missing.returncode, 0)
            self.assertIn("passive_submission_verdict", p_missing.stderr)

    def test_inspect_validates_verdict_observe_receipt_and_scope_consistency(self):
        with tempfile.TemporaryDirectory() as tmp:
            lab = Path(tmp)
            manifest = write_manifest(lab, self._manifest_g2a_plus())
            digest = g2.validate_g1_authorization(
                manifest, now=NOW_OK, extension_ids=(VALID_EXT_1,), require_verdict_observe=True,
            )["digest_sha256"]
            state = {
                "name": "algora-g2-" + "f6" * 12,
                "api": 8741,
                "web": 5173,
                "runner": 45000,
                "assist": True,
                "verdict_observe": True,
                "g1_auth": str(manifest),
                "g1_digest": digest,
                "extension_ids": [VALID_EXT_1],
            }

            def make_fetch(vo_val=True, receipt_val=False, lookup_val=False, assist_val=True):
                def _fetch(url):
                    if url.endswith("/services"):
                        return json.dumps({
                            "judge": {
                                "manual": True,
                                "lookup": lookup_val,
                                "assist": assist_val,
                                "receipt": receipt_val,
                                "verdictObserve": vo_val,
                            },
                            "runner": {"profiles": ["C", "CPP", "JAVA"]},
                        }).encode()
                    if url.endswith(g2.BRIDGE_STATUS_PATH):
                        return json.dumps({
                            "enabled": assist_val,
                            "allowedExtensionIds": [VALID_EXT_1],
                        }).encode()
                    return b"{}"
                return _fetch

            with mock.patch.object(g2.sp, "call", return_value=0):
                # Coherente: assist=True, verdictObserve=True, lookup=False, receipt=False
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(vo_val=True)):
                    g2.inspect(state, now=NOW_OK)

                # Si backend devuelve verdictObserve=False cuando state espera True -> fallo fail-closed
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(vo_val=False)):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(state, now=NOW_OK)

                # Si backend devuelve verdictObserve=True cuando state espera False (G2-A) -> fallo fail-closed
                state_g2a = dict(state, verdict_observe=False)
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(vo_val=True)):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(state_g2a, now=NOW_OK)

                # Si backend devuelve receipt=True -> fallo fail-closed
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(vo_val=True, receipt_val=True)):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(state, now=NOW_OK)

                # Estado incoherente verdict_observe=True con assist=False -> G2ConfigError
                bad_state = dict(state, assist=False, verdict_observe=True)
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(vo_val=True, assist_val=False)):
                    with self.assertRaises(g2.G2ConfigError):
                        g2.inspect(bad_state, now=NOW_OK)


class G2APlusPlusLauncherTest(unittest.TestCase):
    def _manifest_g2app(self, **overrides) -> dict:
        base = make_g1_manifest(
            validUntil="2027-03-27T23:00:00Z",
            scopes=[
                "form_autofill",
                "passive_submission_id",
                "passive_submission_verdict",
                "local_private_storage",
                "direct_ce_only",
                "user_initiated_auto_submit",
                "background_submission_tab",
            ],
            allowedExtensionIds=[VALID_EXT_1],
        )
        base.update(overrides)
        return base

    def test_auto_submit_and_background_tab_default_false_and_dependency_chain(self):
        args_default = g2.parse_cli(["start"])
        self.assertFalse(args_default.auto_submit)
        self.assertFalse(args_default.background_tab)
        cmd_default = g2.build_api_command(Path("backend/target/retolab-1.1.0.jar"))
        self.assertIn("--retolab.judge.bridge-auto-submit-enabled=false", cmd_default)
        self.assertIn("--retolab.judge.bridge-background-tab-enabled=false", cmd_default)
        self.assertIn("--retolab.judge.lookup-enabled=false", cmd_default)
        self.assertIn("--retolab.judge.receipt.enabled=false", cmd_default)

        # --background-tab sin --assist -> error
        with self.assertRaises(g2.G2ConfigError):
            g2.parse_cli(["start", "--background-tab"])
        with self.assertRaises(g2.G2ConfigError):
            g2.build_api_command(Path("backend/target/retolab-1.1.0.jar"), assist=False, background_tab=True)

        # --auto-submit exige --assist, --verdict-observe y --background-tab
        for bad_argv in (
            ["start", "--auto-submit"],
            ["start", "--assist", "--auto-submit", "--g1-auth", "/tmp/g1.json", "--extension-id", VALID_EXT_1],
            ["start", "--assist", "--verdict-observe", "--auto-submit", "--g1-auth", "/tmp/g1.json", "--extension-id", VALID_EXT_1],
            ["start", "--assist", "--background-tab", "--auto-submit", "--g1-auth", "/tmp/g1.json", "--extension-id", VALID_EXT_1],
        ):
            with self.assertRaises(g2.G2ConfigError, msg=f"Debió rechazar {bad_argv}"):
                g2.parse_cli(bad_argv)

        with self.assertRaises(g2.G2ConfigError):
            g2.build_api_command(
                Path("backend/target/retolab-1.1.0.jar"),
                assist=True, verdict_observe=True, background_tab=False, auto_submit=True,
                extension_ids=(VALID_EXT_1,), g1_auth=Path("/tmp/g1.json"),
            )

    def test_g2app_manifest_7_scopes_verify_cli_and_command(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            m_g2ap = write_manifest(base, make_g1_manifest(
                validUntil="2027-03-27T23:00:00Z",
                scopes=[
                    "form_autofill", "passive_submission_id", "passive_submission_verdict",
                    "local_private_storage", "direct_ce_only",
                ],
                allowedExtensionIds=[VALID_EXT_1],
            ), "g2ap.json")
            m_g2app = write_manifest(base, self._manifest_g2app(), "g2app.json")
            m_forbidden = write_manifest(base, self._manifest_g2app(scopes=[
                "form_autofill", "passive_submission_id", "passive_submission_verdict",
                "local_private_storage", "direct_ce_only", "auto_submit", "background_submission_tab",
            ]), "g2app_bad.json")
            m_over90 = write_manifest(base, self._manifest_g2app(validUntil="2027-04-15T23:00:00Z"), "g2app_90.json")

            # Manifiesto de 5 alcances falla con require_background_tab o require_auto_submit (incluso de forma aislada)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(m_g2ap, now=NOW_OK, require_background_tab=True)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(m_g2ap, now=NOW_OK, require_auto_submit=True)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(m_g2ap, now=NOW_OK, require_verdict_observe=True,
                                             require_background_tab=True, require_auto_submit=True)

            # Manifiesto de 7 alcances pasa y mantiene lookup=false y receipt=false
            s = g2.validate_g1_authorization(
                m_g2app, now=NOW_OK, extension_ids=(VALID_EXT_1,),
                require_verdict_observe=True, require_background_tab=True, require_auto_submit=True,
            )
            self.assertTrue(s["verdict_observe_allowed"])
            self.assertTrue(s["background_tab_allowed"])
            self.assertTrue(s["auto_submit_allowed"])

            # Prohibido auto_submit genérico, > 90 días y combinaciones parciales de alcances G2-A++
            for idx, partial_scopes in enumerate((
                ["form_autofill", "passive_submission_id", "passive_submission_verdict",
                 "local_private_storage", "direct_ce_only", "background_submission_tab"],
                ["form_autofill", "passive_submission_id", "passive_submission_verdict",
                 "local_private_storage", "direct_ce_only", "user_initiated_auto_submit"],
                ["form_autofill", "passive_submission_id", "local_private_storage", "direct_ce_only",
                 "user_initiated_auto_submit", "background_submission_tab"],
            )):
                mp = write_manifest(base, self._manifest_g2app(scopes=partial_scopes), f"partial_{idx}.json")
                with self.assertRaises(g2.G2ConfigError, msg=f"Debió rechazar combinación parcial {idx}"):
                    g2.validate_g1_authorization(mp, now=NOW_OK)

            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(m_forbidden, now=NOW_OK, require_auto_submit=True)
            with self.assertRaises(g2.G2ConfigError):
                g2.validate_g1_authorization(m_over90, now=NOW_OK, require_auto_submit=True)

            # audit.jsonl registra los booleanos exactos (ej. background_tab=True con auto_submit=False)
            audit_log = base / "audit.jsonl"
            g2.record_audit_event(
                "start", mode="g2a_plus_plus_assist", result="ok",
                verdict_observe=False, background_tab=True, auto_submit=False,
                now=NOW_OK, audit_log=audit_log,
            )
            ev = json.loads(audit_log.read_text(encoding="utf-8").strip())
            self.assertTrue(ev["background_tab"])
            self.assertFalse(ev["auto_submit"])
            self.assertFalse(ev["verdict_observe"])
            self.assertFalse(ev["lookup"])
            self.assertFalse(ev["receipt"])

            cmd = g2.build_api_command(
                Path("backend/target/retolab-1.1.0.jar"),
                assist=True, verdict_observe=True, background_tab=True, auto_submit=True,
                extension_ids=(VALID_EXT_1,), g1_auth=m_g2app,
            )
            self.assertIn("--retolab.judge.bridge-enabled=true", cmd)
            self.assertIn("--retolab.judge.bridge-verdict-observe-enabled=true", cmd)
            self.assertIn("--retolab.judge.bridge-background-tab-enabled=true", cmd)
            self.assertIn("--retolab.judge.bridge-auto-submit-enabled=true", cmd)
            self.assertIn("--retolab.judge.lookup-enabled=false", cmd)
            self.assertIn("--retolab.judge.receipt.enabled=false", cmd)

            p_ok = subprocess.run(
                [sys.executable, str(SCRIPTS_DIR / "g2.py"), "verify-g1",
                 "--verdict-observe", "--background-tab", "--auto-submit",
                 "--g1-auth", str(m_g2app), "--extension-id", VALID_EXT_1],
                capture_output=True, text=True,
            )
            self.assertEqual(p_ok.returncode, 0, p_ok.stderr)
            self.assertIn('"auto_submit_allowed": true', p_ok.stdout)

            p_fail = subprocess.run(
                [sys.executable, str(SCRIPTS_DIR / "g2.py"), "verify-g1",
                 "--verdict-observe", "--background-tab", "--auto-submit",
                 "--g1-auth", str(m_g2ap), "--extension-id", VALID_EXT_1],
                capture_output=True, text=True,
            )
            self.assertNotEqual(p_fail.returncode, 0)
            self.assertIn("BLOQUEADO", p_fail.stderr)

    def test_inspect_enforces_auto_submit_and_background_tab_consistency(self):
        with tempfile.TemporaryDirectory() as tmp:
            lab = Path(tmp)
            manifest = write_manifest(lab, self._manifest_g2app())
            digest = g2.validate_g1_authorization(
                manifest, now=NOW_OK, extension_ids=(VALID_EXT_1,),
                require_verdict_observe=True, require_background_tab=True, require_auto_submit=True,
            )["digest_sha256"]
            state = {
                "name": "algora-g2-" + "a7" * 12,
                "api": 8741, "web": 5173, "runner": 45000,
                "assist": True, "verdict_observe": True, "background_tab": True, "auto_submit": True,
                "g1_auth": str(manifest), "g1_digest": digest, "extension_ids": [VALID_EXT_1],
            }

            def make_fetch(as_val=True, bg_val=True, vo_val=True, lookup_val=False, receipt_val=False):
                def _fetch(url):
                    if url.endswith("/services"):
                        return json.dumps({
                            "judge": {
                                "manual": True, "lookup": lookup_val, "assist": True,
                                "receipt": receipt_val, "verdictObserve": vo_val,
                                "autoSubmit": as_val, "backgroundTab": bg_val,
                            },
                            "runner": {"profiles": ["C", "CPP", "JAVA"]},
                        }).encode()
                    if url.endswith(g2.BRIDGE_STATUS_PATH):
                        return json.dumps({"enabled": True, "allowedExtensionIds": [VALID_EXT_1]}).encode()
                    return b"{}"
                return _fetch

            with mock.patch.object(g2.sp, "call", return_value=0):
                with mock.patch.object(g2, "fetch", side_effect=make_fetch()):
                    g2.inspect(state, now=NOW_OK)
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(as_val=False)):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(state, now=NOW_OK)
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(bg_val=False)):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(state, now=NOW_OK)
                # Si state espera G2-A+ (auto_submit=False) pero backend reporta autoSubmit=True -> fallo fail-closed
                with mock.patch.object(g2, "fetch", side_effect=make_fetch(as_val=True)):
                    with self.assertRaises(RuntimeError):
                        g2.inspect(dict(state, auto_submit=False, background_tab=False), now=NOW_OK)


class G1ParityAndPortPreflightTest(unittest.TestCase):
    def test_shared_g1_parity_corpus_matches_java_contract(self):
        corpus_path = SCRIPTS_DIR / "tests" / "fixtures" / "g1-parity-corpus.json"
        self.assertTrue(corpus_path.is_file(), "Falta scripts/tests/fixtures/g1-parity-corpus.json")
        corpus = json.loads(corpus_path.read_text(encoding="utf-8"))
        now = datetime.fromisoformat(corpus["nowUtc"].replace("Z", "+00:00"))
        ext_ids = corpus["defaultExtensionIds"]
        base = corpus["cases"][0]["manifest"]

        with tempfile.TemporaryDirectory() as tmp:
            for tc in corpus["cases"]:
                cid = tc["id"]
                expect_valid = tc["expectValid"]
                p = Path(tmp) / f"{cid}.json"
                expected_scopes = set()
                if "raw" in tc:
                    p.write_text(tc["raw"], encoding="utf-8")
                elif "manifest" in tc:
                    p.write_text(json.dumps(tc["manifest"]), encoding="utf-8")
                    expected_scopes = set(tc["manifest"]["scopes"])
                else:
                    m = json.loads(json.dumps(base))
                    m.update(tc["override"])
                    p.write_text(json.dumps(m), encoding="utf-8")

                if expect_valid:
                    summary = g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids)
                    self.assertTrue(summary["digest_sha256"], cid)
                    has_vo = "passive_submission_verdict" in expected_scopes
                    has_bg = "background_submission_tab" in expected_scopes
                    has_as = "user_initiated_auto_submit" in expected_scopes
                    if has_vo:
                        g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids, require_verdict_observe=True)
                    else:
                        with self.assertRaises(g2.G2ConfigError, msg=cid):
                            g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids, require_verdict_observe=True)
                    if has_bg:
                        g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids, require_background_tab=True)
                    else:
                        with self.assertRaises(g2.G2ConfigError, msg=cid):
                            g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids, require_background_tab=True)
                    if has_as:
                        g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids, require_auto_submit=True)
                    else:
                        with self.assertRaises(g2.G2ConfigError, msg=cid):
                            g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids, require_auto_submit=True)
                else:
                    with self.assertRaises(g2.G2ConfigError, msg=f"Debió rechazar {cid}"):
                        g2.validate_g1_authorization(p, now=now, extension_ids=ext_ids)

    def test_r4_preflight_loopback_ports_reports_conflicts_fail_closed(self):
        import socket

        with socket.socket() as s1, socket.socket() as s2:
            s1.bind((g2.HOST, 0))
            s1.listen(1)
            s2.bind((g2.HOST, 0))
            s2.listen(1)
            busy_api = s1.getsockname()[1]
            busy_web = s2.getsockname()[1]

            # Todos los puertos candidatos API ocupados -> G2ConfigError nombrando los puertos
            with self.assertRaises(g2.G2ConfigError) as ctx_api:
                g2.preflight_loopback_ports(api_options=(busy_api,), web_options=(busy_web,), strict_web=True)
            msg = str(ctx_api.exception)
            self.assertIn(str(busy_api), msg)
            self.assertIn(str(busy_web), msg)

            # Puerto web obligatorio ocupado con assist/nativo -> G2ConfigError nombrando puerto web
            with self.assertRaises(g2.G2ConfigError) as ctx_web:
                g2.preflight_loopback_ports(api_options=(0,), web_options=(busy_web,), strict_web=True)
            self.assertIn(str(busy_web), str(ctx_web.exception))

            # Puerto libre con strict_web=True -> devuelve puertos concretos
            api_p, web_p = g2.preflight_loopback_ports(api_options=(0,), web_options=(0,), strict_web=True)
            self.assertGreater(api_p, 0)
            self.assertGreater(web_p, 0)


if __name__ == "__main__":
    unittest.main()
