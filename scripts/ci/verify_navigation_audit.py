#!/usr/bin/env python3
"""Additional real-engine checks for constructor destinations and service contention."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import time

from eval_navigation import analyze
from navigation_audit import decode


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    port = parser.parse_args().port
    for operation, marked in (
        ("declaration", "struct X {X(); «X»(int);}; X::X(int){} X f(){return @X(1);}"),
        ("definition", "struct X {X(); X(int);}; X::«X»(int){} X f(){return @X(1);}"),
        ("references", "struct X {X(); «X»(int);}; X::«X»(int){} X f(){return @«X»(1);}"),
        ("documentHighlight", "struct X {X(); «X»(int);}; X::«X»(int){} X f(){return @«X»(1);}"),
    ):
        source, offset, expected = decode(marked)
        items, status, _ = analyze(port, "CPP", source, operation, offset)
        actual = sorted((item["from"], item["to"]) for item in items)
        assert status == 200 and actual == expected, (operation, actual, expected)
        print("CPP", operation, actual)

    source, offset, expected = decode("class A {int «v»; int get(){return @«v»;}}")
    competing = ("completion", "signature", "hover", "diagnostics", "codeaction",
                 "definition", "declaration", "documentHighlight", "typeDefinition", "documentSymbol")
    with ThreadPoolExecutor(max_workers=len(competing) + 1) as pool:
        cold = pool.submit(analyze, port, "JAVA", source, "references", offset)
        # Force the navigation worker to own the slot during cold JVM startup.
        time.sleep(.2)
        contenders = {op: pool.submit(analyze, port, "JAVA", source, op, offset) for op in competing}
        statuses = {op: future.result()[1] for op, future in contenders.items()}
        assert not cold.done() and set(statuses.values()) == {429}, statuses
        items, status, ms = cold.result()
        assert status == 200 and sorted((r["from"], r["to"]) for r in items) == expected
        print(f"JAVA references {ms:.0f} ms; concurrentes {statuses}")
    for op in competing:
        assert analyze(port, "JAVA", source, op, offset)[1] == 200, op
    print("Recuperación 10/10")


if __name__ == "__main__":
    main()
