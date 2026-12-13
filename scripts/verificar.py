#!/usr/bin/env python3
"""Comprobación de aceptación con PostgreSQL, Acepta el Reto y Java reales."""

import argparse
import datetime
import json
import time
import urllib.error
import urllib.request
import uuid


class API:
    def __init__(self, base):
        self.base = base.rstrip("/") + "/api/v1"
        self.generation = self.call("/workspace")["generation"]

    def call(self, path, data=None, method=None, status=200, preferences_version=None):
        headers = {"X-RetoLab": "1", "Content-Type": "application/json"}
        if hasattr(self, "generation"):
            headers["X-RetoLab-Workspace"] = self.generation
        if preferences_version is not None:
            headers["X-RetoLab-Preferences-Version"] = preferences_version
        request = urllib.request.Request(
            self.base + path, headers=headers,
            data=None if data is None else json.dumps(data).encode(), method=method,
        )
        try:
            response = urllib.request.urlopen(request, timeout=15)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            text = response.read()
            assert response.status == status, (path, response.status, text[:400])
            return json.loads(text) if text else None

    def run(self, problem, code, tests=None, identifier=None):
        payload = {"id": identifier or str(uuid.uuid4()), "code": code, "tests": tests or []}
        return self.call(f"/problems/{problem}/runs", payload, status=202)

    def wait_run(self, job, condition=None):
        return wait(lambda: self.call(f"/runs/{job['id']}"), condition or (lambda value: value["run"]["finishedAt"]))

    def test(self, problem, name, stdin, expected, origin="PERSONAL", validation=None):
        return self.call(f"/problems/{problem}/tests", {
            "name": name, "stdin": stdin, "expected": expected, "origin": origin, "validation": validation,
        }, status=201)["id"]


def wait(read, condition, seconds=100):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        value = read()
        if condition(value):
            return value
        time.sleep(.15)
    raise AssertionError(f"Se agotó el tiempo de espera: {value}")


def java(body):
    return ("import java.util.*;\npublic class solution {\n"
            "  public static void main(String[] args) throws Exception {\n"
            f"    {body}\n  }}\n}}\n")


VOLUMEN = java("Scanner in = new Scanner(System.in); int n = in.nextInt();"
               " while (n-- > 0) System.out.println(in.nextInt() / 100);")


def outcome(detail):
    return detail["cases"][0]["result"]["outcome"]


def test_ai(api, matched, with_ai):
    workspace = api.call("/workspace")
    prefs = workspace["preferences"]
    assert not prefs["allowAi"]
    request = {
        "action": "HINT", "level": 1, "instructions": "Mantén mi bucle",
        "code": None, "revisionId": matched["run"]["revisionId"], "runId": matched["run"]["id"],
        "send": False, "revealSolution": False,
    }
    hint = api.call("/problems/595/tutor", request, status=202)
    assert hint["state"] == "DONE" and hint["answer"]["proposedCode"] is None
    assert "¿" in hint["answer"]["nextStep"] and "public class" not in hint["answer"]["nextStep"]
    api.call("/problems/595/tutor", {**request, "level": 3, "send": True}, status=503)
    if not with_ai:
        print("Pista local sin código y consulta avanzada desactivada: OK", flush=True)
        return
    provider = api.call("/services")["ai"]
    assert provider["configured"] and provider["local"], "La prueba usa exclusivamente un proveedor local."
    api.call("/workspace/preferences", {**prefs, "allowAi": True}, "PUT",
             preferences_version=workspace["preferencesVersion"])
    try:
        queued = api.call("/problems/595/tutor", {
            **request, "action": "REVIEW", "level": 3, "send": True,
            "providerVersion": provider["version"],
            "instructions": "Mantén el bucle y explica en español cómo se procesa un caso.",
        }, status=202)
        result = wait(lambda: api.call(f"/tutor/{queued['id']}"),
                      lambda value: value["state"] not in ("QUEUED", "RUNNING"), seconds=60)
        assert result["state"] == "DONE", result["failure"]
        assert result["model"] == provider["model"] and result["answer"]["proposedCode"] is None
        assert result["revisionId"] == request["revisionId"] and result["promptVersion"] == "algora-es-4"
        print("IA real por loopback, modelo listado y revisión correcta: OK", flush=True)
    finally:
        workspace = api.call("/workspace")
        api.call("/workspace/preferences", {**workspace["preferences"], "allowAi": False}, "PUT",
                 preferences_version=workspace["preferencesVersion"])


def api_flow(api, with_ai):
    snapshot = api.call("/backup")
    personal = ("draft", "revision", "study", "execution", "execution_case", "tutoring", "official_result",
                "practice_session", "classification_change", "learning_observation")
    defaults = {"goal": "", "minutes": 25, "concepts": [], "intervals": [2, 7, 21],
                "allowAi": False, "dismissed": []}
    if (any(snapshot["tables"][key] for key in personal)
            or any(row["origin"] != "PUBLIC" for row in snapshot["tables"]["test_case"])
            or any(row["personal_only"] for row in snapshot["tables"]["problem"])
            or snapshot["settings"] != defaults):
        raise SystemExit("La verificación de restauración exige un espacio desechable y sin trabajo personal.")
    assert api.call("/services")["runner"]["available"]
    wait(lambda: api.call("/catalog/coverage"), lambda value: value["withSamples"] >= 20)
    wait(lambda: api.call("/imports/latest"), lambda current: not current or current["state"] not in ("QUEUED", "RUNNING"))
    catalog_job = api.call("/imports", {"mode": "CATALOG", "url": None, "volume": None}, status=202)
    indexed = wait(lambda: api.call("/imports/latest"), lambda current: current["id"] == catalog_job["id"]
                   and current["state"] not in ("QUEUED", "RUNNING"), seconds=180)
    assert indexed["state"] == "DONE", indexed
    coverage = api.call("/catalog/coverage")
    assert coverage["indexed"] == coverage["discovered"] == indexed["processed"], coverage
    timbalero = api.call("/catalog?q=%23776&volume=7&concept=Intervalos&level=3")["items"]
    assert [row["id"] for row in timbalero] == [776] and timbalero[0]["provisional"]
    assert timbalero[0]["classificationSource"] == "Estimación a partir del enunciado"
    print("Catálogo oficial filtrable y estimaciones de enunciado aplicadas a los retos sin nivel: OK", flush=True)

    detail = api.call("/problems/595")
    assert detail["tests"][0]["stdin"] == "2\n100\n306\n"
    saved = api.call("/problems/595/draft", {"version": None, "code": VOLUMEN}, "PUT")
    assert api.call("/problems/595")["draft"] == saved
    stale = api.call("/problems/595/draft", {"version": None, "code": "Cambio de otra pestaña"}, "PUT", 409)
    assert stale["code"] == "borrador_en_conflicto"

    session = api.call("/sessions", {"problemId": 595, "goal": "Practicar entrada", "minutes": 25, "review": False}, status=201)
    identifier = str(uuid.uuid4())
    first = api.run(595, VOLUMEN, identifier=identifier)
    assert api.run(595, VOLUMEN, identifier=identifier)["revisionId"] == first["revisionId"]
    match = api.wait_run(first)
    assert outcome(match) == "MATCH" and api.call("/problems/595/official") == []
    api.call(f"/sessions/{session['id']}", {
        "reflection": "Leí el contador, comprobé los límites de los IDs y escribí una línea por caso.",
        "autonomous": True, "scheduleReview": True, "code": VOLUMEN,
    }, "PUT")
    study = api.call("/problems/595")["study"]
    assert study["work"] == "REVIEW" and study["reviewAt"]
    study = api.call("/problems/595/study", {**study, "favorite": True}, "PUT")
    pending = api.call("/catalog?q=%23595&volume=5&concept=Bucles&level=1&work=REVIEW&favorite=true&review=true")
    assert [row["id"] for row in pending["items"]] == [595]
    assert api.call("/catalog?q=%23595&due=true")["items"] == []
    # Mantener una revisión y un resultado oficial declarado, incluso cuando otra versión no coincide.
    declared = api.call("/problems/595/official", {
        "revisionId": match["run"]["revisionId"], "verdict": "AC",
        "date": datetime.date.today().isoformat(), "reference": "Referencia sintética de verificación",
    }, status=201)
    assert declared["provenance"] == "DECLARADO"

    strategies = {
        116: 'Scanner in = new Scanner(System.in); for (int n = in.nextInt(); n > 0; n--) System.out.println("Hola mundo.");',
        149: "Scanner in = new Scanner(System.in); while(in.hasNextInt()) {"
             "int n=in.nextInt(), max=0; while(n-- > 0) max=Math.max(max,in.nextInt());System.out.println(max);}",
        217: 'Scanner in = new Scanner(System.in); while(in.hasNextInt()) { int n=in.nextInt();'
             'if(n == 0) break; System.out.println(n%2 == 0 ? "DERECHA" : "IZQUIERDA"); }',
    }
    for problem, body in strategies.items():
        work = api.wait_run(api.run(problem, java(body)))
        assert outcome(work) == "MATCH", (problem, work["cases"][0]["result"])
    print("Borrador confirmado y protegido, cuatro formatos de entrada, versiones y veredicto oficial separado: OK", flush=True)

    first_input = api.test(595, "Ejercicio A", "1\n599\n", "5\n")
    second_input = api.test(595, "Ejercicio B", "1\n600\n", "6\n", "VALIDATED",
                            "Contraste manual: el volumen 6 comienza en el ID 600 según la documentación oficial.")
    independent = api.wait_run(api.run(595, VOLUMEN, [first_input, second_input]))["cases"]
    assert [case["result"]["engine"]["stdout"] for case in independent] == ["5\n", "6\n"]
    observed = api.test(595, "Sin oráculo", "", None, "PROPOSED")
    assert outcome(api.wait_run(api.run(595, java('System.out.println("prueba");'), [observed]))) == "OBSERVED"
    sample_versions = {case["test"]["id"] for case in match["cases"]}

    for code, expected in [
        ("public class solution {", "COMPILE_ERROR"),
        (java('throw new IllegalStateException("prueba");'), "RUNTIME_ERROR"),
        (java('while (true) System.out.println("Salida de prueba con longitud suficiente");'), "OUTPUT_LIMIT"),
        (java('System.out.println("1 "); System.out.println("3");'), "DIFFERENT"),
        (java('System.out.print("1\\n3");'), "DIFFERENT"),
    ]:
        result = api.wait_run(api.run(595, code))["cases"][0]["result"]
        assert result["outcome"] == expected, result
        if expected == "DIFFERENT":
            assert result["difference"]["expectedChar"] == "\n"
        if expected in ("COMPILE_ERROR", "RUNTIME_ERROR"):
            assert result["engine"]["stderr"]
    print("Ejecución independiente, diagnósticos, límites de salida y diff de espacios/saltos: OK", flush=True)

    loop_code = java("while (true) { }")
    infinite = api.run(595, loop_code)
    api.wait_run(infinite, lambda value: value["run"]["state"] == "RUNNING")
    changed = api.call("/problems/595/draft", {"version": saved["version"], "code": "// Edición posterior\n" + VOLUMEN}, "PUT")
    exhausted = api.wait_run(infinite)
    assert outcome(exhausted) == "TIME_LIMIT"
    original = api.call(f"/problems/595/revisions/{exhausted['run']['revisionId']}")
    assert original["code"] == loop_code and api.call("/problems/595/draft") == changed
    canceled = api.run(595, loop_code)
    api.wait_run(canceled, lambda value: value["run"]["state"] == "RUNNING")
    api.call(f"/runs/{canceled['id']}", method="DELETE")
    stopped = api.wait_run(canceled)
    assert stopped["run"]["state"] == "CANCELED" and stopped["cases"][0]["result"] is None
    isolated = api.test(595, "Frontera de la caja", "", "aislado\n")
    isolation_code = java("""
      boolean soloLocal = true;
      Enumeration<java.net.NetworkInterface> interfaces = java.net.NetworkInterface.getNetworkInterfaces();
      while (interfaces.hasMoreElements()) soloLocal &= interfaces.nextElement().isLoopback();
      if (soloLocal && System.getenv("RETOLAB_RUNNER_TOKEN") == null && !new java.io.File("/home").exists()) {
          System.out.println("aislado");
      }
    """)
    assert outcome(api.wait_run(api.run(595, isolation_code, [isolated]))) == "MATCH"
    restored = api.call("/problems/595/restorations", {"revisionId": first["revisionId"], "version": changed["version"]}, status=201)
    assert restored["draft"]["code"] == VOLUMEN and restored["revision"]["restoredFrom"] == first["revisionId"]
    assert api.call("/problems/595/official")[0]["revisionId"] == first["revisionId"]
    print("Tiempo y cancelación, red/secretos, edición concurrente y restauración exacta: OK", flush=True)

    for _ in range(2):
        job = api.call("/imports", {"mode": "PROBLEM", "url": detail["problem"]["url"], "volume": None}, status=202)
        state = wait(lambda: api.call("/imports/latest"), lambda current: current["id"] == job["id"]
                     and current["state"] not in ("QUEUED", "RUNNING"))
        assert state["state"] == "DONE", state
    after_import = api.call("/problems/595")
    assert {test["id"] for test in after_import["tests"] if test["origin"] == "PUBLIC"} == sample_versions
    assert after_import["draft"]["code"] == VOLUMEN
    dashboard = api.call("/dashboard")
    assert len(dashboard["suggestions"]) == 3 and all(item["reason"] for item in dashboard["suggestions"])
    assert any(item["name"] == "Entrada y salida" and 595 in item["practiced"] for item in dashboard["skills"])
    test_ai(api, match, with_ai)

    backup = api.call("/backup")
    conflict = api.call("/backup", backup, status=409)
    assert conflict["code"] == "conflicto"
    api.call("/personal-data/deletion", {"confirmation": "no"}, status=400)
    api.generation = api.call("/personal-data/deletion", {"confirmation": "BORRAR"})["generation"]
    assert not api.call("/problems/595/draft")["version"]
    api.generation = api.call("/backup", backup)["generation"]
    assert api.call("/problems/595/draft")["code"] == VOLUMEN
    assert api.call("/problems/595/official")[0] == declared and api.call("/problems/595")["study"] == study
    assert api.wait_run(first)["cases"] == match["cases"]
    assert api.call("/catalog?q=%23776&volume=7&concept=Intervalos&level=3")["items"] == timbalero
    print("Dos importaciones idempotentes, seguimiento real y exportación/restauración relacional: OK", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--url", required=True, help="Dirección de la instancia desechable (por ejemplo, http://127.0.0.1:8744)")
    parser.add_argument("--base-desechable", action="store_true", required=True, help="Autoriza el borrado de los datos sintéticos creados por esta prueba")
    parser.add_argument("--con-ia-local", action="store_true")
    parser.add_argument("--solo-fallo-ejecutor", action="store_true")
    args = parser.parse_args()
    api = API(args.url)
    if args.solo_fallo_ejecutor:
        assert not api.call("/services")["runner"]["available"]
        failure = api.wait_run(api.run(595, VOLUMEN))
        assert failure["run"]["state"] == "FAILED" and failure["cases"][0]["result"] is None
        assert api.call(f"/problems/595/revisions/{failure['run']['revisionId']}")["code"] == VOLUMEN
        print("Fallo real del servicio de ejecución; la revisión se conserva: OK", flush=True)
    else:
        api_flow(api, args.con_ia_local)


if __name__ == "__main__":
    main()
