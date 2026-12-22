#!/usr/bin/env python3
"""Verify editor analysis on a disposable Algora instance with real engines."""

import argparse
import json
import statistics
import time
import urllib.request


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", required=True, type=int)
    port = parser.parse_args().port
    timings = {}

    def analyze(language, operation, marked):
        prefix, source = marked.split("|", 1)
        payload = json.dumps({
            "language": language, "operation": operation, "code": prefix + source,
            "offset": len(prefix.encode("utf-16-le")) // 2,
        }).encode()
        request = urllib.request.Request(f"http://127.0.0.1:{port}/api/v1/editor/analyze", payload,
                                         {"Content-Type": "application/json", "X-RetoLab": "1"})
        started = time.monotonic()
        with urllib.request.urlopen(request, timeout=8) as response:
            result = json.load(response)
        timings.setdefault(language, []).append((time.monotonic() - started) * 1000)
        return result

    def completion(language, source, expected=None, excluded=None):
        choices = analyze(language, "completion", source)
        names = {choice["label"] for choice in choices}
        assert expected is None or expected in names, (language, expected, names)
        assert excluded is None or excluded not in names, (language, excluded, names)

    completion("JAVA", "class solution { Object f(java.util.List<String> a) { return a.ge|; } }",
               "get", "stream")
    completion("JAVA", "class solution { Object f(java.util.List<String> a) { return a.get(0).sub|; } }",
               "substring", "repeat")
    completion("JAVA", "enum Color { RED, GREEN } class solution { Object f(){ return Color.G|; } }", "GREEN")
    completion("JAVA", "class solution { Object f(){ return java.nio.file.Fi|; } }", "Files")
    completion("JAVA", "class solution { Object f(boolean c, java.util.List<String> a){ return (c ? a : a).ge|; } }",
               "get")
    scanner = analyze("JAVA", "completion", "class solution { Object f(java.util.Scanner s){ return s.ne|; } }")
    assert [item["label"] for item in scanner].index("nextInt") < 5, scanner
    completion("JAVA", "class solution { Object f() { return java.util.List.of|; } }", excluded="of")
    completion("JAVA", "class solution { Object f(java.util.List<String> a) { return a.str|; } }", excluded="stream")
    completion("JAVA", 'class solution { Object f() { return "a".rep|; } }', excluded="repeat")
    completion("JAVA", "class solution { void f(final int outer) { class Local { int f() { return out|; } } } }",
               "outer")
    shadow = analyze("JAVA", "completion", 'class solution { void f(final int outer) { class Local {'
                     ' Object f() { String outer = ""; return out|; } } } }')
    assert any(item["label"] == "outer" and item["detail"] == "outer : java.lang.String" for item in shadow), shadow
    completion("C", "#include <stdio.h>\nvoid f(void) { fpri|; }", "fprintf")
    completion("C", "int main() { pri|", "printf")
    completion("C", "struct A { int cuenta; }; void f(struct A *p) { p->cu|; }", "cuenta")
    completion("C", "#include <stdi|", "stdio.h>")
    completion("CPP", "#include <vector>\nvoid f(){ std::vector<int> v; v.pu|; }", "push_back")
    completion("CPP", "namespace datos { int total; } int n = datos::to|;", "total")
    assert analyze("CPP", "completion", "void f(){ std::| }"), "std:: vacío en frío"
    completion("CPP", "#include <vec|", "vector>")
    completion("CPP", "#include <opti|", excluded="optional>")
    headers = analyze("CPP", "diagnostics", "#include <linux/types.h>\n__u32 value = 0;|")
    assert not [item for item in headers if item["severity"] == "error"], headers
    for header, prefix, excluded in (
        ("memory", "make_uni", "make_unique"), ("numeric", "gc", "gcd"),
        ("optional", "opt", "optional"), ("ranges", "ran", "ranges"),
    ):
        completion("CPP", f"#include <{header}>\nvoid f(){{ std::{prefix}|; }}", excluded=excluded)

    function = "int suma(int a, int b) { return a+b; }"
    array = analyze("JAVA", "signature",
                    "class A { void use(int[] values, int n){} void f(){use(new int[]{1,|2}, 3);} }")
    assert array.get("activeParameter") == 0, array
    for language in ("JAVA", "C", "CPP"):
        if language == "JAVA":
            body = "class solution { " + function + " int main() { return %s; } }"
        else:
            body = function + " int main() { return %s; }"
        assert analyze(language, "definition", body % "su|ma(1,2)"), language
        assert len(analyze(language, "references", body % "su|ma(1,2)")) >= 2, language
        prefix, _ = (body % "su|ma(1,2)").split("|", 1)
        hover = analyze(language, "hover", body % "su|ma(1,2)")
        assert len(hover) == 1, (language, hover)
        assert hover[0]["name"] == "suma" and hover[0]["returnType"] == "int", (language, hover)
        assert (hover[0]["from"], hover[0]["to"]) == (len(prefix) - 2, len(prefix) + 2), (language, hover)
        signature = analyze(language, "signature", body % "suma(1,|2)")
        assert signature.get("activeParameter") == 1, (language, signature)
        selected = signature["signatures"][signature["activeSignature"]]
        parameter = selected["parameters"][1]
        assert selected["label"][parameter["from"]:parameter["to"]] == "int b", selected
        problems = analyze(language, "diagnostics", body % "inexistente|")
        code = "compiler.err.cant.resolve.location" if language == "JAVA" else "undeclared_var_use"
        issue = next(item for item in problems if item["code"] == code)
        assert issue["source"] == ("javac" if language == "JAVA" else "clangd"), (language, issue)
        assert issue["severity"] == "error", (language, issue)
        assert (body % "inexistente")[issue["from"]:issue["to"]] == "inexistente", (language, issue)
    crlf = "class A {\r\n int f(){ return missing; }\r\n}"
    crlf_issues = analyze("JAVA", "diagnostics", crlf.replace("missing", "missing|"))
    crlf_issue = next(item for item in crlf_issues if item["code"] == "compiler.err.cant.resolve.location")
    assert crlf[crlf_issue["from"]:crlf_issue["to"]] == "missing", crlf_issue
    crlf_actions = analyze("CPP", "codeaction", "#include <iostream>\r\nint f(){ cout<<| 1; return 0; }")
    fix = next(item for item in crlf_actions if "std::cout" in item["title"])
    edit = fix["edits"][0]
    crlf_cpp = "#include <iostream>\r\nint f(){ cout << 1; return 0; }"
    assert crlf_cpp[edit["from"]:edit["to"]] == "cout", fix
    for language, values in timings.items():
        print(f"{language}: {len(values)} consultas correctas; "
              f"mediana {statistics.median(values):.0f} ms; máximo {max(values):.0f} ms")


if __name__ == "__main__":
    main()
