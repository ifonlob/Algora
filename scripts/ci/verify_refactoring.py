#!/usr/bin/env python3
"""Verify real contention of rename against every semantic service, then recovery."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import time

from eval_refactoring import decode, send


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    port = parser.parse_args().port
    source = "class X{void f(){int v=0;" + "v++;" * 79 + "}}"
    offset = source.index("v=")
    competitors = ("completion", "signature", "hover", "diagnostics", "codeaction",
                   "definition", "declaration", "documentHighlight", "typeDefinition",
                   "documentSymbol", "prepareRename")
    simple = "class X{int v; int f(){return v;}}"
    simple_offset = simple.index("v;")
    with ThreadPoolExecutor(max_workers=len(competitors) + 1) as pool:
        renaming = pool.submit(send, port, "JAVA", source, "rename", offset, "total")
        time.sleep(.12)
        futures = {op: pool.submit(send, port, "JAVA", simple, op, simple_offset) for op in competitors}
        statuses = {op: future.result()[1] for op, future in futures.items()}
        assert not renaming.done() or set(statuses.values()) == {429}, (statuses, renaming.done())
        renamed, status, ms = renaming.result()
        edits = renamed.get("edits", []) if isinstance(renamed, dict) else []
        assert status == 200 and len(edits) == 80, (status, len(edits))
        print(f"JAVA rename 80 ediciones {ms:.0f} ms; concurrentes={statuses}")
    for operation in competitors + ("rename",):
        result, status, _ = send(port, "JAVA", simple, operation, simple_offset,
                                 "total" if operation == "rename" else None)
        assert status == 200, (operation, status, result)
    print(f"Recuperación {len(competitors) + 1}/{len(competitors) + 1}")


if __name__ == "__main__":
    main()
