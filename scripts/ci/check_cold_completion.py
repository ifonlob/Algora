"""Verify first-result stability across independent C worker launches."""

from contextlib import closing

from eval_editor import c_cases
from verify_debug import Fixture


def main():
    language, _, marked, expected, _ = next(case for case in c_cases() if case[1] == "printf")
    prefix, suffix = marked.split("|")
    with closing(Fixture()) as fixture:
        fixture.start()
        for iteration in range(100):
            status, _ = fixture.http("/editor/analyze", dict(
                language="CPP", code="int n;", operation="documentSymbol", offset=0))
            assert status == 200, (iteration, status)
            status, results = fixture.http("/editor/analyze", dict(
                language=language, code=prefix + suffix, operation="completion",
                offset=len(prefix.encode("utf-16-le")) // 2))
            assert status == 200 and results and results[0]["label"] == expected, (
                iteration, status, [item["label"] for item in results])
    print("C cold: 100/100 first choice")


if __name__ == "__main__":
    main()
