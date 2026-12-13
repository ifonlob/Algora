"""Regresiones R-104 y R-110: API y PostgreSQL reales, runner controlado en CI."""

import json
import os
import socket
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from uuid import uuid4

from persistence import check, request


PROFILE = {"engine": "fixture", "compiler": "Java sintético", "file": "solution.java",
           "memoryMib": 256, "compileSeconds": 5.0, "wallSeconds": 2.0,
           "outputBytes": 8192, "tasks": 32, "cpu": "fixture"}
OTHER_PROFILE = {**PROFILE, "compiler": "Java sintético posterior", "memoryMib": 512}

OUTCOMES_ID = 991110
OUTCOMES_PATH = f"/problems/{OUTCOMES_ID}"
MATCH_CODE = r"""public class solution {
    public static void main(String[] args) { System.out.print("salida \r\n"); }
}"""
SCENARIO_CODE = r"""public class solution {
    public static void main(String[] args) throws Exception {
        String mode = new java.io.BufferedReader(new java.io.InputStreamReader(System.in)).readLine();
        if ("exceso".equals(mode)) {
            char[] text = new char[131072];
            java.util.Arrays.fill(text, 'x');
            System.out.print(text);
        } else if ("pausa".equals(mode)) {
            Thread.sleep(4000);
        } else if ("excepcion".equals(mode)) {
            throw new IllegalStateException("R-110");
        } else {
            System.out.print("salida \r\n");
        }
    }
}"""
INVALID_CODE = "public class solution { // R-110"


def wait_for(read, accepts, message, seconds=8):
    deadline = time.monotonic() + seconds
    while True:
        value = read()
        if accepts(value):
            return value
        check(time.monotonic() < deadline, message)
        time.sleep(0.05)


def enqueue(request, generation, code, tests):
    return request("POST", OUTCOMES_PATH + "/runs", generation,
                   {"id": str(uuid4()), "code": code, "language": "JAVA", "tests": tests}, 202)


def finished(request, run):
    return wait_for(lambda: request("GET", f'/runs/{run["id"]}'),
                    lambda detail: detail["run"]["finishedAt"] is not None,
                    f'No terminó la ejecución {run["id"]}.', seconds=20)


def outcomes(detail):
    return [case["result"]["outcome"] if case["result"] else None for case in detail["cases"]]


def verify_outcomes(generation, request, with_service_failure=False):
    study = request("POST", "/personal-problems", generation, {
        "url": f"https://aceptaelreto.com/problem/statement.php?id={OUTCOMES_ID}",
        "title": "R-110: salidas sintéticas", "statement": "Ficha local para probar resultados.",
    }, 201)["study"]
    study = request("PUT", OUTCOMES_PATH + "/study", generation, {**study, "work": "PARKED"})
    check(study["work"] == "PARKED", "No se conservó el estado de trabajo elegido para la prueba.")

    def sample(mode, expected):
        return request("POST", OUTCOMES_PATH + "/tests", generation, {
            "origin": "PERSONAL", "name": mode, "stdin": mode + "\n", "expected": expected,
        }, 201)["id"]

    matching = sample("correcta", "salida \n")
    first = finished(request, enqueue(request, generation, MATCH_CODE, [matching]))
    check(first["run"]["state"] == "DONE" and outcomes(first) == ["MATCH"]
          and request("GET", OUTCOMES_PATH + "/official") == [],
          "Una coincidencia local no debe crear un veredicto oficial.")
    declared = request("POST", OUTCOMES_PATH + "/official", generation, {
        "revisionId": first["run"]["revisionId"], "verdict": "AC",
        "date": "2025-01-02", "reference": "Declaración sintética R-110",
    }, 201)
    check(declared["verdict"] == "AC" and declared["provenance"] == "DECLARADO"
          and declared["date"] == "2025-01-02" and declared["reference"] == "Declaración sintética R-110"
          and declared["revisionId"] == first["run"]["revisionId"],
          "El veredicto declarado no corresponde a la revisión original.")

    limit = request("GET", "/services")["runner"]["profiles"]["JAVA"]["outputBytes"]
    prefix = "x" * limit
    truncated = sample("exceso", prefix)
    later = finished(request, enqueue(request, generation, SCENARIO_CODE,
                                      [sample("sin esperado", None), truncated, sample("excepcion", "salida \n")]))
    check(later["run"]["state"] == "DONE"
          and outcomes(later) == ["OBSERVED", "OUTPUT_LIMIT", "RUNTIME_ERROR"],
          f"Resultados de la revisión posterior incorrectos: {outcomes(later)}.")
    observed, output_limit, runtime_error = [case["result"] for case in later["cases"]]
    check(observed["engine"]["stdout"] == "salida \r\n" and observed["difference"] is None,
          "Una prueba sin salida esperada solo debe mostrar la salida.")
    check(output_limit["engine"]["stdout"] == prefix and output_limit["difference"] is None,
          "El prefijo truncado coincide exactamente con el esperado, pero no puede compararse.")
    check(runtime_error["engine"]["phase"] == "RUNNING"
          and "IllegalStateException" in runtime_error["engine"]["stderr"],
          "No se conservó el diagnóstico del error de ejecución.")

    bad_compile = finished(request, enqueue(request, generation, INVALID_CODE, [matching]))
    check(bad_compile["run"]["state"] == "DONE" and outcomes(bad_compile) == ["COMPILE_ERROR"]
          and bad_compile["cases"][0]["result"]["engine"]["phase"] == "COMPILING"
          and bad_compile["cases"][0]["result"]["engine"]["stderr"],
          "No se distinguió el fallo de compilación con su diagnóstico.")

    queued = enqueue(request, generation, SCENARIO_CODE, [matching, sample("pausa", "salida \n"), truncated])
    path = f'/runs/{queued["id"]}'
    active = wait_for(lambda: request("GET", path),
                      lambda detail: detail["run"]["state"] == "RUNNING" and outcomes(detail) == ["MATCH", None, None],
                      "No se observó la segunda prueba en ejecución con la primera completada.")
    request("DELETE", path, generation)
    stopped = finished(request, queued)
    check(stopped["run"]["state"] == "CANCELED" and stopped["run"]["failure"] is None
          and stopped["cases"] == active["cases"],
          "Cancelar debe conservar el resultado parcial sin juzgar las pruebas pendientes.")

    if with_service_failure:
        interrupted = finished(request, enqueue(request, generation, SCENARIO_CODE,
                                                [matching, sample("infraestructura", "salida \n"), truncated]))
        check(interrupted["run"]["state"] == "FAILED" and interrupted["run"]["failure"]
              and outcomes(interrupted) == ["MATCH", "SERVICE_ERROR", None],
              "Un fallo de infraestructura debe conservar el primer caso y dejar sin juzgar los siguientes.")

    original, subsequent = first["run"], later["run"]
    history = request("GET", OUTCOMES_PATH + "/runs")
    check(original["revisionId"] != subsequent["revisionId"] and original in history and subsequent in history
          and request("GET", OUTCOMES_PATH + "/official") == [declared]
          and request("GET", OUTCOMES_PATH)["study"] == study,
          "El resultado posterior alteró el veredicto histórico o el estado de trabajo.")
    print("R-110: truncamiento, observación, diagnóstico, cancelación parcial y veredicto declarado: OK.")
    return matching, declared


def verify_unavailable(generation, request, matching, declared):
    check(not request("GET", "/services")["runner"]["available"], "El ejecutor de prueba sigue disponible.")
    failed = finished(request, enqueue(request, generation, MATCH_CODE, [matching]))
    saved = failed["run"]
    revision = request("GET", OUTCOMES_PATH + f'/revisions/{saved["revisionId"]}')
    check(saved["state"] == "FAILED" and saved["failure"] and outcomes(failed) == [None]
          and revision["code"] == MATCH_CODE and request("GET", OUTCOMES_PATH + "/official") == [declared],
          "El fallo del ejecutor no debe juzgar la prueba, perder la revisión ni cambiar el veredicto.")
    print("R-110: ejecutor ausente, revisión conservada y ningún veredicto local inventado: OK.")


def verify(generation, request=request):
    received = {}
    canceled = set()
    release = threading.Event()
    profile_changed = threading.Event()
    pause_started = threading.Event()

    class Runner(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def send_json(self, data, status=200):
            payload = json.dumps(data).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

        def do_POST(self):
            received[self.path] = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            self.send_json({}, 202)

        def send_result(self, **fields):
            self.send_json({"state": "DONE", "result": {
                "outcome": "OK", "phase": "RUNNING", "stdout": "", "stderr": "",
                "exitCode": 0, "wallMs": 1, "peakKiB": 1024, **fields,
            }})

        def do_DELETE(self):
            if self.path not in received:
                self.send_json({}, 404)
                return
            canceled.add(self.path)
            self.send_json({"state": "RUNNING", "result": None})

        def do_GET(self):
            if self.path == "/profiles":
                self.send_json({"JAVA": OTHER_PROFILE if profile_changed.is_set() else PROFILE})
            elif self.path not in received:
                self.send_json({}, 404)
            elif not release.is_set():
                self.send_json({"state": "RUNNING", "result": None})
            elif received[self.path]["code"] == INVALID_CODE:
                self.send_result(outcome="COMPILE_ERROR", phase="COMPILING", stderr="Sintaxis incompleta", exitCode=1)
            elif received[self.path]["code"] in (MATCH_CODE, SCENARIO_CODE):
                self.scenario_result(received[self.path]["stdin"])
            else:
                self.send_result(stdout="dos\r\n" if self.path == next(iter(received)) else "uno \n")

        def scenario_result(self, stdin):
            if stdin == "pausa\n":
                if self.path in canceled:
                    self.send_result(outcome="CANCELED", exitCode=None)
                else:
                    pause_started.set()
                    self.send_json({"state": "RUNNING", "result": None})
            elif stdin == "exceso\n":
                self.send_result(outcome="OUTPUT_LIMIT", stdout="x" * PROFILE["outputBytes"], exitCode=None)
            elif stdin == "excepcion\n":
                self.send_result(outcome="RUNTIME_ERROR", stderr="IllegalStateException: R-110", exitCode=1)
            elif stdin == "infraestructura\n":
                self.send_result(outcome="SERVICE_ERROR", exitCode=None)
            else:
                self.send_result(stdout="salida \r\n")

    with ThreadingHTTPServer(("127.0.0.1", 18742), Runner) as server:
        thread = threading.Thread(target=server.serve_forever)
        thread.start()
        try:
            def save_case(value):
                return request("POST", "/problems/116/tests", generation,
                               {"origin": "PERSONAL", "name": "Caso sintético", "stdin": value,
                                "expected": value}, 201)

            code = "public class solution { /* revisión de ejecución R-104 */ }"
            draft = request("GET", "/problems/116/draft?language=JAVA")
            original = request("PUT", "/problems/116/draft?language=JAVA", generation,
                               {"version": draft["version"], "code": "// borrador Java inicial"})
            first, second = save_case("uno\n"), save_case("dos\n")
            run = request("POST", "/problems/116/runs", generation,
                          {"id": str(uuid4()), "code": code, "language": "JAVA",
                           "tests": [second["id"], first["id"]]}, 202)
            path = f'/runs/{run["id"]}'
            active = wait_for(lambda: request("GET", path)["run"],
                              lambda run: run["state"] == "RUNNING" and run["finishedAt"] is None,
                              "El trabajo no llegó al estado RUNNING antes de editar.")
            check(active["profile"] == PROFILE, "No consta el perfil aplicado mientras se ejecuta.")
            changed = request("PUT", "/problems/116/draft?language=JAVA", generation,
                              {"version": original["version"], "code": "// borrador Java posterior"})
            draft_c = request("GET", "/problems/116/draft?language=C")
            c_version = request("PUT", "/problems/116/draft?language=C", generation,
                                {"version": draft_c["version"], "language": "C",
                                 "code": "int main(void) { return 0; }"})
            replacement = save_case("prueba modificada\n")
            check(replacement["id"] != first["id"], "Editar una prueba requiere un nuevo ID.")
            profile_changed.set()
            release.set()

            detail = wait_for(lambda: request("GET", path), lambda data: data["run"]["finishedAt"] is not None,
                              "La ejecución no terminó.")
            saved = detail["run"]

            check(saved["state"] == "DONE" and saved["revisionId"] == run["revisionId"]
                  and saved["sourceVersion"] == run["sourceVersion"] and saved["language"] == "JAVA"
                  and saved["profile"] == PROFILE and saved["comparator"] == "lf-exacto-v1",
                  "La ejecución no conservó la atribución original y el perfil aplicado.")
            cases = detail["cases"]
            check([case["test"] for case in cases] == [second, first], "Cambió el contenido u orden de las pruebas.")
            check([case["result"]["outcome"] for case in cases] == ["MATCH", "DIFFERENT"],
                  "La normalización CRLF o el espacio significativo no se conservaron.")
            check(list(received) == [f'/jobs/{case["attemptId"]}' for case in cases]
                  and list(received.values()) == [{"language": "JAVA", "code": code, "stdin": sample["stdin"]}
                                                  for sample in (second, first)],
                  "El adaptador no ejecutó la revisión y las pruebas originales.")
            revision = request("GET", f'/problems/116/revisions/{saved["revisionId"]}')
            check(revision["code"] == code and revision["language"] == "JAVA"
                  and saved in request("GET", "/problems/116/runs"), "No se conserva en historial.")
            check(request("GET", "/problems/116/draft?language=JAVA") == changed
                  and request("GET", "/problems/116/draft?language=C") == c_version,
                  "El resultado tardío modificó los borradores.")
            print("R-104: revisión, lenguaje, pruebas, comparador y perfil del resultado tardío: OK.")
            def cancel_after_runner_start(method, path, *args):
                if method == "DELETE":
                    check(pause_started.wait(5), "El doble no observó la segunda prueba en ejecución.")
                return request(method, path, *args)

            matching, declared = verify_outcomes(generation, cancel_after_runner_start, with_service_failure=True)
            check(len(canceled) == 1 and received[next(iter(canceled))]["stdin"] == "pausa\n",
                  "El doble debe recibir la cancelación del segundo intento.")
        finally:
            server.shutdown()
            thread.join()
    verify_unavailable(generation, request, matching, declared)


if __name__ == "__main__":
    check([name for _, name in socket.if_nameindex()] == ["lo"]
          and os.environ.get("PGDATABASE") == os.environ.get("PGUSER") == "algora_ci"
          and os.environ.get("PGHOST") == "127.0.0.1" and os.environ.get("PGPORT") == "5432",
          "Solo se permite la base algora_ci en la red aislada del banco.")
    generation = os.environ.get("ALGORA_CI_FRESH_GENERATION")
    check(bool(generation) and request("GET", "/workspace")["generation"] == generation,
          "La API no pertenece al banco desechable.")
    verify(generation)
