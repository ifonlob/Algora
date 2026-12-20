#!/usr/bin/env python3
"""Independent oracle: @ marks the cursor, «...» labels exact expected spans."""

import argparse
import json
from pathlib import Path
import re

from eval_navigation import analyze


CASES = [
    ("JAVA", "ctor-overload", "references",
     "class A { A(){} «A»(int i){} void f(){new A();new @«A»(1);} }"),
    ("JAVA", "ctor-delegation", "references",
     "class C { C(){«this»(1);} @«C»(int i){} }"),
    ("JAVA", "override", "references",
     "class P {void f(){}} class Q extends P {void «f»(){} void g(){super.f(); @«f»();}}"),
    ("JAVA", "shadow", "references",
     "class S {int a; void f(int «a»){this.a=@«a»; {int b=«a»;} } void g(int a){} }"),
    ("JAVA", "generic", "typeDefinition",
     "class «Item»{} class Box<T>{T element;} class U {Item f(Box<Item> b){return b.@element;}}"),
    ("JAVA", "nested", "definition",
     "class X {int n; class Y {int «n»; int f(){return @n+X.this.n;}}}"),
    ("JAVA", "ambiguous-use", "references",
     "class A {void @«f»(Integer i){} void f(String s){} void g(){f(null);«f»(1);}}"),
    ("JAVA", "incomplete", "definition", "class X {int «café»;\r\n int f(){/*😀*/ return @café;"),
    ("JAVA", "comment", "definition", "class X {int count; /* @count */}"),
    ("JAVA", "implicit-constructor", "definition", "class «A» { A make(){return new @A();} }"),
    ("C", "forward", "references",
     "int «run»(int); int g(){return @«run»(3);} int «run»(int x){return x;}"),
    ("C", "pointer", "definition",
     "int «inc»(int a){return a+1;} int (*fn)(int)=&@inc;"),
    ("C", "pointer-call", "definition",
     "int g(int (*«fn»)(int)){return @fn(3);}"),
    ("C", "nested", "references",
     "int n; int f(){int n=1; {int «n»=2; @«n»++;} return n;}"),
    ("C", "macro", "definition", "#define «STEP»(x) ((x)+1)\r\nint f(){/*😀*/return @STEP(3);}"),
    ("C", "macro-arg", "references",
     "#define TWICE(x) ((x)+(x))\nint f(int «v»){return TWICE(@«v»);}"),
    ("C", "homonym", "references",
     "struct X {int «n»;}; struct Y {int n;}; int f(struct X *x,struct Y *y){return x->@«n»+y->n;}"),
    ("C", "incomplete", "definition", "int «café»;\r\n int f(){/*😀*/return @café;"),
    ("C", "typo", "definition", "int counter; int g(){return @counte; }"),
    ("CPP", "overload", "references",
     "void f(int){} void «f»(double){} void g(){f(1);@«f»(1.0);}"),
    ("CPP", "template", "definition",
     "template<class T> struct A {T «value»;}; int f(A<int> x){return x.@value;}"),
    ("CPP", "ctor", "definition", "struct X {X(); «X»(int);}; X f(){return @X(1);}"),
    ("CPP", "ctor-refs", "references", "struct X {X(); @«X»(int);}; X f(){return «X»(1);}"),
    ("CPP", "override", "definition",
     "struct B{virtual void f();}; struct D:B{void «f»() override;}; void g(D& d){d.@f();}"),
    ("CPP", "forward", "declaration", "struct «Node»; struct Node { int x; }; @Node* p;"),
    ("CPP", "namespace", "references",
     "namespace a{int «i»;} namespace b{int i;} int f(){return a::@«i»+b::i;}"),
    ("CPP", "ambiguous", "references",
     "namespace x{int i;} namespace y{int i;} using namespace x; using namespace y; int n=@i;"),
    ("CPP", "macro-unicode", "definition",
     "#define «ADD»(x) ((x)+1)\r\nint f(){/*😀*/return @ADD(3);}"),
]


def cases():
    yield from CASES
    for language in ("JAVA", "C", "CPP"):
        for size in (79, 80, 81):
            var = "«v»" if size <= 80 else "v"
            body = "void f(){int @" + var + "=0;" + (var + "++;") * (size - 1) + "}"
            symbols = "".join(f"int «s{i}»;" if i < 80 else f"int s{i};" for i in range(size))
            if language == "JAVA":
                body = "class A {" + body + "}"
                symbols = "".join(f"class «S{i}»{{}}" if i < 80 else f"class S{i}{{}}" for i in range(size))
            for operation in ("references", "documentHighlight"):
                yield language, f"limit-{size}", operation, body
            yield language, f"limit-{size}", "documentSymbol", "@" + symbols


def decode(marked):
    code = ""
    expected = []
    offset = start = None
    units = 0
    for part in re.split("([«»@])", marked):
        if part == "@":
            offset = units
        elif part == "«":
            start = units
        elif part == "»":
            expected.append((start, units))
        else:
            code += part
            units += len(part.encode("utf-16-le")) // 2
    assert offset is not None
    return code, offset, expected


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--json", type=Path, required=True)
    args = parser.parse_args()
    rows = []
    for language, case, operation, marked in cases():
        code, offset, expected = decode(marked)
        items, status, ms = analyze(args.port, language, code, operation, offset)
        actual = sorted((item["from"], item["to"]) for item in items)
        exact = status == 200 and actual == expected
        if not exact:
            print(language, case, operation, status, len(actual), actual[:5], "!=", len(expected), expected[:5])
        rows.append(dict(language=language, case=case, operation=operation, status=status,
                         expected=expected, actual=actual, exact=exact, ms=ms))
    args.json.write_text(json.dumps(rows, indent=2) + "\n")
    print(f"{sum(row['exact'] for row in rows)}/{len(rows)} exactos")
    return int(not all(row["exact"] for row in rows))


if __name__ == "__main__":
    raise SystemExit(main())
