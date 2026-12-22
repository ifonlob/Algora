#!/usr/bin/env python3
"""Verify real contention of the judge check against every semantic service."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import time

from eval_judge import send as judge_send
from eval_refactoring import send


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    port = parser.parse_args().port
    source = ("public class solution{public static void main(String[] args)throws Exception{"
              + "Thread.sleep(1);" * 40 + "}}")
    competitors = ("completion", "signature", "hover", "diagnostics", "codeaction",
                   "definition", "declaration", "documentHighlight", "typeDefinition",
                   "documentSymbol", "prepareRename", "rename")
    simple = "public class solution{public static void main(String[] args){}}"
    with ThreadPoolExecutor(max_workers=len(competitors) + 1) as pool:
        checking = pool.submit(judge_send, port, "JAVA", source)
        time.sleep(.12)
        futures = {op: pool.submit(send, port, "JAVA", simple, op, 0,
                                    "total" if op == "rename" else None) for op in competitors}
        statuses = {}
        for op, future in futures.items():
            statuses[op] = future.result()[1]
        assert not checking.done() or set(statuses.values()) == {429}, (statuses, checking.done())
        payload, status, ms = checking.result()
        assert status == 200 and len(payload) == 80, (status, len(payload))
        print(f"JAVA judge 80 hallazgos {ms:.0f} ms; concurrentes={statuses}")
    for operation in competitors + ("judge",):
        if operation == "judge":
            result, status, _ = judge_send(port, "JAVA", simple)
        else:
            result, status, _ = send(port, "JAVA", simple, operation, 0,
                                     "total" if operation == "rename" else None)
        assert status == 200, (operation, status, result)
    print(f"Recuperación {len(competitors) + 1}/{len(competitors) + 1}")


if __name__ == "__main__":
    main()
