#!/usr/bin/env python3
"""Corpus reproducible de evaluación del autocompletado (sin ajuste en el holdout).

Cada caso: (lang, tag, fuente con |, esperado, prohibidos).
El conjunto independiente se lee de editor_holdout.json.
"""
import argparse
import json
import hashlib
import math
from pathlib import Path
import time
import urllib.error
import urllib.request


def java_cases(holdout=False):
    p = 'zqx' if holdout else ''
    cases = [
        ('string-sub', 'class solution { Object f(String s){ return s.sub|; } }', 'substring', ['repeat']),
        ('string-len', 'class solution { Object f(String s){ return s.le|; } }', 'length', []),
        ('string-idx', 'class solution { Object f(String s){ return s.in|; } }', 'indexOf', ['codePoints']),
        ('sb-append', 'class solution { Object f(StringBuilder b){ return b.app|; } }', 'append', []),
        ('sb-delete', 'class solution { Object f(StringBuilder b){ b.del|; return b; } }', 'delete', []),
        ('array-clone', 'class solution { Object f(int[] a){ return a.cl|; } }', 'clone', []),
        ('list-get', 'class solution { Object f(java.util.List<String> a){ return a.ge|; } }', 'get', ['stream']),
        ('list-size', 'class solution { Object f(java.util.List<String> a){ return a.si|; } }', 'size', []),
        ('map-get', 'class solution { Object f(java.util.HashMap<String,Integer> m){ return m.ge|; } }', 'get', []),
        ('map-contains', 'class solution { Object f(java.util.HashMap<String,Integer> m){ return m.containsKe|; } }', 'containsKey', []),
        ('set-add', 'class solution { Object f(java.util.HashSet<String> s){ return s.ad|; } }', 'add', []),
        ('deque-first', 'class solution { Object f(java.util.Deque<String> q){ return q.getF|; } }', 'getFirst', []),
        ('pq-peek', 'class solution { Object f(java.util.PriorityQueue<Integer> q){ return q.pe|; } }', 'peek', []),
        ('stack-push', 'class solution { Object f(java.util.Stack<String> s){ return s.pu|; } }', 'push', []),
        ('collections-sort', 'class solution { void f(java.util.List<String> a){ java.util.Collections.sor|; } }', 'sort', []),
        ('arrays-sort', 'class solution { void f(int[] a){ java.util.Arrays.sor|; } }', 'sort', ['parallelSort']),
        ('math-max', 'class solution { Object f(){ return java.lang.Math.ma|; } }', 'max', []),
        ('math-sqrt', 'class solution { Object f(){ return java.lang.Math.sq|; } }', 'sqrt', []),
        ('scanner-int', 'class solution { Object f(java.util.Scanner s){ return s.nextI|; } }', 'nextInt', []),
        ('scanner-line', 'class solution { Object f(java.util.Scanner s){ return s.nextL|; } }', 'nextLine', []),
        ('br-read', 'class solution { Object f(java.io.BufferedReader b){ return b.readL|; } }', 'readLine', []),
        ('pw-print', 'class solution { void f(java.io.PrintWriter w){ w.pri|; } }', 'println', []),
        ('tok-next', 'class solution { Object f(java.util.StringTokenizer t){ return t.nextT|; } }', 'nextToken', []),
        ('ctor-arraylist', 'class solution { Object f(){ return new java.util.ArrayL|; } }', 'ArrayList', []),
        ('ctor-stringbuilder', 'class solution { Object f(){ return new StringBu|; } }', 'StringBuilder', []),
        ('enum-const', 'enum Color { RED, GREEN } class solution { Object f(){ return Color.G|; } }', 'GREEN', []),
        ('enum-values', 'enum Color { RED, GREEN } class solution { Object f(){ return Color.values|; } }', 'values', []),
        ('inherit', 'class A { int greet(){return 1;} } class B extends A {} class solution { Object f(B b){ return b.gr|; } }', 'greet', []),
        ('nested', 'class Outer { static class Inner { int deep; } } class solution { Object f(Outer.Inner i){ return i.de|; } }', 'deep', []),
        ('generic-chain', 'class solution { Object f(java.util.List<java.util.List<String>> a){ return a.get(0).ge|; } }', 'get', ['stream']),
        ('wildcard-type', 'class solution { Object f(java.util.List<? extends Number> a){ return a.get(0).in|; } }', 'intValue', []),
        ('own-field', f'class solution {{ int campo{p}Valor; Object f(){{ return campo|; }} }}'.replace('campo|', f'campo{p}|'), f'campo{p}Valor', []),
        ('local-var', f'class solution {{ Object f(){{ int mi{p}Variable = 1; return mi|; }} }}', f'mi{p}Variable', []),
        ('param', f'class solution {{ Object f(int parametro{p}){{ return parametro|; }} }}', f'parametro{p}', []),
        ('ternary', 'class solution { Object f(boolean c, java.util.List<String> a){ return (c ? a : a).ge|; } }', 'get', []),
        ('cast', 'class solution { Object f(Object o){ return ((java.util.List<String>) o).ge|; } }', 'get', []),
        ('new-chain', 'class solution { Object f(){ return new StringBuilder().app|; } }', 'append', []),
        ('fqn-package', 'class solution { Object f(){ return java.nio.file.Fi|; } }', 'Files', []),
        ('import-type', 'class solution { Object f(){ ArrayL| l = null; return l; } }', 'ArrayList', []),
        ('static-field', 'class solution { Object f(){ return java.lang.Math.PI|; } }', 'PI', []),
        ('wrapper-parse', 'class solution { Object f(){ return java.lang.Integer.par|; } }', 'parseInt', []),
        ('string-format', 'class solution { Object f(){ return String.fo|; } }', 'format', []),
        ('incomplete-semi', 'class solution { Object f(String s){ return s.su| } }', 'substring', []),
        ('incomplete-paren', 'class solution { Object f(String s){ return s.substring(0, s.|; } }', 'length', []),
        ('broken-before', 'class solution { Object f(String s){ int x = ; return s.le|; } }', 'length', []),
        ('fuzzy-camel', 'class solution { Object f(String s){ return s.sI|; } }', 'substring', []),
        ('fuzzy-nextint', 'class solution { Object f(java.util.Scanner s){ return s.nI|; } }', 'nextInt', []),
        ('expected-int', 'class solution { int f(String s){ return s.le|(); } }', 'length', []),
        ('expected-string', 'class solution { String f(String s){ return s.toS|(); } }', 'toString', []),
        ('method-ref-incompatible', 'class solution { void f(){ Runnable r = this::go|; } void go(){} }', None, ['go']),
    ]
    return [('JAVA', tag, src, exp, bad) for tag, src, exp, bad in cases]


def c_cases(holdout=False):
    p = 'zqx' if holdout else ''
    cases = [
        ('printf', '#include <stdio.h>\nint main() { pri|; }', 'printf', []),
        ('scanf', '#include <stdio.h>\nint main() { sca|; }', 'scanf', []),
        ('fopen', '#include <stdio.h>\nvoid f(){ FILE* x = fo|; }', 'fopen', []),
        ('strlen', '#include <string.h>\nvoid f(){ strl|; }', 'strlen', []),
        ('strcpy', '#include <string.h>\nvoid f(char*d){ strc|; }', 'strcpy', []),
        ('memcpy', '#include <string.h>\nvoid f(){ memc|; }', 'memcpy', []),
        ('sqrt', '#include <math.h>\nvoid f(){ sq|; }', 'sqrt', []),
        ('fabs', '#include <math.h>\nvoid f(){ fa|; }', 'fabs', []),
        ('malloc', '#include <stdlib.h>\nvoid f(){ ma|; }', 'malloc', []),
        ('atoi', '#include <stdlib.h>\nvoid f(){ at|; }', 'atoi', []),
        ('struct-arrow', 'struct A{int cuenta;}; void f(struct A*p){ p->cu|; }', 'cuenta', []),
        ('struct-dot', 'struct A{int cuenta;}; void f(struct A a){ a.cu|; }', 'cuenta', []),
        ('typedef-field', 'typedef struct { int total; } Nodo; void f(Nodo*n){ n->to|; }', 'total', []),
        ('fn-pointer', 'struct Ops { int (*calc)(int); }; void f(struct Ops*o){ o->ca|; }', 'calc', []),
        ('enum-const', 'enum E { UNO, DOS }; void f(){ return D|; }', 'DOS', []),
        ('own-var', 'void f(){ int acumulado'+p+'; acum|; }', 'acumulado'+p, []),
        ('own-fn', 'int suma'+p+'(int a){return a;} void f(){ sum|; }', 'suma'+p, []),
        ('ptr-deref', 'struct A{int count;}; void f(struct A*p){ (*p).co|; }', 'count', []),
        ('macro', '#define MAXV 10\nvoid f(){ return MA|; }', 'MAXV', []),
        ('include-hint', '#include <stdi|', 'stdio.h>', []),
        ('broken-before', 'int main( { printf("x"); pri|; }', 'printf', []),
        ('fuzzy-printf', '#include <stdio.h>\nvoid f(){ pf|; }', 'printf', []),
        ('abs', '#include <stdlib.h>\nvoid f(){ ab|; }', 'abs', []),
        ('qsort', '#include <stdlib.h>\nvoid f(){ qs|; }', 'qsort', []),
    ]
    return [('C', tag, src, exp, bad) for tag, src, exp, bad in cases]


def cpp_cases(holdout=False):
    p = 'zqx' if holdout else ''
    cases = [
        ('vector-push', '#include <vector>\nvoid f(){ std::vector<int> v; v.pu|; }', 'push_back', ['make_unique']),
        ('vector-size', '#include <vector>\nvoid f(){ std::vector<int> v; v.si|; }', 'size', []),
        ('vector-at', '#include <vector>\nvoid f(){ std::vector<int> v; v.at|; }', 'at', []),
        ('map-find', '#include <map>\nvoid f(){ std::map<int,int> m; auto it = m.fi|; }', 'find', []),
        ('map-insert', '#include <map>\nvoid f(){ std::map<int,int> m; m.in|; }', 'insert', []),
        ('unordered-find', '#include <unordered_map>\nvoid f(){ std::unordered_map<int,int> m; m.fi|; }', 'find', []),
        ('set-insert', '#include <set>\nvoid f(){ std::set<int> s; s.in|; }', 'insert', []),
        ('queue-front', '#include <queue>\nvoid f(){ std::queue<int> q; q.fr|; }', 'front', []),
        ('pq-top', '#include <queue>\nvoid f(){ std::priority_queue<int> q; q.to|; }', 'top', []),
        ('stack-push', '#include <stack>\nvoid f(){ std::stack<int> s; s.pu|; }', 'push', []),
        ('string-append', '#include <string>\nvoid f(){ std::string s; s.ap|; }', 'append', []),
        ('string-size', '#include <string>\nvoid f(){ std::string s; s.si|; }', 'size', []),
        ('pair-first', '#include <utility>\nvoid f(){ std::pair<int,int> p; p.fi|; }', 'first', []),
        ('tuple-get', '#include <tuple>\nvoid f(){ std::tuple<int,char> t; std::ge|; }', 'get', []),
        ('sort-algo', '#include <algorithm>\nvoid f(int*a,int*b){ std::sor|(a,b); }', 'sort', ['gcd']),
        ('find-algo', '#include <algorithm>\nvoid f(){ std::fi|; }', 'find', []),
        ('iterator-begin', '#include <vector>\nvoid f(){ std::vector<int> v; auto it = v.be|; }', 'begin', []),
        ('unique-ptr', '#include <memory>\nvoid f(){ std::unique_p|tr<int> p; }', 'unique_ptr', ['make_unique']),
        ('shared-ptr', '#include <memory>\nvoid f(){ std::shared_p|tr<int> p; }', 'shared_ptr', []),
        ('lambda-var', 'void f(){ auto suma'+p+' = [](int a,int b){ return a+b; }; return su|; }', 'suma'+p, []),
        ('auto-ptr', '#include <vector>\nstruct A{int count;}; void f(){ A a; auto p = &a; p->co|; }', 'count', []),
        ('inherit', 'class A{public:int greet(){return 1;}}; class B:public A{}; void f(B b){ b.gr|; }', 'greet', []),
        ('ns-own', 'namespace datos'+p+' { int total'+p+'; } void f(){ datos'+p+'::to|; }', 'total'+p, []),
        ('template-class', '#include <vector>\nvoid f(){ std::vec|; }', 'vector', []),
        ('include-hint', '#include <vec|', 'vector>', ['optional>']),
        ('include-modern', '#include <opti|', None, ['optional>']),
        ('gcd-modern', '#include <numeric>\nvoid f(){ std::gc|; }', None, ['gcd']),
        ('make-unique', '#include <memory>\nvoid f(){ std::make_uni|; }', None, ['make_unique']),
        ('ranges-modern', '#include <ranges>\nvoid f(){ std::ran|; }', None, ['ranges']),
        ('optional-modern', '#include <optional>\nvoid f(){ std::opt|; }', None, ['optional']),
        ('fuzzy-push', '#include <vector>\nvoid f(){ std::vector<int> v; v.pB|; }', 'push_back', []),
        ('chain-methods', '#include <string>\nvoid f(){ std::string s; s.append("x").ap|; }', 'append', []),
    ]
    return [('CPP', tag, src, exp, bad) for tag, src, exp, bad in cases]


def all_cases():
    original = java_cases() + c_cases() + cpp_cases()
    perturbed = java_cases(True) + c_cases(True) + cpp_cases(True)
    return original + [(language, f"{tag}-comentario", "// borrador\n" + source, expected, forbidden)
                       for language, tag, source, expected, forbidden in perturbed]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--port', type=int, default=8741)
    parser.add_argument('--holdout-only', action='store_true')
    parser.add_argument('--json', type=Path, help='Guardar observaciones sin código fuente.')
    args = parser.parse_args()
    cases = all_cases()
    if args.holdout_only:
        cases = json.loads(Path(__file__).with_name('editor_holdout.json').read_text())
    lat = {}
    hits5 = hits10 = 0
    reciprocal = 0
    forbidden = 0
    lat_all = []
    per_lang = {}
    observations = []
    for lang, tag, src, expected, bad in cases:
        pre, post = src.split('|', 1)
        code = pre + post
        off = len(pre.encode('utf-16-le')) // 2
        body = json.dumps(dict(language=lang, operation='completion', code=code, offset=off)).encode()
        req = urllib.request.Request(f'http://127.0.0.1:{args.port}/api/v1/editor/analyze', body,
                                     {'X-RetoLab': '1', 'Content-Type': 'application/json'})
        start = time.monotonic()
        try:
            with urllib.request.urlopen(req, timeout=12) as resp:
                proposals = json.load(resp)
                status = resp.status
        except urllib.error.HTTPError as error:
            proposals = []
            status = error.code
        labels = [item['label'] for item in proposals]
        ms = (time.monotonic() - start) * 1000
        lat.setdefault(lang, []).append(ms)
        lat_all.append(ms)
        per_lang.setdefault(lang, [0, 0])
        per_lang[lang][1] += 1
        rank = labels.index(expected) + 1 if expected in labels else 0
        observations.append({"language": lang, "tag": tag, "rank": rank, "status": status, "ms": round(ms),
                             "forbidden": [label for label in bad if label in labels]})
        if expected is None:
            ok = status == 200 and not any(b in labels for b in bad)
            forbidden += sum(1 for b in bad if b in labels)
            per_lang[lang][0] += ok
            if not ok:
                print(f'FALLO {lang} {tag}: prohibida presente {labels[:5]}')
            continue
        if expected in labels:
            reciprocal += 1 / rank
            hits5 += rank <= 5
            hits10 += rank <= 10
            per_lang[lang][0] += 1
        else:
            print(f'FALLO {lang} {tag}: esperado {expected} ausente en {labels[:6]}')
        forbidden += sum(1 for b in bad if b in labels)
    total_pos = sum(1 for c in cases if c[3] is not None)
    for lang, (got, tot) in sorted(per_lang.items()):
        print(f'{lang}: {got}/{tot}')
    lat_all.sort()
    def pct(p):
        return lat_all[math.ceil(p * len(lat_all)) - 1]
    checksum = hashlib.sha256(json.dumps(cases, ensure_ascii=False).encode()).hexdigest()
    print(f'corpus sha256={checksum} HTTP no-200={sum(row["status"] != 200 for row in observations)}')
    print(f'casos={len(cases)} positivos={total_pos} Hit@5={hits5}/{total_pos} Recall@10={hits10}/{total_pos} '
          f'Precision@5 (un objetivo etiquetado)={hits5 / (5 * total_pos):.3f} '
          f'MRR={reciprocal / total_pos:.3f} prohibidas={forbidden}')
    print(f'latencia ms p50={pct(.5):.0f} p95={pct(.95):.0f} p99={pct(.99):.0f} max={lat_all[-1]:.0f}')
    if args.json:
        args.json.write_text(json.dumps({"sha256": checksum, "observations": observations}, indent=2) + "\n")


if __name__ == '__main__':
    main()
