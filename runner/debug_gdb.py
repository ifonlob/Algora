"""Loaded by GDB -nx inside bwrap only. Never parse native expressions."""
import json
import os
import queue
import select
import signal
import threading

import gdb


SOURCE = ("/inputs/solution.c", "/inputs/solution.cpp")
COMMANDS = {"continue": "continue", "over": "next", "into": "step", "out": "finish"}
commands = queue.Queue(1)
finished = threading.Event()
event = None
inferior_pid = None
turn = 0
channels = {}
streams = {"stdout": bytearray(), "stderr": bytearray()}
output_lock = threading.Lock()


def drain():
    for fd, stream in channels.items():
        while True:
            try:
                data = os.read(fd, 8192)
            except BlockingIOError:
                break
            streams[stream].extend(data)
            if sum(map(len, streams.values())) > 65536:
                os.write(1, f'\n@{{"event":"OUTPUT_LIMIT","turn":{turn}}}\n'.encode())
                os._exit(1)


def emit(kind, frames=None):
    data = {"event": kind, "frames": frames, "turn": turn}
    with output_lock:
        drain()
        for key, raw in streams.items():
            data[key] = raw.decode(errors="replace")
    # Keep inferior output and GDB console text out of the protocol.
    raw = ("\n@" + json.dumps(data, ensure_ascii=False) + "\n").encode()
    while raw:
        raw = raw[os.write(1, raw):]


def read_commands():
    pending = b""
    while not finished.is_set():
        chunk = os.read(0, 512)
        if not chunk:
            os._exit(1)
        pending += chunk
        while b"\n" in pending:
            line, _, pending = pending.partition(b"\n")
            verb, number, *numbers = line.decode("ascii").split()
            if verb == "pause":
                if inferior_pid:
                    os.kill(inferior_pid, signal.SIGINT)
            else:
                commands.put((verb, int(number), [int(n) for n in numbers]))


def output_guard():
    while not finished.is_set():
        if select.select(list(channels), [], [], .25)[0]:
            with output_lock:
                drain()


def location(frame):
    sal = frame.find_sal()
    if sal.symtab and sal.symtab.fullname() in SOURCE and sal.line:
        return sal
    return None


class Inspector:
    def __init__(self):
        self.left = 300

    def value(self, name, val, depth=0):
        self.left -= 1
        node = dict(name=name[:120], type=str(val.type)[:120], value="…", children=[])
        try:
            t = val.type.strip_typedefs()
            if val.is_optimized_out:
                node["value"] = "no disponible"
                return node
            if t.code in (gdb.TYPE_CODE_REF, gdb.TYPE_CODE_RVALUE_REF):
                val = val.referenced_value()
                t = val.type.strip_typedefs()
            children = node["children"]

            def child(key, item):
                if self.left > 0 and depth < 5:
                    children.append(self.value(key, item, depth + 1))

            if t.code == gdb.TYPE_CODE_ARRAY:
                low, high = t.range()
                node["value"] = f"[{high-low+1}]"
                for i in range(low, min(high + 1, low + 16)):
                    child(f"[{i}]", val[i])
            elif t.code == gdb.TYPE_CODE_PTR:
                address = int(val)
                node["value"] = hex(address) if address else "nullptr"
                if address and depth < 5 and t.target().code not in (gdb.TYPE_CODE_VOID, gdb.TYPE_CODE_FUNC):
                    child("[0]", val.dereference())
            elif t.code == gdb.TYPE_CODE_STRUCT and (t.tag or "").startswith("std::vector<"):
                impl = val["_M_impl"]
                first = impl["_M_start"]
                count = int(impl["_M_finish"] - first)
                if 0 <= count <= 10000000:
                    node["value"] = f"[{count}]"
                    for i in range(min(count, 16)):
                        child(f"[{i}]", first[i])
            elif t.code in (gdb.TYPE_CODE_STRUCT, gdb.TYPE_CODE_UNION):
                node["value"] = "{…}"
                for field in t.fields()[:16]:
                    if field.name and not field.is_base_class:
                        child(field.name, val[field])
            elif t.code in (gdb.TYPE_CODE_INT, gdb.TYPE_CODE_BOOL, gdb.TYPE_CODE_CHAR):
                node["value"] = str(int(val))[:120]
            elif t.code in (gdb.TYPE_CODE_FLT, gdb.TYPE_CODE_ENUM):
                node["value"] = val.format_string(raw=True)[:120]
        except (gdb.error, RuntimeError, ValueError, OverflowError):
            node["value"] = "no disponible"
        return node

    def frame(self, frame, sal):
        local, shared = [], []
        block = frame.block()
        while block and self.left:
            outer = block.is_global or block.is_static
            items = shared if outer else local
            for sym in block:
                if not self.left or len(items) >= 32:
                    break
                if not (sym.is_argument or sym.is_variable):
                    continue
                if outer and (not sym.symtab or sym.symtab.fullname() not in SOURCE):
                    continue
                if not outer and not sym.is_argument and sym.line >= sal.line:
                    continue
                try:
                    items.append(self.value(sym.name, sym.value(frame)))
                except (gdb.error, RuntimeError):
                    continue
            block = block.superblock
        return dict(name=(frame.name() or "?")[:120], line=sal.line, locals=local, globals=shared)

    def stack(self):
        frame = gdb.newest_frame()
        stack = []
        for _ in range(64):
            if not frame or len(stack) >= 24:
                break
            sal = location(frame)
            if sal:
                stack.append(self.frame(frame, sal))
            frame = frame.older()
        return stack


def stopped(e):
    global event
    event = e


def run():
    global inferior_pid, turn
    gdb.events.stop.connect(stopped)
    gdb.events.exited.connect(stopped)
    gdb.execute("set pagination off")
    gdb.execute("set print elements 16")
    gdb.execute("set print max-depth 3")
    gdb.execute("set print frame-arguments none")
    gdb.execute("set confirm off")
    gdb.execute("set step-mode off")
    gdb.Breakpoint("main", temporary=True, internal=True)
    for path in streams:
        os.mkfifo(path, 0o600)
        channels[os.open(path, os.O_RDWR | os.O_NONBLOCK)] = path
    threading.Thread(target=read_commands, daemon=True).start()
    threading.Thread(target=output_guard, daemon=True).start()
    gdb.execute("run < /inputs/stdin > /work/stdout 2> /work/stderr", to_string=True)
    inferior_pid = gdb.selected_inferior().pid
    action = "entry"
    installed = {}
    while True:
        if isinstance(event, gdb.ExitedEvent):
            emit("DONE" if getattr(event, "exit_code", None) == 0 else "RUNTIME_ERROR")
            return
        if isinstance(event, gdb.SignalEvent):
            kind = "pause" if event.stop_signal == "SIGINT" else "signal"
        elif action == "entry":
            kind = "entry"
        elif isinstance(event, gdb.BreakpointEvent) and action == "continue":
            kind = "breakpoint"
        else:
            kind = "step"
        stack = Inspector().stack()
        if not stack:
            emit("RUNTIME_ERROR")
            return
        emit(kind, stack)
        action, turn, points = commands.get()
        file = location(next_frame()).symtab.fullname()
        for n in set(installed) - set(points):
            installed.pop(n).delete()
        for n in set(points) - set(installed):
            try:
                bp = gdb.Breakpoint(source=file, line=n, internal=True)
                if any(loc.source and loc.source[1] == n for loc in bp.locations):
                    installed[n] = bp
                else:
                    bp.delete()
            except gdb.error:
                continue
        command = COMMANDS[action]
        if action == "out" and len(stack) == 1:
            command = "continue"
        try:
            gdb.execute(command, to_string=True)
            # A step into a library can lack source or stop in a system header.
            for _ in range(12):
                if not isinstance(event, gdb.StopEvent) or isinstance(event, gdb.SignalEvent):
                    break
                if location(gdb.newest_frame()) or not next_frame():
                    break
                gdb.execute("finish", to_string=True)
        except KeyboardInterrupt:
            if not isinstance(event, gdb.SignalEvent):
                raise


def next_frame():
    frame = gdb.newest_frame()
    while frame and not location(frame):
        frame = frame.older()
    return frame


try:
    run()
finally:
    finished.set()
