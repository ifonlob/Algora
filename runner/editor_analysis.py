"""Analysis of one virtual document, using fixed toolchains and no project files."""

from bisect import bisect_right
import json
import os
from pathlib import Path
import re
import selectors
import subprocess
import threading
import time
import uuid


OPERATIONS = frozenset({"completion", "diagnostics", "hover", "signature", "definition", "references"})
NATIVE = {"C": ("solution.c", "c", "c17"), "CPP": ("solution.cpp", "cpp", "c++11")}
MAX_OUTPUT = 512 * 1024
MAX_RESULTS = 200
TIMEOUT = 6
JAVA_SOURCE = Path(__file__).with_name("JavaAnalysis.java").resolve()
TRIPLET = "x86_64-linux-gnu"
# clangd offers existing filenames, even when their APIs require a newer standard.
# This guard applies only to header edits; symbol proposals still come from clangd.
C17_HEADERS = frozenset("""
assert.h complex.h ctype.h errno.h fenv.h float.h inttypes.h iso646.h limits.h locale.h
math.h setjmp.h signal.h stdalign.h stdarg.h stdatomic.h stdbool.h stddef.h stdint.h
stdio.h stdlib.h stdnoreturn.h string.h tgmath.h threads.h time.h uchar.h wchar.h wctype.h
""".split())
CPP11_HEADERS = (C17_HEADERS - {"stdatomic.h", "stdnoreturn.h", "threads.h"}) | frozenset("""
algorithm array atomic bitset cassert cctype cerrno cfenv cfloat chrono cinttypes ciso646
climits clocale cmath codecvt complex condition_variable csetjmp csignal cstdalign cstdarg
cstdbool cstddef cstdint cstdio cstdlib cstring ctgmath ctime cuchar cwchar cwctype deque
exception forward_list fstream functional future initializer_list iomanip ios iosfwd iostream
istream iterator limits list locale map memory mutex new numeric ostream queue random ratio regex
scoped_allocator set sstream stack stdexcept streambuf string strstream system_error thread
tuple type_traits typeindex typeinfo unordered_map unordered_set utility valarray vector
""".split())
INCLUDE_EDIT = re.compile(r"[ \t\n]*#[ \t]*include[ \t]*<([^>\n]+)>[ \t]*\n[ \t\n]*")


def utf16(text):
    return len(text.encode("utf-16-le")) // 2


class AnalysisPipe:
    def __init__(self, process, deadline):
        self.process = process
        self.buffer = bytearray()
        os.set_blocking(process.stdin.fileno(), False)
        os.set_blocking(process.stdout.fileno(), False)
        self.reset(deadline)

    def reset(self, deadline):
        self.deadline = deadline
        self.received = len(self.buffer)

    def ready(self, stream, event):
        with selectors.DefaultSelector() as selector:
            selector.register(stream, event)
            remaining = self.deadline - time.monotonic()
            if remaining <= 0 or not selector.select(remaining):
                raise TimeoutError("Plazo agotado")

    def write(self, data):
        remaining = memoryview(data)
        while remaining:
            self.ready(self.process.stdin, selectors.EVENT_WRITE)
            try:
                remaining = remaining[os.write(self.process.stdin.fileno(), remaining):]
            except BlockingIOError:
                continue

    def read_more(self):
        self.ready(self.process.stdout, selectors.EVENT_READ)
        block = os.read(self.process.stdout.fileno(), 8192)
        if not block:
            return False
        self.received += len(block)
        if self.received > MAX_OUTPUT:
            raise ValueError("Respuesta demasiado grande")
        self.buffer.extend(block)
        return True

    def send(self, method, params, identifier=None):
        message = {"jsonrpc": "2.0", "method": method, "params": params}
        if identifier is not None:
            message["id"] = identifier
        data = json.dumps(message).encode()
        self.write(f"Content-Length: {len(data)}\r\n\r\n".encode() + data)

    def receive(self):
        while b"\r\n\r\n" not in self.buffer:
            if len(self.buffer) > 1024 or not self.read_more():
                raise ValueError("Cabecera LSP ausente")
        header, _, body = self.buffer.partition(b"\r\n\r\n")
        lengths = [line.split(b":", 1)[1] for line in header.split(b"\r\n")
                   if line.lower().startswith(b"content-length:")]
        if len(lengths) != 1 or not 0 < (size := int(lengths[0])) <= MAX_OUTPUT:
            raise ValueError("Longitud LSP inválida")
        self.buffer = body
        while len(self.buffer) < size:
            if not self.read_more():
                raise ValueError("Trama LSP incompleta")
        result = json.loads(self.buffer[:size])
        del self.buffer[:size]
        return result

    def until(self, condition):
        while True:
            message = self.receive()
            if condition(message):
                return message

    def line(self):
        while b"\n" not in self.buffer:
            if not self.read_more():
                raise ValueError("Respuesta Java incompleta")
        line, _, self.buffer = self.buffer.partition(b"\n")
        return json.loads(line)


class NativeDocument:
    def __init__(self, text, file):
        self.lines = text.split("\n")
        self.starts = [0]
        for line in self.lines[:-1]:
            self.starts.append(self.starts[-1] + utf16(line) + 1)
        self.uri = f"file:///work/{uuid.uuid4()}/{file}"

    def position(self, offset):
        line = bisect_right(self.starts, offset) - 1
        return {"line": line, "character": offset - self.starts[line]}

    def offset(self, position):
        line, column = position["line"], position["character"]
        if not (0 <= line < len(self.lines) and 0 <= column <= utf16(self.lines[line])):
            raise ValueError("Posición LSP fuera del documento")
        return self.starts[line] + column

    def range(self, span):
        start, end = self.offset(span["start"]), self.offset(span["end"])
        if start > end:
            raise ValueError("Rango LSP invertido")
        return {"from": start, "to": end}

    def edit(self, edit):
        text = edit["newText"]
        if not isinstance(text, str) or len(text) > 512:
            raise ValueError("Edición LSP fuera de los límites")
        return {**self.range(edit["range"]), "insert": text}

    def word_span(self, offset):
        """(inicio, fin, prefijo tecleado) de la palabra junto al cursor, en unidades UTF-16."""
        position = self.position(offset)
        line = self.lines[position["line"]]
        column = position["character"]
        # Columnas UTF-16 por carácter dentro de la línea.
        columns = [0]
        for char in line:
            columns.append(columns[-1] + utf16(char))
        def char_at(units):
            index = bisect_right(columns, units) - 1
            return line[index] if 0 <= index < len(line) else ""
        def is_word(char):
            return char == "_" or char.isalnum()
        start = column
        while start > 0 and is_word(char_at(start - 1)):
            start -= 1
        end = column
        while end < utf16(line) and is_word(char_at(end)):
            end += 1
        base = self.starts[position["line"]]
        start_char = columns.index(start) if start in columns else 0
        cursor_char = columns.index(column) if column in columns else start_char
        return base + start, base + end, line[start_char:cursor_char]

    def completion(self, response, headers, widen=None, typed=""):
        kinds = {2: "method", 3: "function", 4: "function", 5: "property", 6: "variable",
                 7: "class", 8: "interface", 9: "namespace", 13: "enum",
                 14: "keyword", 20: "constant", 21: "constant", 22: "type"}
        items = response.get("items", []) if isinstance(response, dict) else response or []
        found = []
        for item in items:
            if item.get("insertTextFormat") == 2 or not item.get("textEdit"):
                continue
            if item.get("kind") == 17 and item["label"].strip().rstrip(">\"") not in headers:
                continue
            try:
                edit = self.edit(item["textEdit"])
                edits = item.get("additionalTextEdits", [])
                if len(edits) > 4:
                    continue
                additional = [self.edit(extra) for extra in edits]
            except (ValueError, KeyError):
                continue
            if any(not self.is_header_insertion(extra, headers) for extra in additional):
                continue
            if widen is not None and edit["from"] < widen[1] and edit["to"] > widen[0]:
                edit = {**edit, "from": widen[0], "to": widen[1]}
            found.append({**edit, "label": item.get("filterText", item["label"].strip())[:120],
                          "type": kinds.get(item.get("kind"), "text"), "detail": item["label"].strip()[:220],
                          "info": documentation(item.get("documentation")), "additional": additional})
            if len(found) == MAX_RESULTS:
                break
        if typed:
            # Reordenar: prefijo antes que fuzzy, y funciones/métodos antes que
            # constantes (las macros PRI* de <inttypes.h> tapaban a printf).
            kind_rank = {"method": 0, "function": 0, "class": 1, "interface": 1,
                         "variable": 2, "property": 2, "enum": 3, "namespace": 4,
                         "constant": 5, "keyword": 6, "type": 1, "text": 7}
            def rank(item):
                label = item["label"]
                tier = 0 if label.lower().startswith(typed.lower()) else (1 if fuzzy_match(label, typed) else 2)
                return tier, kind_rank.get(item["type"], 7)
            found.sort(key=rank)  # estable: conserva el orden de clangd dentro de cada grupo
        return found

    @staticmethod
    def is_header_insertion(edit, headers):
        include = INCLUDE_EDIT.fullmatch(edit["insert"])
        return edit["from"] == edit["to"] and include is not None and include[1] in headers

    def diagnostics(self, items):
        found = []
        for item in items[:MAX_RESULTS]:
            try:
                span = self.range(item["range"])
            except (ValueError, KeyError):
                continue
            found.append({**span, "message": item["message"][:600],
                          "severity": "error" if item.get("severity") == 1 else "warning"})
        return found

    def locations(self, response):
        locations = [response] if isinstance(response, dict) else response or []
        found = []
        for location in locations[:MAX_RESULTS]:
            if location.get("uri") == self.uri:
                try:
                    found.append(self.range(location["range"]))
                except (ValueError, KeyError):
                    continue
        return found


def fuzzy_match(label, prefix):
    """Subsecuencia insensible a mayúsculas: `pf` casa con `printf`, `pB` con `push_back`."""
    matched = 0
    for char in label.lower():
        if matched < len(prefix) and char == prefix[matched].lower():
            matched += 1
    return matched == len(prefix)


def documentation(value):
    if isinstance(value, dict):
        value = value.get("value")
    return value[:1200] if isinstance(value, str) else ""


class EditorAnalysis:
    def __init__(self, sandbox):
        self.sandbox = sandbox
        self.slot = threading.BoundedSemaphore(1)
        self.workers = {}  # language -> [pipe, started_at, idle_timer, unit]
        clangd = os.environ.get("RETOLAB_CLANGD_HOME")
        self.clangd = Path(clangd).resolve() if clangd else None

    def command(self, unit, language):
        command = [
            "systemd-run", "--user", "--quiet", "--wait", "--pipe", "--collect",
            "--service-type=exec", "--unit=" + unit,
            "-p", "WorkingDirectory=/", "-p", "NoNewPrivileges=yes",
            "-p", "MemoryMax=512M", "-p", "MemorySwapMax=0", "-p", "TasksMax=32",
            "-p", "CPUQuota=100%", "-p", "RuntimeMaxSec=70s", "-p", "TimeoutStopSec=1s",
            "-p", "KillMode=control-group", "-p", "LimitCORE=0", "-p", "LimitFSIZE=8M",
            "/usr/bin/bwrap", "--unshare-user", "--unshare-all", "--disable-userns",
            "--assert-userns-disabled", "--cap-drop", "ALL", "--new-session", "--die-with-parent",
            "--clearenv", "--setenv", "LANG", "C.UTF-8", "--setenv", "HOME", "/work",
            "--ro-bind", str(self.sandbox.lib), f"/lib/{TRIPLET}", "--ro-bind", "/lib64", "/lib64",
            "--size", "16777216", "--tmpfs", "/tmp", "--size", "16777216", "--tmpfs", "/work",
            "--dev", "/dev", "--chdir", "/work",
        ]
        if language == "JAVA":
            command += [
                "--ro-bind", str(self.sandbox.jdk), "/jdk",
                "--ro-bind-try", str(self.sandbox.config), str(self.sandbox.config),
                "--setenv", "LD_LIBRARY_PATH", "/jdk/lib",
                "--ro-bind", str(JAVA_SOURCE), "/JavaAnalysis.java",
                "--remount-ro", "/", "--", "/jdk/bin/java", "-Xmx192m",
                "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1", "/JavaAnalysis.java",
            ]
        else:
            if self.clangd is None:
                raise ValueError("clangd no configurado")
            resources = sorted(self.clangd.glob("lib/clang/*/include"))
            if len(resources) != 1:
                raise ValueError("Recursos de clangd no reconocidos")
            command += [
                "--ro-bind", str(self.clangd / "bin/clangd"), "/tool/bin/clangd",
                "--ro-bind", str(resources[0]), "/tool/resource/include",
                "--ro-bind", "/usr/include", "/usr/include",
                "--ro-bind", f"/usr/lib/gcc/{TRIPLET}", f"/usr/lib/gcc/{TRIPLET}",
                "--remount-ro", "/", "--", "/tool/bin/clangd", "-j=1",
                "--resource-dir=/tool/resource", "--enable-config=false", "--background-index=false",
                "--clang-tidy=false", "--completion-parse=always", "--limit-results=200",
            ]
        return command

    def run(self, language, operation, code, offset):
        # Pool por lenguaje: cambiar de lenguaje ya no destruye el otro worker;
        # el semáforo del servidor serializa las consultas y cada worker expira
        # a los 60 s sin uso (30 s tras la última consulta, ver `arm_idle`).
        deadline = time.monotonic() + TIMEOUT
        entry = self.workers.get(language)
        if entry is not None and entry[2] is not None:
            entry[2].cancel()
            entry[2] = None
        try:
            if (entry is None or entry[0].process.poll() is not None
                    or time.monotonic() - entry[1] > 60):
                if entry is not None:
                    self.close(language, deadline)
                entry = self.start(language, deadline)
            else:
                entry[0].reset(deadline)
                entry[1] = time.monotonic()
            pipe = entry[0]
            if language == "JAVA":
                data = code.encode()
                pipe.write(f"{operation} {offset} {len(data)}\n".encode() + data)
                return pipe.line()
            return self.native(pipe, language, operation, code, offset)
        except (OSError, ValueError, subprocess.SubprocessError):
            self.close(language, deadline + 1)
            raise
        finally:
            current = self.workers.get(language)
            if current is not None:
                timer = threading.Timer(30, self.expire, args=(language,))
                timer.daemon = True
                current[2] = timer
                timer.start()

    def expire(self, language):
        with self.slot:
            self.close(language)

    def close(self, language=None, deadline=None):
        languages = [language] if language else list(self.workers)
        for lang in languages:
            entry = self.workers.pop(lang, None)
            if entry is None:
                continue
            pipe, _, timer, unit = entry
            if timer is not None:
                timer.cancel()
            try:
                if pipe.process.poll() is None:
                    if deadline is None:
                        deadline = time.monotonic() + 1
                    remaining = max(.01, deadline - time.monotonic())
                    try:
                        subprocess.run(["systemctl", "--user", "stop", unit],
                                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                                       timeout=min(1.5, remaining), check=False)
                    finally:
                        if pipe.process.poll() is None:
                            pipe.process.kill()
                        pipe.process.wait(timeout=max(.01, deadline - time.monotonic()))
            finally:
                pipe.process.stdin.close()
                pipe.process.stdout.close()

    def start(self, language, deadline):
        if time.monotonic() >= deadline:
            raise TimeoutError("Plazo agotado al cambiar de analizador")
        unit = f"retolab-editor-{uuid.uuid4()}.service"
        process = subprocess.Popen(self.command(unit, language), stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        pipe = AnalysisPipe(process, deadline)
        entry = [pipe, time.monotonic(), None, unit]
        self.workers[language] = entry
        self.verify_limits(unit, process, pipe.deadline)
        if language != "JAVA":
            self.initialize_native(pipe, language)
        return entry

    def verify_limits(self, unit, process, deadline):
        while process.poll() is None and time.monotonic() < deadline:
            try:
                group = self.sandbox.accounting(unit)
                if group:
                    cpu = (group / "cpu.max").read_text().split()
                    if (int((group / "memory.max").read_text()) <= 512 * 1024 * 1024
                            and int((group / "memory.swap.max").read_text()) == 0
                            and int((group / "pids.max").read_text()) <= 32
                            and int(cpu[0]) <= int(cpu[1])):
                        return
                    break
            except (OSError, ValueError, IndexError):
                pass  # La unidad puede estar siendo creada; se reintenta hasta el plazo.
            time.sleep(.025)
        raise ValueError("Límites de análisis no activos")

    @staticmethod
    def initialize_native(pipe, language):
        _, _, standard = NATIVE[language]
        pipe.send("initialize", {
            "rootUri": "file:///work", "capabilities": {"general": {"positionEncodings": ["utf-16"]}},
            "initializationOptions": {"fallbackFlags": [f"-std={standard}", "-xc++" if language == "CPP" else "-xc"]},
        }, 1)
        if "result" not in pipe.until(lambda message: message.get("id") == 1):
            raise ValueError("No se pudo iniciar clangd")
        pipe.send("initialized", {})
        # Calienta el índice de la biblioteca estándar: sin esto, las primeras
        # consultas en frío pierden símbolos de cabeceras y de `std::`.
        if language == "CPP":
            warm = "#include <vector>\n#include <algorithm>\n#include <string>\nvoid f(){ std::"
            uri = "file:///work/warmup.cpp"
        else:
            warm = "#include <stdio.h>\n#include <stdlib.h>\n#include <string.h>\nvoid f(){ pri"
            uri = "file:///work/warmup.c"
        try:
            pipe.send("textDocument/didOpen", {"textDocument": {
                "uri": uri, "languageId": "cpp" if language == "CPP" else "c", "version": 1, "text": warm}})
            pipe.until(lambda message: message.get("method") == "textDocument/publishDiagnostics"
                       and message["params"].get("uri") == uri)
            position = {"line": warm.count("\n"), "character": len(warm.rsplit("\n", 1)[-1])}
            while True:
                pipe.send("textDocument/completion", {"textDocument": {"uri": uri}, "position": position}, 99)
                response = pipe.until(lambda message: message.get("id") == 99).get("result") or {}
                if response.get("items") or time.monotonic() > pipe.deadline - 0.4:
                    break
                time.sleep(.25)
            pipe.send("textDocument/didClose", {"textDocument": {"uri": uri}})
        except (OSError, ValueError, TimeoutError):
            pass  # El calentamiento es una ayuda; la consulta real aún puede responder.

    @staticmethod
    def native(pipe, language, operation, code, offset):
        filename, language_id, _ = NATIVE[language]
        document = NativeDocument(code, filename)
        target = {"uri": document.uri}
        pipe.send("textDocument/didOpen", {"textDocument": {
            **target, "languageId": language_id, "version": 1, "text": code,
        }})
        diagnostic = pipe.until(lambda message: message.get("method") == "textDocument/publishDiagnostics"
                                and message["params"].get("uri") == document.uri)
        if operation == "diagnostics":
            pipe.send("textDocument/didClose", {"textDocument": target})
            return document.diagnostics(diagnostic["params"]["diagnostics"])
        method = {"signature": "signatureHelp"}.get(operation, operation)
        params = {"textDocument": target, "position": document.position(offset)}
        if operation == "references":
            params["context"] = {"includeDeclaration": True}
        # En frío, el índice de la biblioteca estándar puede no estar listo en la
        # primera respuesta; una segunda consulta sobre el mismo documento ya lo usa.
        headers = C17_HEADERS if language == "C" else CPP11_HEADERS
        widen = None
        for attempt in (1, 2):
            pipe.send("textDocument/" + method, params, 2)
            response = pipe.until(lambda message: message.get("id") == 2).get("result")
            items = response.get("items", []) if isinstance(response, dict) else response
            if operation != "completion" or items:
                break
            time.sleep(.3)
        if operation == "completion":
            # Fuzzy de rescate: clangd filtra por prefijo; si nada casa con lo
            # tecleado, se repite en la primera letra y se filtra por subsecuencia.
            start, end, typed = document.word_span(offset)
            labels = [i.get("filterText", i["label"].strip()) for i in (response or {}).get("items", [])] \
                if isinstance(response, dict) else []
            if len(typed) >= 2 and not any(label.lower().startswith(typed.lower()) for label in labels):
                pipe.send("textDocument/completion",
                          {"textDocument": target, "position": document.position(start + 1)}, 2)
                retry = pipe.until(lambda message: message.get("id") == 2).get("result") or {}
                kept = [i for i in retry.get("items", [])
                        if fuzzy_match(i.get("filterText", i["label"].strip()), typed)]
                def fuzzy_key(item):
                    label = item.get("filterText", item["label"].strip()).lower()
                    positions = []
                    start = 0
                    for char in typed.lower():
                        pos = label.find(char, start)
                        positions.append(pos)
                        start = pos + 1
                    span = positions[-1] - positions[0] if positions else 99
                    return span, len(label), label
                kept.sort(key=fuzzy_key)
                if kept:
                    response = {"items": kept}
                    widen = (start, end)
        pipe.send("textDocument/didClose", {"textDocument": target})
        if operation == "completion":
            return document.completion(response, headers, widen, typed)
        if operation == "signature":
            return [{"label": entry["label"][:600], "info": documentation(entry.get("documentation")),
                     "activeParameter": entry.get("activeParameter", response.get("activeParameter", 0))}
                    for entry in (response or {}).get("signatures", [])[:8]]
        if operation == "hover":
            text = documentation((response or {}).get("contents"))
            return [{"label": text}] if text else []
        return document.locations(response)
