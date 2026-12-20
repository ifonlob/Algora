import unittest

from debug_session import evaluate, expression, validate


class Safety(unittest.TestCase):
    def test_only_snapshot_operations(self):
        frame = {"locals": [{"name": "a", "type": "int[]", "value": "2",
                             "children": [{"name": "[0]", "type": "int", "value": "4"}]}],
                 "globals": [{"name": "i", "type": "int", "value": "0"}]}
        self.assertEqual(evaluate(expression("a[i] + 3"), frame), 7)
        self.assertIs(evaluate(expression("a[0] == 4"), frame), True)
        for invalid in ("a[-1]", "missing", "a[3]", "a[0] % 0"):
            with self.assertRaises(ValueError):
                evaluate(expression(invalid), frame)

    def test_no_evaluation_or_unbounded_work(self):
        for invalid in ("f()", "a.b()", "x++", "a=3", "x;quit", "x\ny", "a[1:]", "x ** 9",
                        "x << 80", "1" * 100, "0+" * 100 + "1", "'a' * 100", "(x:=7)", "x.__class__"):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                expression(invalid)

    def test_launch_allowlist(self):
        base = dict(action="start", language="C", code="int main(){}", stdin="", breakpoints={})
        validate(base)
        for extra in (dict(path="/tmp"), dict(language="RUST"), dict(stdin="a"*65537),
                      dict(breakpoints={"2": ""}), dict(breakpoints={"1": "f()"}),
                      dict(code="\0"), dict(breakpoints={"1\nnext": ""})):
            with self.assertRaises(ValueError):
                validate(base | extra)
