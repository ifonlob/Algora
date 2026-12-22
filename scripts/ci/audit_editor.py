"""Compare saved reports with #105, including suites whose evaluator failed."""

import argparse
import copy
import json
from pathlib import Path

from compare_editor import SUITES, fingerprint, normalized_observations, observations


def audit_mutations(reference):
    row = reference["observations"][56]
    original = row["actions"][0]["diagnostic"]["message"]
    debian = original.replace("/15/", "/14/").replace(":65:18:", ":63:18:")
    baseline = fingerprint(reference)
    for old, new in (("iostream", "vector"), ("std::cout", "std::cerr"),
                     ("63:18", "64:18"), ("63:18", "63:19"), ("x86_64", "aarch64"),
                     ("declared here", "defined here"), ("c++/14", "c++/15")):
        candidate = copy.deepcopy(reference)
        candidate["observations"][56]["actions"][0]["diagnostic"]["message"] = debian.replace(old, new)
        if fingerprint(candidate) == baseline:
            raise ValueError(f"Undetected diagnostic mutation: {old}")
    candidate = copy.deepcopy(reference)
    action = candidate["observations"][56]["actions"][0]
    action["diagnostic"]["message"] = debian
    if fingerprint(candidate) != baseline or debian == original:
        raise ValueError("Expected the Debian declaration to match")
    for obj, key, value in ((action, "title", "other"), (action, "preferred", False),
                            (action["diagnostic"], "to", 34), (action["diagnostic"], "code", "other"),
                            (action["diagnostic"], "severity", "warning"),
                            (action["edits"][0], "insert", "std::cerr")):
        previous = obj[key]
        obj[key] = value
        if fingerprint(candidate) == baseline:
            raise ValueError(f"Undetected action mutation: {key}")
        obj[key] = previous
    action["edits"][0]["insert"] = "/usr/lib/gcc/14/x"
    first = fingerprint(candidate)
    action["edits"][0]["insert"] = "/usr/lib/gcc/15/x"
    if fingerprint(candidate) == first:
        raise ValueError("GCC path collision in edit")
    print("Debian note accepted; 14 adversarial changes detected")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path)
    parser.add_argument("reports", type=Path)
    args = parser.parse_args()
    hashes = json.loads(Path(__file__).with_name("editor-105-fingerprints.json").read_bytes())
    literal = equivalent = total = 0
    for name, _, count, _ in SUITES:
        old, new = (json.loads((root / f"{name}.json").read_bytes())
                    for root in (args.reference, args.reports))
        if fingerprint(old, strict=True) != hashes[name] or old["sha256"] != new["sha256"]:
            raise ValueError(f"{name}: invalid reference or different corpus")
        if name == "pr94-correcciones":
            audit_mutations(old)
        expected, actual = observations(old), observations(new)
        if len(expected) != count or len(actual) != count:
            raise ValueError(f"{name}: wrong observation count")
        for i, (a, b, c) in enumerate(zip(expected, actual, normalized_observations(new))):
            a, b, c = (json.dumps(row, sort_keys=True) for row in (a, b, c))
            literal += a == b
            equivalent += a == c
            total += 1
            if a != b:
                print(name, i, actual[i].get("case"), actual[i].get("status"), "normalized" if a == c else "FAIL")
    print(f"Literal: {literal}/{total}; equivalent: {equivalent}/{total}")
    if equivalent != total:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
