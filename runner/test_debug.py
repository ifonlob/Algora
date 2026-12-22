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
            sandbox.command.side_effect = lambda work, *args, **kwargs: work.mkdir()
            with patch("subprocess.Popen") as popen, patch.object(session, "drive", return_value="STOPPED"):
                popen.return_value.__enter__.return_value.poll.return_value = None
                session.worker()
            self.assertEqual(session.state, "UNAVAILABLE")
            self.assertTrue(session.cleanup_failed)
            self.assertTrue(list(Path(root).glob("fixture-*")))

    def test_removal_failure_after_launcher_exit_is_not_a_success(self):
        with tempfile.TemporaryDirectory() as root:
            sandbox = Mock(runtime=Path(root), job_prefix="fixture-", launcher_fds=())
            session = Session(sandbox, self.base, {})
            session.cancel.set()
            sandbox.command.side_effect = lambda work, *args, **kwargs: work.mkdir()
            with patch("subprocess.Popen") as popen:
                proc = popen.return_value.__enter__.return_value
                proc.poll.return_value = 0
                session.worker()
            sandbox.stop.assert_called_once_with(sandbox.unit_name.return_value, proc, verify=True)
            self.assertEqual(session.state, "UNAVAILABLE")
            self.assertTrue(session.cleanup_failed)

    def test_bad_event_does_not_publish_partial_data(self):
        session = Session(None, self.base, {})
        with self.assertRaises(ValueError):
            session.receive(dict(event="entry", turn=0, stdout="discard", frames=[]))
        self.assertEqual(session.output["stdout"], "")

    def test_expired_session_cannot_be_renewed_during_retirement(self):
        session = Session(None, self.base, {})
        session.receive(dict(event="entry", turn=0, frames=[dict(name="main", line=1, locals=[], globals=[])]))
        session.touched -= 16
        self.assertEqual(session.control(dict(action="poll", token=session.token)), (404, {}))
        self.assertEqual(session.control(dict(action="continue", token=session.token, seq=session.seq)), (404, {}))

    def test_missing_or_unlimited_controller_refuses_launch(self):
        from server import Sandbox
        with tempfile.TemporaryDirectory() as root:
            group = Path(root)
            for name, value in (("memory.max", "402653184"), ("memory.swap.max", "0"),
                                ("cpu.max", "100000 100000"), ("pids.max", "48")):
                (group / name).write_text(value)
            self.assertTrue(Sandbox.debug_limits(group))
            for name in ("cpu.max", "memory.max", "memory.swap.max", "pids.max"):
                path = group / name
                original = path.read_text()
                path.write_text("max")
                self.assertFalse(Sandbox.debug_limits(group))
                path.unlink()
                self.assertFalse(Sandbox.debug_limits(group))
                path.write_text(original)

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
