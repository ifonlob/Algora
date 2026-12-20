"""Runs the frozen debugger oracle through the local API, or a fresh real sandbox."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import sys
import time
from urllib.request import Request, urlopen
from urllib.error import HTTPError


def oracle(split):
    for row in Path("scripts/ci/debug.sha256").read_text().splitlines():
        digest, path = row.split()
        data = Path(path).read_bytes()
        assert hashlib.sha256(data).hexdigest() == digest, path
        if not split or path.endswith("_" + split + ".json"):
            yield from json.loads(data)


def api(port):
    def send(**query):
        req = Request(f"http://127.0.0.1:{port}/api/v1/debug", json.dumps(query).encode(),
                      {"Content-Type": "application/json", "X-RetoLab": "1"})
        try:
            with urlopen(req, timeout=10) as response:
                return json.load(response)
        except HTTPError as error:
            return {"state": {400: "INVALID", 404: "MISSING", 409: "STALE", 429: "BUSY"}.get(
                error.code, str(error.code))}
    return send


def wait(send, token, result, states=("STARTING", "RUNNING", "PAUSING")):
    deadline = time.monotonic() + 16
    while result["state"] in states:
        assert time.monotonic() < deadline, result
        time.sleep(.025)
        result = send(action="poll", token=token)
    return result


def launch(case):
    return dict(action="start", code=case["code"], language=case["language"],
                stdin=case.get("stdin", ""), breakpoints=case.get("breakpoints", {}))


def run(case, send):
    result = send(**launch(case))
    token = result.get("token")
    try:
        result = wait(send, token, result)
        assert result["state"] == case.get("initial", "PAUSED"), result
        for action, expected, *checks in case.get("steps", []):
            seq = result["seq"]
            result = wait(send, token, send(action=action, token=token, seq=seq))
            assert result["seq"] > seq, result
            if isinstance(expected, str):
                assert result["state"] == expected, result
                continue
            assert result["state"] == "PAUSED" and result["frames"][0]["line"] == expected, result
            if checks:
                for expr, value in checks[0].items():
                    reply = send(action="watch", token=token, seq=result["seq"], frame=0, expressions=[expr])
                    assert reply.get("values") == [value], (expr, value, reply, result)
            if len(checks) > 1:
                assert [f["name"] for f in result["frames"]] == checks[1], result
            if len(checks) > 2:
                assert result["reason"] == checks[2], result
        for stream in ("stdout", "stderr"):
            if stream in case:
                assert result[stream] == case[stream], result
    finally:
        if token:
            send(action="stop", token=token)


def direct():
    sys.path.insert(0, str(Path("runner").resolve()))
    from server import Sandbox, PROBES
    from debug_session import Debugger
    sandbox = Sandbox()
    sandbox.job_prefix = f"job-{os.getpid()}-"
    sandbox.unit_prefix = f"algora-eval-{os.getpid()}-"
    sandbox.verify()
    service = Debugger(sandbox)
    service.verify(PROBES)
    print("Verified debug profiles:", sorted(service.verified), flush=True)
    def send(**query):
        status, response = service.handle(query)
        return response if status == 200 else {"state": {400: "INVALID", 404: "MISSING",
            409: "STALE", 429: "BUSY"}.get(status, str(status))}
    return send


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int)
    parser.add_argument("--split", choices=["main", "regression", "holdout", "adversarial"])
    parser.add_argument("--case")
    args = parser.parse_args()
    send = api(args.port) if args.port else direct()
    count = failed = 0
    for case in oracle(args.split):
        if args.case and case["id"] != args.case:
            continue
        count += 1
        try:
            run(case, send)
            print(case["id"], "OK", flush=True)
        except AssertionError as error:
            print(case["id"], "FAIL", str(error)[:1600], flush=True)
            failed += 1
    print(f"{count-failed}/{count}")
    sys.exit(1 if failed or not count else 0)
