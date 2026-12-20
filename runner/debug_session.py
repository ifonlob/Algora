"""Single-tenant, ephemeral debugger. Only fixed verbs and integers enter the adapter."""
import ast
import hmac
import json
import operator
import os
from pathlib import Path
import re
import secrets
import selectors
import subprocess
import tempfile
import threading
import time
import uuid


FILES = {"JAVA": "solution.java", "C": "solution.c", "CPP": "solution.cpp"}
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
        prefix = f"{self.sandbox.job_prefix}{identifier}-"
        result = "UNAVAILABLE"
        try:
            with tempfile.TemporaryDirectory(prefix=prefix, dir=self.sandbox.runtime) as tmp:
                work = Path(tmp)
                (work / FILES[self.language]).write_bytes(self.code.encode())
                (work / "stdin").write_bytes(self.stdin.encode())
                cmd = self.sandbox.command(work, unit, self.language, debug=True)
                with subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                      stderr=subprocess.DEVNULL, pass_fds=self.sandbox.launcher_fds) as proc:
                    try:
                        result = self.drive(proc)
                    finally:
                        if proc.poll() is None:
                            self.sandbox.stop(unit, proc)
        except (OSError, ValueError, TypeError, KeyError, AttributeError, RecursionError, subprocess.SubprocessError):
            result = "UNAVAILABLE"
        finally:
            with self.lock:
                self.publish("STOPPED" if self.cancel.is_set() else result)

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
                    if now - self.touched > 15:
                        return "EXPIRED"
                    if now - started > 300 or (self.state == "STARTING" and now - started > 10):
                        return "TIME_LIMIT"
                    if self.state in ("RUNNING", "PAUSING"):
                        running += now - last
                        if running > 8:
                            return "TIME_LIMIT"
                    last = now
                    if self.pending:
                        command = " ".join([self.pending, *map(str, self.points)]) + "\n"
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
        require(kind in {"DONE", "RUNTIME_ERROR", "OUTPUT_LIMIT", "COMPILE_ERROR",
                         "breakpoint", "step", "entry", "exception", "pause", "signal"})
        output = {key: event.get(key, "") for key in ("stdout", "stderr")}
        require(all(isinstance(v, str) for v in output.values()))
        if sum(len(v.encode()) for v in output.values()) > 65536:
            return "OUTPUT_LIMIT"
        self.output = output
        if kind in TERMINAL:
            return kind
        frames = snapshot(event["frames"], self.lines)
        require(frames)
        self.pending = None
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

    def handle(self, q):
        try:
            with self.lock:
                if self.closed:
                    return 503, {}
                require(isinstance(q, dict))
                session = self.active
                if q.get("action") == "start":
                    breakpoints = validate(q)
                    if session and session.thread.is_alive():
                        return 429, {}
                    if q["language"] not in self.sandbox.mounts:
                        return 503, {}
                    self.active = session = Session(self.sandbox, q, breakpoints)
                    response = dict(token=session.token, **session.view(), capabilities={
                        "engine": "JDI" if session.language == "JAVA" else "GDB",
                        "pointers": session.language != "JAVA", "collections": session.language != "C",
                        "exceptions": session.language == "JAVA"})
                    session.thread.start()
                    return 200, response
                require(isinstance(q.get("token"), str) and isinstance(q.get("action"), str))
                if not session or not hmac.compare_digest(session.token, q["token"]):
                    return 404, {}
                if q["action"] != "stop":
                    return session.control(q)
                require(set(q) == {"action", "token"})
                session.cancel.set()
            session.thread.join(6)
            if session.thread.is_alive():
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
