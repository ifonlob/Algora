import unittest

from debug_session import Debugger, Session, evaluate, expression, validate
from unittest.mock import Mock, patch
from pathlib import Path
import tempfile


class Safety(unittest.TestCase):
    base = dict(action="start", language="C", code="int main(){}", stdin="", breakpoints={})

    def test_mount_is_not_a_probe(self):
        sandbox = Mock(mounts={"C": []}, profiles={})
        with patch("threading.Thread.start"):
            self.assertEqual(Debugger(sandbox).handle(self.base)[0], 503)

    def test_unsolicited_or_repeated_event_is_rejected(self):
        session = Session(None, self.base, {})
        event = dict(event="entry", turn=0, frames=[dict(name="main", line=1, locals=[], globals=[])])
        session.receive(event)
        with self.assertRaises(ValueError):
            session.receive(event)
        session.control(dict(action="continue", seq=session.seq, token=session.token))
        with self.assertRaises(ValueError):
            session.receive(event | {"event": "step"})

    def test_cancellation_failure_is_not_a_success(self):
        with tempfile.TemporaryDirectory() as root:
            sandbox = Mock(runtime=Path(root), job_prefix="fixture-", launcher_fds=())
            session = Session(sandbox, self.base, {})
            session.cancel.set()
            sandbox.stop.side_effect = OSError()
            with patch("subprocess.Popen") as popen, patch.object(session, "drive", return_value="STOPPED"):
                popen.return_value.__enter__.return_value.poll.return_value = None
                session.worker()
            self.assertEqual(session.state, "UNAVAILABLE")
            self.assertTrue(session.cleanup_failed)
            self.assertTrue(list(Path(root).glob("fixture-*")))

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
