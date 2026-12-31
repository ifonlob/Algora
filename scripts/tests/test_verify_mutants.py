"""Pruebas unitarias de validación dinámica del registro de mutantes (H-01)."""

from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parents[1] / "cert" / "verify-mutants.py"
SPEC = importlib.util.spec_from_file_location("verify_mutants", SCRIPT_PATH)
assert SPEC and SPEC.loader
VM = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VM)


class VerifyMutantsRegistryTest(unittest.TestCase):
    def _build_fixture(self, tmp: Path) -> None:
        (tmp / "backend/src/main/java/es/retolab").mkdir(parents=True)
        (tmp / "backend/src/main/java/es/retolab/Foo.java").write_text(
            "class Foo { int a = 1; int b = 2; int c = 3; }\n",
            encoding="utf-8",
        )
        (tmp / "backend/src/test/java/es/retolab").mkdir(parents=True)
        (tmp / "backend/src/test/java/es/retolab/FooTest.java").write_text(
            "class FooTest { void checksA() {} }\n",
            encoding="utf-8",
        )
        (tmp / "extension/tests").mkdir(parents=True)
        (tmp / "extension/tests/sample.test.mjs").write_text("import assert from 'node:assert';\n", encoding="utf-8")
        (tmp / "extension/src").mkdir(parents=True)
        (tmp / "extension/src/bar.js").write_text("const x = true; const y = false;\n", encoding="utf-8")

    def test_repository_registry_passes_without_hardcoded_count(self) -> None:
        repo_root = SCRIPT_PATH.parents[2]
        summary = VM.validate_registry(
            repo_root,
            VM.BACKEND_MUTANTS,
            VM.all_other_mutants(),
            VM.EQUIVALENT_MUTANTS,
        )
        self.assertGreater(summary["active"], 0)
        self.assertEqual(summary["active"] + summary["equivalent"], summary["total"])
        self.assertEqual(summary["unique_patterns"], summary["total"])

    def test_accepts_dynamic_active_and_equivalent_sequence(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_fixture(root)
            summary = VM.validate_registry(
                root,
                [("M1-foo-a", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA")],
                [("M2-bar-x", "extension/src/bar.js", "const x = true;", "const x = false;", ["node", "--test", "extension/tests/sample.test.mjs"])],
                [("M3-bar-equiv", "extension/src/bar.js", "const y = false;", "Equivalente demostrado: rama cubierta por guarda padre inmutable.")],
            )
            self.assertEqual(summary, {"active": 2, "equivalent": 1, "total": 3, "unique_patterns": 3})

    def test_rejects_duplicate_numeric_id(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_fixture(root)
            with self.assertRaisesRegex(RuntimeError, "ID numérico duplicado"):
                VM.validate_registry(
                    root,
                    [
                        ("M1-first", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA"),
                        ("M1-second", "backend/src/main/java/es/retolab/Foo.java", "int b = 2;", "int b = 0;", "FooTest#checksA"),
                    ],
                    [],
                )

    def test_rejects_sequence_gap(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_fixture(root)
            with self.assertRaisesRegex(RuntimeError, "no contigua"):
                VM.validate_registry(
                    root,
                    [
                        ("M1-first", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA"),
                        ("M3-gap", "backend/src/main/java/es/retolab/Foo.java", "int b = 2;", "int b = 0;", "FooTest#checksA"),
                    ],
                    [],
                )

    def test_rejects_duplicate_pattern(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_fixture(root)
            with self.assertRaisesRegex(RuntimeError, "patrón duplicado"):
                VM.validate_registry(
                    root,
                    [
                        ("M1-first", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA"),
                        ("M2-dup", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 9;", "FooTest#checksA"),
                    ],
                    [],
                )

    def test_rejects_missing_test_method_or_file(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_fixture(root)
            with self.assertRaisesRegex(RuntimeError, "método de prueba"):
                VM.validate_registry(
                    root,
                    [("M1-first", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#missing")],
                    [],
                )
            with self.assertRaisesRegex(RuntimeError, "archivo de prueba inexistente"):
                VM.validate_registry(
                    root,
                    [],
                    [("M1-bar", "extension/src/bar.js", "const x = true;", "const x = false;", ["node", "--test", "extension/tests/nope.test.mjs"])],
                )

    def test_rejects_noop_mutation_and_short_equivalent_justification(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_fixture(root)
            with self.assertRaisesRegex(RuntimeError, "sin cambio"):
                VM.validate_registry(
                    root,
                    [("M1-noop", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 1;", "FooTest#checksA")],
                    [],
                )
            with self.assertRaisesRegex(RuntimeError, "justificación insuficiente"):
                VM.validate_registry(
                    root,
                    [("M1-ok", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA")],
                    [],
                    [("M2-short", "extension/src/bar.js", "const y = false;", "equivalente")],
                )

    def test_classifies_assertion_vs_infra_failure(self) -> None:
        self.assertEqual(VM.classify_non_maven_result(["node", "x.mjs"], 0, "ok"), "SURVIVED")
        self.assertEqual(
            VM.classify_non_maven_result(["node", "x.mjs"], 1, "AssertionError [ERR_ASSERTION]: nope"),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(["node", "x.mjs"], 1, "SyntaxError: Unexpected token"),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(["python3", "-m", "unittest"], 1, "AssertionError: 1 != 2"),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(["/usr/bin/python3.12", "-m", "unittest"], 1, "AssertionError: 1 != 2"),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(["python3", "-m", "unittest"], 2, "AssertionError: boom"),
            "INFRA_ERROR",
        )
        # RES-02: falsos positivos (errores fatales junto a texto de fuente/traceback con AssertionError/ERR_ASSERTION).
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "SyntaxError: Unexpected token '}'\n  assert.throws(..., /AssertionError/);\n  code: 'ERR_ASSERTION'",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "ReferenceError: foo is not defined\nAssertionError [ERR_ASSERTION]: misleading source echo",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "Error [ERR_MODULE_NOT_FOUND]: Cannot find module './missing.js'\nAssertionError:",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["python3", "-m", "unittest"],
                1,
                "SyntaxError: invalid syntax\nAssertionError: misleading snippet\nFAILED (errors=1)",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["python3", "-m", "unittest"],
                1,
                "ImportError: cannot import name 'x'\nAssertionError: misleading snippet",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["python3", "-m", "unittest"],
                1,
                "ERROR: test_foo (test_mod.Foo)\nAssertionError: inside error\nFAILED (errors=1)",
            ),
            "INFRA_ERROR",
        )
        # RES-02: sin falsos negativos en formatos reales de Node y Python unittest.
        self.assertEqual(
            VM.classify_non_maven_result(
                ["python3", "-m", "unittest"],
                1,
                "AssertionError\nFAILED (failures=1)",
            ),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["python3", "-m", "unittest"],
                1,
                "AssertionError: 1 != 2\nFAILED (failures=1)",
            ),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "AssertionError [ERR_ASSERTION]: expected true to be false",
            ),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "  failureType: 'testCodeFailure'\n  code: 'ERR_ASSERTION'\n",
            ),
            "DETECTED",
        )
        # Un AssertionError citado dentro de TypeError/ReferenceError/Error/console.log (formato real node --test v24).
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "  TypeError [Error]: AssertionError: misleading\n    at foo (x.test.mjs:1:1)",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "  ReferenceError [Error]: AssertionError: fake\n    at foo (x.test.mjs:1:1)",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "  Error: AssertionError: embedded\n    at foo (x.test.mjs:1:1)",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "AssertionError: just a log\n  Error [ERR_GENERIC]: boom",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "standalone-spec.mjs"],
                1,
                "AssertionError: expected true to be false",
            ),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "  stdout: 'AssertionError: just a log'\n  Error: boom",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                ["node", "--test", "x.test.mjs"],
                1,
                "TypeError: cannot read properties of undefined\nAssertionError: quoted",
            ),
            "INFRA_ERROR",
        )

    def test_validate_registry_requires_java_method_declaration(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            self._build_fixture(root)
            test_file = root / "backend/src/test/java/es/retolab/FooTest.java"
            # Solo invocación y comentario (incluido comentario con 'void'), sin declaración real
            test_file.write_text(
                "class FooTest { void helper() { checksA(); // void checksA()\n /* void checksA() {} */ } }\n",
                encoding="utf-8",
            )
            with self.assertRaisesRegex(RuntimeError, "método de prueba"):
                VM.validate_registry(
                    root,
                    [("M1-call-only", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA")],
                    [],
                )
            # Declaraciones válidas (package-private, public, anotada con @Test, con parámetros, comentario en línea y URL)
            for decl in (
                "class FooTest { void checksA() {} }\n",
                "class FooTest { public void checksA(Path p) {} }\n",
                "class FooTest { @Test\n    void checksA() {} }\n",
                "class FooTest { @ParameterizedTest\n  protected static void checksA(String s) {} }\n",
                "class FooTest { void/*c*/checksA() {} }\n",
                'class FooTest { String u = "http://example.com/*"; void checksA() {} }\n',
            ):
                test_file.write_text(decl, encoding="utf-8")
                summary = VM.validate_registry(
                    root,
                    [("M1-decl-ok", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA")],
                    [],
                )
                self.assertEqual(summary["active"], 1)

    def test_surefire_parser_rejects_non_assertion_failure(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            ok_fail = Path(td) / "ok.xml"
            ok_fail.write_text(
                '<testsuite errors="0" skipped="0"><testcase name="checksA">'
                '<failure type="org.opentest4j.AssertionFailedError">expected</failure>'
                "</testcase></testsuite>",
                encoding="utf-8",
            )
            self.assertEqual(VM.parse_surefire_report(ok_fail, 1, "FooTest#checksA", "checksA"), ["checksA"])

            infra_fail = Path(td) / "infra.xml"
            infra_fail.write_text(
                '<testsuite errors="0" skipped="0"><testcase name="checksA">'
                '<failure type="java.lang.IllegalStateException">boom</failure>'
                "</testcase></testsuite>",
                encoding="utf-8",
            )
            with self.assertRaisesRegex(RuntimeError, "no asertivo"):
                VM.parse_surefire_report(infra_fail, 1, "FooTest#checksA", "checksA")

            missing_type = Path(td) / "missing_type.xml"
            missing_type.write_text(
                '<testsuite errors="0" skipped="0"><testcase name="checksA">'
                "<failure>sin tipo</failure>"
                "</testcase></testsuite>",
                encoding="utf-8",
            )
            with self.assertRaisesRegex(RuntimeError, "sin tipo explícito"):
                VM.parse_surefire_report(missing_type, 1, "FooTest#checksA", "checksA")

    def test_validate_registry_rejects_duplicate_equivalent_pattern(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "backend/src/main/java/es/retolab").mkdir(parents=True)
            (root / "backend/src/test/java/es/retolab").mkdir(parents=True)
            (root / "backend/src/main/java/es/retolab/Foo.java").write_text("int a = 1;", encoding="utf-8")
            (root / "backend/src/test/java/es/retolab/FooTest.java").write_text("void checksA() {}", encoding="utf-8")
            with self.assertRaisesRegex(RuntimeError, "patrón duplicado"):
                VM.validate_registry(
                    root,
                    [("M1-a", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "int a = 0;", "FooTest#checksA")],
                    [],
                    [("M2-dup", "backend/src/main/java/es/retolab/Foo.java", "int a = 1;", "Justificación suficientemente larga para el registro.")],
                )

    def test_classify_cargo_results_and_toml_resolution(self) -> None:
        cargo_cmd = ["cargo", "test", "--manifest-path", "desktop/tauri/Cargo.toml", "-p", "algora-policy"]
        self.assertEqual(VM.classify_non_maven_result(cargo_cmd, 0, "test result: ok. 8 passed"), "SURVIVED")
        self.assertEqual(
            VM.classify_non_maven_result(
                cargo_cmd,
                101,
                "thread 'tests::x' panicked at src/lib.rs:10:5:\nassertion failed: foo\ntest result: FAILED. 7 passed; 1 failed",
            ),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                cargo_cmd,
                101,
                "thread 'tests::external_url' panicked at src/lib.rs:312:13:\ndebía rechazar \"http://aceptaelreto.com/\"\ntest result: FAILED. 7 passed; 1 failed",
            ),
            "DETECTED",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                cargo_cmd,
                101,
                "thread 'tests::x' panicked at src/lib.rs:10:5:\ncalled `Option::unwrap()` on a `None` value\ntest result: FAILED. 7 passed; 1 failed",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                cargo_cmd,
                101,
                "error[E0308]: mismatched types\nerror: could not compile `algora-policy`",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(
                cargo_cmd,
                101,
                "error: aborting due to 1 previous error\ntest result: FAILED.",
            ),
            "INFRA_ERROR",
        )
        self.assertEqual(
            VM.classify_non_maven_result(cargo_cmd, 1, "test result: FAILED."),
            "INFRA_ERROR",
        )
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            resolved = VM._resolve_command_test_file(root, cargo_cmd)
            self.assertEqual(resolved, root / "desktop/tauri/Cargo.toml")
            discover_cmd = ["python3", "-m", "unittest", "discover", "-s", "desktop", "-p", "test_native_messaging.py"]
            self.assertEqual(
                VM._resolve_command_test_file(root, discover_cmd),
                root / "desktop/test_native_messaging.py",
            )


if __name__ == "__main__":
    unittest.main()
