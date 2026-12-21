#!/usr/bin/env python3
"""Exact oracle for semantic renaming, independently of expected server ranges.

Case sources mark the cursor with @ and every expected renamed occurrence
with «...».  The response is never used to build the expected candidate.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen

SPLITS = ("editor_refactoring", "editor_refactoring_regression",
          "editor_refactoring_holdout", "editor_refactoring_audit")


def units(text):
    return len(text.encode("utf-16-le")) // 2


def unit_map(code):
    return [units(code[:index]) for index in range(len(code) + 1)]


def decode(marked):
    code = ""
    expected = []
    cursor = None
    start = None
    for part in re.split(r"([«»@])", marked):
        if part == "@":
            cursor = len(code)
        elif part == "«":
            start = len(code)
        elif part == "»":
            expected.append((start, len(code)))
        else:
            code += part
    assert cursor is not None
    mapping = unit_map(code)
    token = re.search(r"[\w$]+", code[cursor:]) if cursor < len(code) else None
    if cursor and cursor < len(code) and (code[cursor - 1].isalnum() or code[cursor - 1] in "_$"):
        word = re.search(r"[\w$]+", code[:cursor + 1])
        match = list(re.finditer(r"[\w$]+", code[:cursor + 1]))[-1]
    elif token:
        match = re.finditer(r"[\w$]+", code[cursor:]).__next__()
        match = type("M", (), {"span": lambda self: (cursor + token.start(), cursor + token.end())})()
    else:
        raise AssertionError("cursor is not on an identifier")
    return code, mapping[cursor], [(mapping[a], mapping[b]) for a, b in expected], match, mapping


def send(port, language, code, operation, offset, name=None):
    body = dict(language=language, operation=operation, code=code, offset=offset)
    if name is not None:
        body["name"] = name
    request = Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze",
                      json.dumps(body).encode(),
                      {"Content-Type": "application/json", "X-RetoLab": "1"})
    started = time.monotonic()
    try:
        with urlopen(request, timeout=25) as response:
            return json.load(response), 200, (time.monotonic() - started) * 1000
    except HTTPError as error:
        return [], error.code, (time.monotonic() - started) * 1000


def compile_run(language, code):
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory)
        if language == "JAVA":
            source = path / "Main.java"
            source.write_text(code)
            jdk = Path(os.environ.get("RETOLAB_SANDBOX_JDK", "/usr/lib/jvm/java-17-openjdk-amd64"))
            subprocess.run([jdk / "bin/javac", str(source)], check=True, capture_output=True, timeout=20)
            result = subprocess.run([jdk / "bin/java", "-cp", directory, "Main"], capture_output=True, timeout=10)
        elif language == "C":
            source = path / "solution.c"
            source.write_text(code)
            subprocess.run(["gcc", "-std=c17", "-Wall", "-Wextra", "-Werror", str(source), "-o", str(path / "prog")],
                           check=True, capture_output=True, timeout=20)
            result = subprocess.run([str(path / "prog")], capture_output=True, timeout=10)
        else:
            source = path / "solution.cpp"
            source.write_text(code)
            subprocess.run(["g++", "-std=c++11", "-Wall", "-Wextra", "-Werror", str(source), "-o", str(path / "prog")],
                           check=True, capture_output=True, timeout=20)
            result = subprocess.run([str(path / "prog")], capture_output=True, timeout=10)
        return result.returncode, result.stdout, result.stderr


def oracle_candidate(code, expected_python, name):
    result = code
    # expected ranges here are Python indexes decoded again by caller.
    for start, end in sorted(expected_python, reverse=True):
        result = result[:start] + name + result[end:]
    return result


def python_ranges(marked):
    code = ""
    ranges = []
    start = None
    for part in re.split(r"([«»@])", marked):
        if part == "«":
            start = len(code)
        elif part == "»":
            ranges.append((start, len(code)))
        elif part != "@":
            code += part
    return ranges


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--split", action="append", choices=SPLITS)
    parser.add_argument("--json", type=Path)
    parser.add_argument("--rounds", type=int, default=1)
    args = parser.parse_args()
    splits = args.split or list(SPLITS)
    hashes, observations = {}, []
    for split in splits:
        data = Path(__file__).with_name(split + ".json").read_bytes()
        hashes[split] = hashlib.sha256(data).hexdigest()
        for case in json.loads(data):
            code, offset, expected, match, mapping = decode(case["source"])
            token_start, token_end = mapping[match.span()[0]], mapping[match.span()[1]]
            token = code[match.span()[0]:match.span()[1]]
            for repetition in range(args.rounds):
                prepared, pstatus, pms = send(args.port, case["language"], code, "prepareRename", offset)
                preparation_ok = False
                if case["prepare"] == "editable":
                    preparation_ok = (pstatus == 200 and isinstance(prepared, dict)
                                      and prepared.get("editable") is True
                                      and prepared.get("name") == token
                                      and (prepared.get("from"), prepared.get("to")) == (token_start, token_end)
                                      and prepared.get("kind") == case["kind"])
                else:
                    preparation_ok = (prepared == [] or (isinstance(prepared, dict)
                                  and prepared.get("editable") is False
                                  and prepared.get("kind", case["kind"]) == case["kind"]))
                renamed, rstatus, rms = send(args.port, case["language"], code, "rename", offset, case["name"])
                actual = []
                if isinstance(renamed, dict) and isinstance(renamed.get("edits"), list):
                    actual = sorted((item.get("from"), item.get("to")) for item in renamed["edits"]
                                    if isinstance(item, dict))
                    inserts_ok = all(item.get("insert") == case["name"] for item in renamed["edits"])
                else:
                    inserts_ok = False
                if case["rename"] == "apply":
                    rename_ok = rstatus == 200 and isinstance(renamed, dict) and inserts_ok and actual == expected
                else:
                    rename_ok = not actual
                exact = preparation_ok and rename_ok
                equivalent = None
                if case.get("run"):
                    try:
                        original = compile_run(case["language"], code)
                        candidate = oracle_candidate(code, python_ranges(case["source"]), case["name"])
                        changed = compile_run(case["language"], candidate)
                        equivalent = original == changed
                    except Exception as error:  # corpus or compiler failure is evidence, not a pass
                        equivalent = False
                        print("EXEC", split, case["language"], case["id"], type(error).__name__, error, flush=True)
                    exact = exact and equivalent is True
                if not exact:
                    print(split, case["language"], case["id"], "prepare", pstatus, prepared,
                          "rename", rstatus, actual, "!=", expected, "equiv", equivalent, flush=True)
                observations.append(dict(split=split, language=case["language"], case=case["id"],
                                         repetition=repetition, prepare_ok=preparation_ok,
                                         rename_ok=rename_ok, exact=exact, equivalent=equivalent,
                                         pstatus=pstatus, rstatus=rstatus, pms=pms, rms=rms,
                                         expected=expected, actual=actual))
    count = sum(row["exact"] for row in observations)
    print(f"{count}/{len(observations)} exactos; hashes: {hashes}")
    if args.json:
        args.json.write_text(json.dumps(dict(sha256=hashes, observations=observations), indent=2) + "\n")
    return int(count != len(observations))


if __name__ == "__main__":
    raise SystemExit(main())
