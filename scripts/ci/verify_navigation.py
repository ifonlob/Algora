#!/usr/bin/env python3
"""Verify isolation and contention through the disposable public API."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from threading import Barrier
import time
from urllib.request import Request, urlopen
import uuid

from eval_navigation import analyze, span


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--generation", required=True, help="Workspace generation of the disposable instance")
    args = parser.parse_args()

    def api(path, body=None):
        data = None if body is None else json.dumps(body).encode()
        request = Request(f"http://127.0.0.1:{args.port}/api/v1/{path}", data, {
            "X-RetoLab": "1", "Content-Type": "application/json", "X-RetoLab-Workspace": args.generation,
        })
        with urlopen(request, timeout=10) as response:
            return json.load(response)

    assert api("workspace")["generation"] == args.generation

    def definition(language, code, name, expected):
        result, status, _ = analyze(args.port, language, code, "definition", span(code, name, 1)[0])
        assert status == 200 and result == [dict(zip(("from", "to"), expected))], (language, status, result)

    # Identical symbol names, but very different positions and document contents.
    for language in ("C", "CPP"):
        first = "int target; int f(){return target;}"
        second = "/*😀*/\r\n\n\nint target; int f(){return target;}"
        for code in (first, second, first):
            definition(language, code, "target", span(code, "target", 0))
        external = '#include <stdio.h>\nint f(){return printf("x");}'
        result, status, _ = analyze(args.port, language, external, "definition", span(external, "printf", 0)[0])
        assert status == 200 and result == [], (language, status, result)
        structure = "struct Outer { int field; };"
        result, status, _ = analyze(args.port, language, structure, "documentSymbol", 0)
        owner, child = result
        assert status == 200 and owner["name"] == "Outer" and child["name"] == "field" and child["parent"] == owner["from"]
    print("C y C++: aislamiento entre instantáneas y exclusión de cabeceras verificados.", flush=True)

    test = api("problems/116/tests", {"origin": "PERSONAL", "name": "Contención de navegación",
                                     "stdin": "", "expected": None})
    run_id = str(uuid.uuid4())
    code = "class A { int target; int f(){ return target; } }"
    offset = span(code, "target", 1)[0]
    operations = ("definition", "completion", "signature", "hover", "diagnostics", "codeaction")
    barrier = Barrier(len(operations) + 1)

    def query(operation):
        barrier.wait()
        return analyze(args.port, "JAVA", code, operation, offset)

    with ThreadPoolExecutor(max_workers=len(operations)) as pool:
        futures = {operation: pool.submit(query, operation) for operation in operations}
        barrier.wait()
        job = api("problems/116/runs", {"language": "JAVA", "id": run_id, "tests": [test["id"]],
                                       "code": "public class solution { syntax_error }"})
        assert job["id"] == run_id
        deadline = time.monotonic() + 15
        compilation_overlapped = False
        outcomes = None
        while time.monotonic() < deadline:
            detail = api(f"runs/{run_id}")
            state = detail["run"]["state"]
            if state == "COMPILING" and any(not future.done() for future in futures.values()):
                compilation_overlapped = True
            if detail["cases"] and all(item["result"] for item in detail["cases"]):
                outcomes = [item["result"]["outcome"] for item in detail["cases"]]
                break
            time.sleep(.025)
        assert outcomes == ["COMPILE_ERROR"] and compilation_overlapped, (outcomes, compilation_overlapped)
        concurrent = {operation: future.result() for operation, future in futures.items()}
    statuses = {operation: result[1] for operation, result in concurrent.items()}
    assert list(statuses.values()).count(200) == 1 and list(statuses.values()).count(429) == len(operations) - 1, statuses
    print(f"Contención real: {statuses}; compilación concurrente terminó con el error de sintaxis esperado.")
    for operation in operations:
        _, status, _ = analyze(args.port, "JAVA", code, operation, offset)
        assert status == 200, (operation, status)
    definition("JAVA", code, "target", span(code, "target", 0))
    print("Los seis servicios se recuperan y el destino sigue siendo exacto.")


if __name__ == "__main__":
    main()
