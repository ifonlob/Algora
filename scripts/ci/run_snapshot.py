"""Regresión R-104: API y PostgreSQL reales; protocolo del runner controlado."""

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


def verify(generation):
    received = {}
    release = threading.Event()
    profile_changed = threading.Event()

    def wait_for(read, accepts, message):
        deadline = time.monotonic() + 8
        while True:
            value = read()
            if accepts(value):
                return value
            check(time.monotonic() < deadline, message)
            time.sleep(0.05)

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

        def do_GET(self):
            if self.path == "/profiles":
                self.send_json({"JAVA": OTHER_PROFILE if profile_changed.is_set() else PROFILE})
            elif self.path not in received:
                self.send_json({}, 404)
            elif not release.is_set():
                self.send_json({"state": "RUNNING", "result": None})
            else:
                self.send_json({"state": "DONE", "result": {
                    "outcome": "OK", "phase": "RUNNING",
                    "stdout": "dos\r\n" if self.path == next(iter(received)) else "uno \n",
                    "stderr": "", "exitCode": 0, "wallMs": 1, "peakKiB": 1024,
                }})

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
        finally:
            server.shutdown()
            thread.join()


if __name__ == "__main__":
    check([name for _, name in socket.if_nameindex()] == ["lo"]
          and os.environ.get("PGDATABASE") == os.environ.get("PGUSER") == "algora_ci"
          and os.environ.get("PGHOST") == "127.0.0.1" and os.environ.get("PGPORT") == "5432",
          "Solo se permite la base algora_ci en la red aislada del banco.")
    generation = os.environ.get("ALGORA_CI_FRESH_GENERATION")
    check(bool(generation) and request("GET", "/workspace")["generation"] == generation,
          "La API no pertenece al banco desechable.")
    verify(generation)
