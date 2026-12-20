#!/usr/bin/env python3
"""Evaluate code actions: coverage, resolution after applying, new errors, latency."""

import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import time
import urllib.error
import urllib.request

from eval_diagnostics import compiler_oracle
from eval_signatures import LANGUAGES, percentile


def analyze(port, language, operation, code):
    data = json.dumps(dict(language=language, operation=operation, code=code, offset=0)).encode()
    request = urllib.request.Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze", data,
                                     {"Content-Type": "application/json", "X-RetoLab": "1"})
    started = time.monotonic()
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            result, status = json.load(response), response.status
    except urllib.error.HTTPError as error:
        result, status = [], error.code
    return result, status, (time.monotonic() - started) * 1000


def apply_edits(code, edits):
    units = code.encode("utf-16-le")
    for edit in sorted(edits, key=lambda item: item["from"], reverse=True):
        start, stop = edit["from"] * 2, edit["to"] * 2
        units = units[:start] + edit["insert"].encode("utf-16-le") + units[stop:]
    return units.decode("utf-16-le")


def valid_edits(code, edits):
    if not edits or len(edits) > 8:
        return False
    units = code.encode("utf-16-le")
    limit = len(units) // 2
    previous = None
    for edit in sorted(edits, key=lambda item: item["from"]):
        if not (0 <= edit["from"] <= edit["to"] <= limit) or len(edit["insert"]) > 512:
            return False
        if previous is not None and (edit["from"] < previous["to"] or edit["from"] == previous["from"]):
            return False
        try:
            units[:2 * edit["from"]].decode("utf-16-le")
            units[:2 * edit["to"]].decode("utf-16-le")
            edit["insert"].encode("utf-16-le")
        except UnicodeError:
            return False
        previous = edit
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--rounds", default=2, type=int)
    parser.add_argument("--json", type=Path)
    parser.add_argument("--audit-only", action="store_true", help="Run the independent post-merge audit.")
    args = parser.parse_args()
    records, hashes = [], {}
    splits = ("editor_quickfix_audit",) if args.audit_only else ("editor_quickfix", "editor_quickfix_holdout")
    for split in splits:
        data = Path(__file__).with_name(split + ".json").read_bytes()
        hashes[split] = hashlib.sha256(data).hexdigest()
        print(f"{split} sha256={hashes[split]}", flush=True)
        for language, case_id, code, spec in json.loads(data):
            for repetition in range(args.rounds):
                if repetition == 0:
                    other = next(lang for lang in LANGUAGES if lang != language)
                    analyze(args.port, other, "diagnostics", {"JAVA": "class A { int n = missing; }",
                                                              "C": "int f(){ return missing; }",
                                                              "CPP": "int f(){ return missing; }"}[other])
                actions, status, ms = analyze(args.port, language, "codeaction", code)
                before, before_status, _ = analyze(args.port, language, "diagnostics", code)
                found, applied = [], None
                unsafe = sum(not valid_edits(code, action["edits"]) for action in actions)
                for expected in spec["actions"]:
                    match = next((a for a in actions if expected["match"] in a["title"]), None)
                    found.append(match is not None)
                    if match is not None and expected.get("apply") and applied is None:
                        applied = match
                absent_ok = not any(text in action["title"] for action in actions for text in spec["absent"])
                forbidden_code_ok = not any(
                    action["diagnostic"]["code"] == forbidden
                    for action in actions for forbidden in spec.get("absentActionsForCode", []))
                resolved = new_errors = compiled = None
                if applied is not None:
                    target = next(e for e in spec["actions"] if e.get("apply"))
                    if valid_edits(code, applied["edits"]):
                        fixed = apply_edits(code, applied["edits"])
                        if "\r\n" in code and "\n" in fixed.replace("\r\n", ""):
                            unsafe += 1
                        after, after_status, _ = analyze(args.port, language, "diagnostics", fixed)
                        assert before_status == after_status == 200
                        before_codes = [d["code"] for d in before if d["severity"] == "error"]
                        after_codes = [d["code"] for d in after if d["severity"] == "error"]
                        if "resolves" in target:
                            resolved = (sum(d["code"] == target["resolves"] for d in after)
                                        < sum(d["code"] == target["resolves"] for d in before))
                            if not resolved:
                                unsafe += 1
                        introduced = [c for c in after_codes if c not in before_codes]
                        new_errors = introduced
                        if introduced:
                            unsafe += 1
                        if args.audit_only and repetition == 0:
                            compiler, = compiler_oracle([(language, case_id, fixed, [])])
                            compiled = not compiler["compiler_error"]
                            if not compiled:
                                unsafe += 1
                exact = (status == 200 and all(found) and absent_ok and forbidden_code_ok
                         and unsafe == 0 and (applied is not None or not any(e.get("apply") for e in spec["actions"])))
                records.append({
                    "split": split, "language": language, "case": case_id, "repetition": repetition,
                    "phase": "cold" if repetition == 0 else "hot", "status": status, "ms": round(ms, 2),
                    "expected": len(spec["actions"]), "found": sum(found),
                    "absent_ok": absent_ok and forbidden_code_ok, "applied": applied["title"] if applied else None,
                    "resolved": resolved, "new_errors": new_errors, "compiled": compiled, "unsafe": unsafe,
                    "returned": len(actions), "actions": actions, "exact": exact,
                })
                if not exact:
                    print(f"FALLO {split} {language} {case_id}: encontrados={found} ausente_ok={absent_ok} "
                          f"prohibido_ok={forbidden_code_ok} resuelto={resolved} nuevos={new_errors} "
                          f"acciones={[a['title'] for a in actions]}")
    stats = defaultdict(lambda: {"expected": 0, "found": 0, "cases": 0, "exact_cases": 0, "unsafe": 0, "returned": 0})
    times = defaultdict(list)
    for row in records:
        if row["repetition"] != 0:
            continue
        key = (row["split"], row["language"])
        stats[key]["expected"] += row["expected"]
        stats[key]["found"] += row["found"]
        stats[key]["cases"] += 1
        stats[key]["exact_cases"] += bool(row["exact"])
        stats[key]["unsafe"] += row["unsafe"]
        stats[key]["returned"] += row["returned"]
    for row in records:
        times[row["language"], row["phase"]].append(row["ms"])
    failed = any(not row["exact"] for row in records)
    for (split, language), values in sorted(stats.items()):
        coverage = f"{values['found']}/{values['expected']}"
        print(f"{split} {language}: cobertura={coverage}, casos exactos={values['exact_cases']}/{values['cases']}, "
              f"acciones devueltas={values['returned']}, inseguras={values['unsafe']}")
        failed |= values["found"] != values["expected"] or values["unsafe"] > 0 or values["exact_cases"] != values["cases"]
    for (language, phase), ms in sorted(times.items()):
        distribution = "/".join(str(percentile(ms, p)) for p in (.50, .95, .99))
        print(f"{language} {phase} n={len(ms)} ms p50/p95/p99={distribution}")
    if args.json:
        args.json.write_text(json.dumps({"sha256": hashes, "observations": records}, indent=2, ensure_ascii=False) + "\n")
    return failed


if __name__ == "__main__":
    raise SystemExit(main())
