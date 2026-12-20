"""Single-tenant, ephemeral debugger. Only fixed verbs and integers enter the adapter."""
import ast
import hmac
import json
import operator
import os
import re
import secrets
import selectors
import subprocess
import threading
import time
import uuid


FILES = {"JAVA": "solution.java", "C": "solution.c", "CPP": "solution.cpp"}
IDLE_SECONDS = 15
VERBS = {"continue", "into", "over", "out"}
TERMINAL = {"DONE", "COMPILE_ERROR", "RUNTIME_ERROR", "OUTPUT_LIMIT", "TIME_LIMIT",
            "EXPIRED", "STOPPED", "UNAVAILABLE"}
OPS = {ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul,
       ast.Mod: operator.mod, ast.Eq: operator.eq, ast.NotEq: operator.ne,
       ast.Lt: operator.lt, ast.LtE: operator.le, ast.Gt: operator.gt, ast.GtE: operator.ge}


def require(ok):
    if not ok:
        raise ValueError()


def expression(text):
    require(isinstance(text, str) and 0 < len(text) <= 120 and
            re.fullmatch(r"[\w .\[\]()+*%<>=!-]+", text) and "++" not in text and "--" not in text)
    try:
        root = ast.parse(text.strip(), mode="eval").body
    except SyntaxError:
        raise ValueError() from None
    nodes = list(ast.walk(root))
    require(len(nodes) <= 40)
    for node in nodes:
        require(type(node) in {ast.Name, ast.Load, ast.Attribute, ast.Subscript, ast.UnaryOp,
                               ast.USub, ast.Constant, ast.BinOp, ast.Compare, *OPS})
        if isinstance(node, ast.Attribute):
            require(not node.attr.startswith("__"))
        if isinstance(node, ast.Constant):
            require(type(node.value) is int and node.value.bit_length() <= 64)
        if isinstance(node, ast.Compare):
            require(len(node.ops) == 1)
    return root


def evaluate(root, frame):
    def find(items, name):
        for item in items:
            if item["name"] == name:
                return item
        raise ValueError()

    def visit(node):
        if isinstance(node, ast.Name):
            return find(frame["locals"] + frame["globals"], node.id)
        if isinstance(node, (ast.Attribute, ast.Subscript)):
            parent = visit(node.value)
            require(isinstance(parent, dict))
            key = node.attr if isinstance(node, ast.Attribute) else f"[{number(node.slice)}]"
            return find(parent.get("children", []), key)
        if isinstance(node, ast.Constant):
            return node.value
        if isinstance(node, ast.UnaryOp):
            return -number(node.operand)
        if isinstance(node, ast.Compare):
            return OPS[type(node.ops[0])](number(node.left), number(node.comparators[0]))
        left, right = number(node.left), number(node.right)
        if isinstance(node.op, ast.Mod):
            require(right != 0)
            return (abs(left) % abs(right)) * (-1 if left < 0 else 1)
        result = OPS[type(node.op)](left, right)
        require(result.bit_length() <= 128)
        return result

    def number(node):
        value = visit(node)
        if isinstance(value, dict):
            require(re.fullmatch(r"-?[0-9]{1,39}", value["value"]))
            value = int(value["value"])
        require(type(value) is int)
        return value

    value = visit(root)
    return value["value"] if isinstance(value, dict) else value


def points(raw, lines):
    require(isinstance(raw, dict) and len(raw) <= 32)
    result = {}
    for key, text in raw.items():
        require(isinstance(key, str) and re.fullmatch("[1-9][0-9]{0,4}", key) and int(key) <= lines)
        result[int(key)] = expression(text) if text != "" else None
    return result


def validate(q):
    require(isinstance(q, dict) and set(q) == {"action", "language", "code", "stdin", "breakpoints"})
    require(q["action"] == "start" and q["language"] in FILES)
    for key in ("code", "stdin"):
        require(isinstance(q[key], str) and len(q[key].encode()) <= 65536 and "\0" not in q[key])
    require(q["code"].strip() and not re.search(r"\r(?!\n)", q["code"]))
    return points(q["breakpoints"], q["code"].count("\n") + 1)


def snapshot(data, lines):
    """Rebuild, rather than forwarding, data from the untrusted namespace."""
    budget = 320

    def text(value):
        require(isinstance(value, str) and len(value) <= 256)
        return value.encode("utf-8", "replace").decode()

    def items(raw, depth=0):
        nonlocal budget
        require(isinstance(raw, list) and (not raw or depth <= 5))
        budget -= len(raw)
        require(budget >= 0)
        return [dict(name=text(v["name"]), type=text(v["type"]), value=text(v["value"]),
                     children=items(v.get("children", []), depth + 1)) for v in raw]

    frames = []
    require(isinstance(data, list) and len(data) <= 24)
    for f in data:
        require(type(f["line"]) is int and 1 <= f["line"] <= lines)
        frames.append(dict(name=text(f["name"]), line=f["line"], locals=items(f["locals"]),
                           globals=items(f["globals"])))
    return frames


class Session:
    def __init__(self, sandbox, q, breakpoints):
        self.sandbox = sandbox
        self.language = q["language"]
        self.code, self.stdin = q["code"], q["stdin"]
        self.lines = self.code.count("\n") + 1
        self.points = breakpoints
        self.token = secrets.token_hex(32)
        self.lock = threading.Lock()
        self.cancel = threading.Event()
        self.touched = time.monotonic()
        self.seq = 0
        self.turn = 0
        self.sent = "start"
        self.cleanup_failed = False
        self.finished = None
        self.pending = None
        self.output = {"stdout": "", "stderr": ""}
        self.publish("STARTING")
        self.thread = threading.Thread(target=self.worker, daemon=True)

    def publish(self, state, reason="", frames=None):
        self.seq += 1
        self.state = state
        self.frames = frames or []
        self.reason = reason

    def view(self):
        return dict(state=self.state, seq=self.seq, frames=self.frames,
                    reason=self.reason, **self.output)

    def control(self, q):
        with self.lock:
            # The cgroup and its files can disappear before stop() returns.
            # A late poll must not revive the old pause in that interval.
            if self.state == "EXPIRED" or (self.finished is None and time.monotonic() - self.touched > IDLE_SECONDS):
                return 404, {}
            action = q["action"]
            if action == "poll":
                require(set(q) == {"action", "token"})
                self.touched = time.monotonic()
                return 200, self.view()
            require(type(q.get("seq")) is int)
            if q["seq"] != self.seq or self.cancel.is_set():
                return 409, {}
            base = {"action", "token", "seq"}
            if action == "watch":
                require(set(q) == base | {"frame", "expressions"} and isinstance(q["expressions"], list)
                        and len(q["expressions"]) <= 12 and type(q["frame"]) is int
                        and 0 <= q["frame"] < len(self.frames))
                values = []
                for expr in q["expressions"]:
                    try:
                        values.append(str(evaluate(expression(expr), self.frames[q["frame"]])))
                    except ValueError:
                        values.append(None)
                return 200, dict(seq=self.seq, values=values)
            if action == "pause":
                require(set(q) == base)
                if self.state != "RUNNING" or self.pending:
                    return 409, {}
                self.publish("PAUSING")
            else:
                require(action in VERBS and set(q) in (base, base | {"breakpoints"}))
                if self.state != "PAUSED":
                    return 409, {}
                if "breakpoints" in q:
                    self.points = points(q["breakpoints"], self.lines)
                self.publish("RUNNING")
            self.pending = action
            self.touched = time.monotonic()
            return 200, self.view()

    def worker(self):
        identifier = str(uuid.uuid4())
        unit = self.sandbox.unit_name(identifier)
        work = self.sandbox.runtime / f"{self.sandbox.job_prefix}{identifier}-debug"
        result = "UNAVAILABLE"
        try:
            cmd = self.sandbox.command(work, unit, self.language, debug=True)
            with subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=subprocess.DEVNULL, pass_fds=self.sandbox.launcher_fds) as proc:
                self.cleanup_failed = True
                try:
                    if not self.cancel.is_set():
                        self.sandbox.allow_debug(unit, proc, work, FILES[self.language], self.code, self.stdin)
                        result = self.drive(proc)
                finally:
                    self.sandbox.stop(unit, proc, verify=True)
                    # Treat even an inaccessible path as a failed retirement.
                    try:
                        work.lstat()
                    except FileNotFoundError:
                        pass
                    else:
                        raise OSError("El directorio de depuración sigue presente")
                    self.cleanup_failed = False
        except (OSError, ValueError, TypeError, KeyError, AttributeError, RecursionError, subprocess.SubprocessError):
            result = "UNAVAILABLE"
        finally:
            with self.lock:
                self.finished = time.monotonic()
                self.code = self.stdin = ""
                if self.cleanup_failed:
                    self.publish("UNAVAILABLE")
                elif result == "EXPIRED" or self.cancel.is_set():
                    self.output = {"stdout": "", "stderr": ""}
                    self.publish("EXPIRED" if result == "EXPIRED" else "STOPPED")
                else:
                    self.publish(result)

    def drive(self, proc):
        buffer = bytearray()
        os.set_blocking(proc.stdin.fileno(), False)
        started = last = time.monotonic()
        running = 0
        with selectors.DefaultSelector() as selector:
            selector.register(proc.stdout, selectors.EVENT_READ)
            while not self.cancel.is_set():
                now = time.monotonic()
                with self.lock:
                    if now - self.touched > IDLE_SECONDS:
                        return "EXPIRED"
                    if now - started > 300 or (self.state == "STARTING" and now - started > 10):
                        return "TIME_LIMIT"
                    if self.state in ("RUNNING", "PAUSING"):
                        running += now - last
                        if running > 8:
                            return "TIME_LIMIT"
                    last = now
                    if self.pending:
                        if self.pending != "pause":
                            self.turn += 1
                            self.sent = self.pending
                        # Explicit steps have a single destination policy. A breakpoint in a
                        # callee must not turn Step Over into Step Into (even with a false guard).
                        lines = self.points if self.pending == "continue" else ()
                        command = " ".join([self.pending, str(self.turn), *map(str, lines)]) + "\n"
                        require(os.write(proc.stdin.fileno(), command.encode("ascii")) == len(command))
                        self.pending = None
                if not selector.select(.025):
                    continue
                chunk = os.read(proc.stdout.fileno(), 8192)
                if not chunk:
                    if buffer.startswith(b"COMPILE_ERROR\n"):
                        self.output["stderr"] = buffer[14:].decode(errors="replace")[:16000]
                        return "COMPILE_ERROR"
                    return "UNAVAILABLE"
                buffer.extend(chunk)
                if buffer.startswith(b"COMPILE_ERROR\n"):
                    require(self.state == "STARTING")
                    if len(buffer) > 65536:
                        return "OUTPUT_LIMIT"
                    continue
                require(len(buffer) <= 480000)
                while b"\n" in buffer:
                    line, _, buffer = buffer.partition(b"\n")
                    if not line.startswith(b"@"):
                        continue
                    event = json.loads(line[1:])
                    with self.lock:
                        end = self.receive(event)
                        if end:
                            return end
        return "STOPPED"

    def receive(self, event):
        kind = event["event"]
        require(type(event.get("turn")) is int and event["turn"] == self.turn)
        require(self.state in ("STARTING", "RUNNING", "PAUSING") and self.pending in (None, "pause"))
        if self.state == "STARTING":
            require(kind in {"entry", "exception", "signal", "RUNTIME_ERROR", "OUTPUT_LIMIT"})
        else:
            require(kind not in {"entry", "COMPILE_ERROR"})
        if kind == "step":
            require(self.sent in {"over", "out", "into"})
        if kind == "pause":
            require(self.state == "PAUSING")
        require(kind in {"DONE", "RUNTIME_ERROR", "OUTPUT_LIMIT", "COMPILE_ERROR",
                         "breakpoint", "step", "entry", "exception", "pause", "signal"})
        output = {key: event.get(key, "") for key in ("stdout", "stderr")}
        require(all(isinstance(v, str) for v in output.values()))
        if sum(len(v.encode()) for v in output.values()) > 65536:
            return "OUTPUT_LIMIT"
        if kind in TERMINAL:
            self.output = output
            return kind
        frames = snapshot(event["frames"], self.lines)
        require(frames)
        if kind == "breakpoint":
            require(self.sent == "continue" and frames[0]["line"] in self.points)
        self.pending = None
        self.output = output
        if kind == "breakpoint" and self.state != "PAUSING":
            cond = self.points.get(frames[0]["line"])
            if cond:
                try:
                    value = evaluate(cond, frames[0])
                    require(type(value) is bool)
                    if not value:
                        self.pending = "continue"
                        return None
                except ValueError:
                    kind = "condition"
        self.publish("PAUSED", kind, frames)


class Debugger:
    def __init__(self, sandbox):
        self.sandbox = sandbox
        self.lock = threading.Lock()
        self.active = None
        self.closed = False
        self.verified = set()
        self.verifying = False

    def verify(self, probes):
        self.verifying = True
        for language, code in probes.items():
            if self.closed or language not in self.sandbox.profiles:
                continue
            q = dict(language=language, code=code.decode(), stdin="36\n" if language == "C" else "5\n")
            probe = Session(self.sandbox, q, {})
            with self.lock:
                if self.closed:
                    return
                self.active = probe
                probe.thread.start()
            deadline = time.monotonic() + 12
            while probe.thread.is_alive() and not self.closed and time.monotonic() < deadline:
                with probe.lock:
                    paused = probe.state == "PAUSED"
                if paused:
                    probe.control(dict(action="continue", seq=probe.seq, token=probe.token))
                probe.thread.join(.04)
            if probe.thread.is_alive():
                probe.cancel.set()
                probe.thread.join(6)
            with self.lock:
                if probe.cleanup_failed or probe.thread.is_alive():
                    self.closed = True
                    return
                self.active = None
                if probe.state == "DONE" and probe.output["stdout"] == "6\n" and probe.turn:
                    self.verified.add(language)
        self.verifying = False

    def reap(self):
        with self.lock:
            s = self.active
            if s and not s.cleanup_failed and s.finished and time.monotonic() - s.finished > 15:
                self.active = None

    def handle(self, q):
        try:
            with self.lock:
                if self.closed:
                    return 503, {}
                require(isinstance(q, dict))
                session = self.active
                if session and session.cleanup_failed and not session.thread.is_alive():
                    return 503, {}
                if q.get("action") == "start":
                    breakpoints = validate(q)
                    if self.verifying or session and session.thread.is_alive():
                        return 429, {}
                    if q["language"] not in self.verified:
                        return 503, {}
                    self.active = session = Session(self.sandbox, q, breakpoints)
                    response = dict(token=session.token, **session.view(), capabilities={
                        "engine": "JDI" if session.language == "JAVA" else "GDB",
                        "pointers": session.language != "JAVA", "collections": session.language != "C",
                        "exceptions": session.language == "JAVA"})
                    session.thread.start()
                    return 200, response
                require(isinstance(q.get("token"), str) and isinstance(q.get("action"), str))
                if not session or session.state == "EXPIRED" or not hmac.compare_digest(session.token, q["token"]):
                    return 404, {}
                if q["action"] != "stop":
                    return session.control(q)
                require(set(q) == {"action", "token"})
                session.cancel.set()
            session.thread.join(6)
            if session.thread.is_alive() or session.cleanup_failed:
                return 503, {}
            with self.lock:
                if self.active is session:
                    self.active = None
            return 200, {"state": "STOPPED"}
        except (ValueError, KeyError, TypeError):
            return 400, {}

    def close(self):
        with self.lock:
            self.closed = True
            session = self.active
        if session:
            session.cancel.set()
            session.thread.join(6)
