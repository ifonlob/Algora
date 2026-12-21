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


NAVIGATION = frozenset({"definition", "declaration", "typeDefinition", "references", "documentHighlight", "documentSymbol"})
REFACTORING = frozenset({"prepareRename", "rename"})
JUDGE = frozenset({"judge"})
OPERATIONS = NAVIGATION | REFACTORING | JUDGE | {"completion", "diagnostics", "hover", "signature", "codeaction"}
NATIVE = {"C": ("solution.c", "c", "c17"), "CPP": ("solution.cpp", "cpp", "c++11")}
MAX_OUTPUT = 512 * 1024
MAX_RESULTS = 80
TIMEOUT = 6
JAVA_SOURCE = Path(__file__).with_name("JavaAnalysis.java").resolve()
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
DIAGNOSTIC_NOTE = re.compile(r"(.+):([1-9]\d{0,8}):([1-9]\d{0,8}): note: (.+)")
SIMPLE_TEMPLATE_CALL = re.compile(r"[ \t]*<[ \t]*(?:bool|char|short|int|long|float|double)[ \t]*(>)[ \t]*\(")
MISSING_NAMESPACE_MEMBER = re.compile(r"No member named '[^']+' in namespace '[^']+'")
DIAGNOSTIC_LEVELS = {1: "error", 2: "warning", 3: "info", 4: "hint"}
STD_HEADERS = {
    "vector": "vector", "string": "string", "map": "map", "set": "set",
    "unordered_map": "unordered_map", "unordered_set": "unordered_set", "list": "list",
    "deque": "deque", "algorithm": "algorithm", "sort": "algorithm", "numeric": "numeric",
    "utility": "utility", "pair": "utility", "move": "utility", "swap": "utility",
    "cout": "iostream", "cin": "iostream", "cerr": "iostream", "endl": "iostream",
    "stringstream": "sstream", "fstream": "fstream", "ifstream": "fstream", "ofstream": "fstream",
    "shared_ptr": "memory", "unique_ptr": "memory", "weak_ptr": "memory", "make_shared": "memory",
    "exception": "exception", "runtime_error": "stdexcept", "out_of_range": "stdexcept",
    "pair": "utility",
}


def utf16(text):
    return len(text.encode("utf-16-le")) // 2


C_KEYWORDS = frozenset("""
auto break case char const continue default do double else enum extern float for goto if inline
int long register restrict return short signed sizeof static struct switch typedef union unsigned
void volatile while _Alignas _Alignof _Atomic _Bool _Complex _Generic _Imaginary _Noreturn
_Static_assert _Thread_local
""".split())
CPP_KEYWORDS = C_KEYWORDS | frozenset("""
alignas alignof and and_eq asm auto bitand bitor bool catch char8_t char16_t char32_t class compl
concept consteval constexpr constinit const_cast continue co_await co_return co_yield decltype
delete dynamic_cast explicit export false friend mutable namespace new noexcept not not_eq nullptr
operator or or_eq private protected public reflexpr reinterpret_cast requires static_assert static_cast
template this thread_local throw true try typeid typename using virtual wchar_t xor xor_eq
""".split())


def valid_native_name(language, name):
    if not isinstance(name, str) or not 0 < len(name) <= 64 or not name.isidentifier():
        return False
    return name not in (C_KEYWORDS if language == "C" else CPP_KEYWORDS)


def lone_carriage_return(code):
    """CRLF is part of the analysed text; a lone CR is not a line break."""
    return any(char == "\r" and (index + 1 >= len(code) or code[index + 1] != "\n")
               for index, char in enumerate(code))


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
        self.filename = file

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

    def hover(self, response, offset, diagnostics):
        if not response or not response.get("range"):
            return []
        span = self.range(response["range"])
        if not span["from"] <= offset < span["to"]:
            return []
        contents = response.get("contents", {})
        if contents.get("kind") != "plaintext" or not isinstance(text := contents.get("value"), str):
            return []
        result = hover_symbol(text)
        if result is None:
            return []
        line = response["range"]["start"]["line"]
        if line != response["range"]["end"]["line"]:
            return []
        start, end = span["from"] - self.starts[line], span["to"] - self.starts[line]
        token = self.lines[line].encode("utf-16-le")[2 * start:2 * end].decode("utf-16-le")
        if token != result["name"]:
            return []
        for item in diagnostics:
            if item.get("code") in {"-Wimplicit-function-declaration", "ovl_ambiguous_call", "ovl_ambiguous_oper"}:
                invalid = self.range(item["range"])
                if invalid["from"] < span["to"] and span["from"] < invalid["to"]:
                    return []
        return [{**result, **span}]

    def edit(self, edit):
        text = edit["newText"]
        if not isinstance(text, str) or len(text) > 512:
            raise ValueError("Edición LSP fuera de los límites")
        return {**self.range(edit["range"]), "insert": text}

    def token_text(self, span):
        encoded = "\n".join(self.lines).encode("utf-16-le")
        return encoded[2 * span["from"]:2 * span["to"]].decode("utf-16-le")

    def workspace_edits(self, response, old_name):
        grouped = []
        if isinstance(response, dict) and set(response) == {"changes"} and isinstance(response["changes"], dict):
            grouped = list(response["changes"].items())
        elif isinstance(response, dict) and set(response) == {"documentChanges"} \
                and isinstance(response["documentChanges"], list):
            for entry in response["documentChanges"]:
                if not isinstance(entry, dict) or set(entry) != {"textDocument", "edits"}:
                    return None
                target = entry["textDocument"]
                if not isinstance(target, dict) or set(target) - {"uri", "version"} or target.get("version") not in (None, 1):
                    return None
                grouped.append((target.get("uri"), entry["edits"]))
        else:
            return None
        if len(grouped) != 1 or grouped[0][0] != self.uri or not isinstance(grouped[0][1], list):
            return None
        edits = []
        for item in grouped[0][1]:
            if not isinstance(item, dict) or set(item) != {"range", "newText"} or not isinstance(item["newText"], str):
                return None
            try:
                span = self.navigation_range(item["range"])
            except (ValueError, KeyError, TypeError):
                return None
            if span["from"] == span["to"] or self.token_text(span) != old_name:
                return None
            edits.append(span)
        edits.sort(key=lambda item: (item["from"], item["to"]))
        if not edits or len(edits) > MAX_RESULTS or len({(e["from"], e["to"]) for e in edits}) != len(edits):
            return None
        if any(next_edits["from"] < previous["to"] for previous, next_edits in zip(edits, edits[1:])):
            return None
        return edits

    @staticmethod
    def apply_utf16_edits(code, edits, name):
        encoded = code.encode("utf-16-le")
        replacement = name.encode("utf-16-le")
        pieces = []
        cursor = 0
        for edit in edits:
            pieces.append(encoded[2 * cursor:2 * edit["from"]])
            pieces.append(replacement)
            cursor = edit["to"]
        pieces.append(encoded[2 * cursor:])
        return b"".join(pieces).decode("utf-16-le")

    def completion(self, response, headers):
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
            found.append({**edit, "label": item.get("filterText", item["label"].strip())[:120],
                          "type": kinds.get(item.get("kind"), "text"), "detail": item["label"].strip()[:220],
                          "info": documentation(item.get("documentation")), "additional": additional})
            if len(found) == MAX_RESULTS:
                break
        # A cold standard-library index can put dozens of auto-imports before
        # in-scope symbols. Preserve clangd's order within each edit cost.
        return sorted(found, key=lambda proposal: bool(proposal["additional"]))

    @staticmethod
    def is_header_insertion(edit, headers):
        include = INCLUDE_EDIT.fullmatch(edit["insert"])
        return edit["from"] == edit["to"] and include is not None and include[1] in headers

    def diagnostics(self, items):
        findings, indexed_notes = [], {}
        eof = self.starts[-1] + utf16(self.lines[-1])
        for item in items[:2 * MAX_RESULTS]:
            message, severity = item.get("message"), DIAGNOSTIC_LEVELS.get(item.get("severity"))
            if not isinstance(message, str) or not message.strip() or severity is None:
                continue
            try:
                span = self.range(item["range"])
                # Reject an engine span that splits a surrogate pair.
                for point in (item["range"]["start"], item["range"]["end"]):
                    left = self.lines[point["line"]].encode("utf-16-le")[:2 * point["character"]]
                    left.decode("utf-16-le")
            except (ValueError, KeyError, TypeError):
                continue
            code = item.get("code")
            code = str(code)[:160] if isinstance(code, (str, int)) else None
            result = {**span, "message": message[:1200], "severity": severity, "source": "clangd", "code": code}
            if (severity == "error" and span["from"] == span["to"] == eof and code
                    and (code.startswith("expected") or code == "invalid_token_after_toplevel_declarator")):
                result["context"] = "incomplete"
            if severity == "info" and code is None:
                pos = item["range"]["start"]
                label = message.partition("\n\n")[0].strip().casefold()
                indexed_notes.setdefault((pos["line"] + 1, pos["character"] + 1, label), []).append(result)
            findings.append((item, result))

        recovery_positions = set()
        if self.filename.endswith(".cpp"):
            for item, result in findings:
                if (result["severity"] != "error" or result["code"] != "no_member"
                        or not MISSING_NAMESPACE_MEMBER.fullmatch(result["message"])):
                    continue
                start, end = item["range"]["start"], item["range"]["end"]
                if start["line"] != end["line"]:
                    continue
                line = self.lines[end["line"]].encode("utf-16-le")
                tail = line[2 * end["character"]:].decode("utf-16-le")
                # Without the template name, Clang can recover <int> as a
                # comparison and mistake the closing > for a cast error.
                if call := SIMPLE_TEMPLATE_CALL.match(tail):
                    recovery_positions.add(result["to"] + call.start(1))

        hidden = set()
        for item, result in findings:
            if result["severity"] == "info" and result["code"] is None:
                continue
            message = item["message"]
            primary, _, tail = message.partition("\n\n")
            legacy = [DIAGNOSTIC_NOTE.fullmatch(line) for line in tail.splitlines() if line.strip()]
            related = []
            if legacy and all(legacy):
                # clangd's default client format also emits these notes as info rows.
                # Only reuse a range when the note's coordinates and text agree.
                for note in legacy[:8]:
                    file, line, column, label = note.groups()
                    matches = indexed_notes.get((int(line), int(column), label.strip().casefold()), [])
                    entry = {"message": label[:600]}
                    if file == self.filename and matches:
                        matched = matches[0]
                        entry.update({key: matched[key] for key in ("from", "to")})
                        hidden.update(id(match) for match in matches)
                    related.append(entry)
                message = primary
            for note in (item.get("relatedInformation") or [])[:8]:
                if not isinstance(label := note.get("message"), str) or not label.strip():
                    continue
                entry = {"message": label[:600]}
                location = note.get("location", {})
                if location.get("uri") == self.uri:
                    try:
                        entry.update(self.range(location["range"]))
                    except (ValueError, KeyError, TypeError):
                        pass
                if entry not in related:
                    related.append(entry)
            result["message"] = message.removesuffix(" (fix available)").removesuffix(" (fixes available)")[:1200]
            if related:
                result["related"] = related[:8]

        found, seen, size = [], set(), 2
        for _, result in findings:
            key = (result["from"], result["to"], result["severity"], result["code"], result["message"])
            if (result["severity"] == "error" and result["code"] == "expected_lparen_after_type"
                    and result["from"] in recovery_positions and result["to"] == result["from"] + 1):
                continue
            if id(result) not in hidden and key not in seen:
                # The backend bounds the JSON body as well as clangd's pipe.
                size += len(json.dumps(result).encode()) + 2
                if size > MAX_OUTPUT:
                    break
                seen.add(key)
                found.append(result)
                if len(found) == MAX_RESULTS:
                    break
        return found

    def code_actions(self, raw_items, responses, allowed_headers):
        converted = self.diagnostics(raw_items)
        text = "\n".join(self.lines)
        eof = utf16(text)
        crlf = "\r\n" in text and "\n" not in text.replace("\r\n", "")
        unclosed = any(item["code"] == "expected" and item["from"] == item["to"] == eof
                       and "Expected '}'" in item["message"] for item in converted)
        actions, seen = [], set()
        for raw, offered in responses:
            try:
                span = self.range(raw["range"])
            except (ValueError, KeyError, TypeError):
                continue
            code = raw.get("code")
            code = str(code)[:160] if isinstance(code, (str, int)) else None
            primary = str(raw.get("message", "")).partition("\n\n")[0]
            primary = primary.removesuffix(" (fix available)").removesuffix(" (fixes available)")
            diagnostic = next((item for item in converted if item["from"] == span["from"]
                               and item["to"] == span["to"] and item["code"] == code
                               and item["message"].startswith(primary[:80])), None)
            if diagnostic is None:
                continue
            derived = self.derived_action(diagnostic, allowed_headers, text, eof, unclosed)
            if derived is not None and crlf:
                for edit in derived[1]:
                    edit["insert"] = edit["insert"].replace("\n", "\r\n")
            offered_any = False
            for position, action in enumerate(offered or []):
                parsed = self.parse_action(action, allowed_headers, crlf)
                if parsed is None:
                    continue
                # Inserting ';' at the EOF of an unclosed block cannot close it;
                # the derived '}' fix below is the one that resolves it.
                if unclosed and all(edit["insert"] == ";" and edit["from"] == eof for edit in parsed[1]):
                    continue
                offered_any = True
                title, edits = parsed
                # clangd's index may supply this fix after the fallback has
                # already offered it. Preserve the existing label for the same edit.
                if (title == "Apply fix: Include <map> for symbol std::map" and derived
                        and derived[0] == "Include <map> for std::map" and edits == derived[1]):
                    title = derived[0]
                key = (title, tuple((edit["from"], edit["to"], edit["insert"]) for edit in edits))
                if key in seen:
                    continue
                seen.add(key)
                actions.append({"title": title, "preferred": bool(action.get("isPreferred")) or position == 0,
                                "diagnostic": diagnostic, "edits": edits})
                if len(actions) >= MAX_RESULTS:
                    return actions
            if not offered_any and derived is not None:
                title, edits = derived
                key = (title, tuple((edit["from"], edit["to"], edit["insert"]) for edit in edits))
                if key not in seen:
                    seen.add(key)
                    actions.append({"title": title, "preferred": True,
                                    "diagnostic": diagnostic, "edits": edits})
        return actions

    def derived_action(self, diagnostic, allowed_headers, text, eof, unclosed):
        """Conservative fixes derived from the diagnostic itself."""
        code = diagnostic["code"] or ""
        if diagnostic["severity"] == "error" and code.startswith("expected_semi"):
            if diagnostic["from"] == eof and unclosed:
                return None
            return "Insertar ';'", [{"from": diagnostic["from"], "to": diagnostic["from"], "insert": ";"}]
        if code == "unused-includes":
            suffix = text.encode("utf-16-le")[2 * diagnostic["to"]:].decode("utf-16-le")
            end = diagnostic["to"] + (2 if suffix.startswith("\r\n") else int(suffix.startswith("\n")))
            return "Eliminar la cabecera sin usar", [{"from": diagnostic["from"], "to": end, "insert": ""}]
        if code == "expected" and diagnostic["from"] == diagnostic["to"]:
            if diagnostic["from"] == eof:
                for token in ("}", ")", "]"):
                    if f"Expected '{token}'" in diagnostic["message"]:
                        return f"Insertar '{token}' al final", [
                            {"from": diagnostic["from"], "to": diagnostic["to"], "insert": token}]
        if code == "undeclared_var_use" and self.filename.endswith(".cpp"):
            encoded = text.encode("utf-16-le")
            if encoded[2 * diagnostic["from"]:2 * diagnostic["to"]].decode("utf-16-le") == "std":
                match = re.match(r"::([A-Za-z_]\w*)", encoded[2 * diagnostic["to"]:].decode("utf-16-le"))
                if match and (header := STD_HEADERS.get(match.group(1))) and header in allowed_headers:
                    if f"#include <{header}>" not in text:
                        return (f"Include <{header}> for std::{match.group(1)}",
                                [{"from": 0, "to": 0, "insert": f"#include <{header}>\n"}])
        return None

    def parse_action(self, action, allowed_headers, crlf):
        if not isinstance(action, dict):
            return None
        title = action.get("title")
        if (not isinstance(title, str) or not title.strip() or action.get("disabled")
                or action.get("kind") not in (None, "quickfix")):
            return None
        edit = action.get("edit")
        if isinstance(edit, dict) and action.get("command") is not None:
            return None
        if not isinstance(edit, dict):
            arguments = action.get("arguments")
            if (action.get("command") == "clangd.applyFix" and isinstance(arguments, list)
                    and len(arguments) == 1 and isinstance(arguments[0], dict)):
                edit = arguments[0]
            else:
                return None
        grouped = []
        if set(edit) == {"changes"} and isinstance(edit["changes"], dict):
            grouped = list(edit["changes"].items())
        elif set(edit) == {"documentChanges"} and isinstance(edit["documentChanges"], list):
            for entry in edit["documentChanges"]:
                if not isinstance(entry, dict) or set(entry) != {"textDocument", "edits"}:
                    return None
                target = entry["textDocument"]
                if not isinstance(target, dict) or target.get("version") not in (None, 1):
                    return None
                grouped.append((target.get("uri"), entry["edits"]))
        edits = []
        for uri, items in grouped:
            if uri != self.uri or not isinstance(items, list):
                return None
            for item in items:
                text = item.get("newText") if isinstance(item, dict) else None
                if not isinstance(text, str) or len(text) > 512 or "\0" in text or lone_carriage_return(text):
                    return None
                if re.search(r"(?m)^[ \t]*#[ \t]*include\b", text):
                    include = INCLUDE_EDIT.fullmatch(text.replace("\r\n", "\n"))
                    if not include or include[1] not in allowed_headers:
                        return None
                try:
                    span = self.range(item["range"])
                    for point in (item["range"]["start"], item["range"]["end"]):
                        line = self.lines[point["line"]].removesuffix("\r").encode("utf-16-le")
                        end = 2 * point["character"]
                        if end > len(line):
                            return None
                        line[:end].decode("utf-16-le")
                except (ValueError, KeyError, TypeError, UnicodeDecodeError):
                    return None
                text = text.replace("\r\n", "\n")
                edits.append({**span, "insert": text.replace("\n", "\r\n") if crlf else text})
        if not edits or len(edits) > 8:
            return None
        edits.sort(key=lambda item: item["from"])
        for previous, current in zip(edits, edits[1:]):
            if current["from"] < previous["to"] or current["from"] == previous["from"]:
                return None
        return title.strip()[:200], edits

    def navigation_range(self, span):
        for key in ("start", "end"):
            point = span[key]
            line, column = point["line"], point["character"]
            if type(line) is not int or type(column) is not int or not 0 <= line < len(self.lines):
                raise ValueError("Posición de navegación inválida")
            text = self.lines[line].removesuffix("\r").encode("utf-16-le")
            if not 0 <= column * 2 <= len(text):
                raise ValueError("Columna de navegación inválida")
            text[:column * 2].decode("utf-16-le")
        return self.range(span)

    def unresolved_navigation_ranges(self, diagnostics):
        for item in diagnostics:
            code = item.get("code", "")
            if isinstance(code, str) and (code.startswith(("ovl_ambiguous", "ovl_no_", "undeclared_"))
                                          or code == "-Wimplicit-function-declaration"):
                yield self.navigation_range(item["range"])

    def navigation(self, operation, response, invalid):
        if operation == "documentSymbol":
            return self.symbols(response)
        locations = [response] if isinstance(response, dict) else response if isinstance(response, list) else []
        found = {}
        for location in locations:
            try:
                if operation == "documentHighlight":
                    span = location["range"]
                elif location.get("targetUri") == self.uri:
                    span = location["targetSelectionRange"]
                elif location.get("uri") == self.uri:
                    span = location["range"]
                else:
                    continue
                area = self.navigation_range(span)
                start, end = area["from"], area["to"]
                if start == end or any(item["from"] < end and start < item["to"] for item in invalid):
                    continue
                if operation == "documentHighlight":
                    area["kind"] = {2: "read", 3: "write"}.get(location.get("kind"), "text")
                found[start, end] = area
            except (ValueError, KeyError, TypeError, AttributeError):
                continue
        # A partial reference set silently misrepresents what was found.
        return [found[key] for key in sorted(found)] if len(found) <= MAX_RESULTS else []

    def symbols(self, response):
        found = []
        pending = [(item, None) for item in reversed(response)] if isinstance(response, list) else []
        while pending and len(found) < MAX_RESULTS:
            try:
                item, parent = pending.pop()
                area = self.navigation_range(item["range"])
                name = item["name"]
                selection = self.navigation_range(item["selectionRange"])
                if (not isinstance(name, str) or not 0 < len(name) <= 240
                        or not area["from"] <= selection["from"] < selection["to"] <= area["to"]):
                    continue
                symbol = {**selection, "start": area["from"], "end": area["to"],
                          "name": name, "kind": item["kind"]}
                if parent is not None:
                    symbol["parent"] = parent
                found.append(symbol)
                if isinstance(item.get("children"), list):
                    pending.extend((child, selection["from"]) for child in reversed(item["children"]))
            except (ValueError, KeyError, TypeError):
                continue
        return found


def documentation(value):
    if isinstance(value, dict):
        value = value.get("value")
    return value[:1200] if isinstance(value, str) else ""


HOVER_KINDS = frozenset({
    "namespace", "namespace-alias", "class", "struct", "union", "enum", "enumerator", "type-alias",
    "type-parameter", "template-type-parameter", "template-template-parameter", "non-type-template-parameter",
    "function", "constructor", "destructor", "instance-method", "static-method", "conversion-function",
    "variable", "field", "parameter", "param", "macro", "template-type-param",
})


def hover_symbol(text):
    """Decode clangd 20's plaintext format without changing LSP negotiation."""
    header, separator, body = text.partition("\n\n")
    title, _, provided = header.partition("\n")
    kind, _, name = title.partition(" ")
    if not separator or kind not in HOVER_KINDS or not name:
        return None
    if kind == "macro":
        body = body.partition("\n\n// Expands to\n")[0]
    metadata, separator, declaration = body.rpartition("\n\n")
    declaration = declaration.strip()
    if not declaration:
        return None
    result = {"name": name, "kind": "parameter" if kind == "param" else kind, "engine": "clangd"}
    if provided.startswith("provided by "):
        result["origin"] = provided.removeprefix("provided by ")[:240]
    owner, newline, remaining = declaration.partition("\n")
    if newline and owner.startswith("// In "):
        result["scope"] = owner.removeprefix("// In ")[:240]
        declaration = remaining
    result["declaration"] = declaration[:1600]
    if not separator and kind == "type-alias" and name in {"auto", "decltype"}:
        result["type"] = declaration[:600]
    lines = iter(metadata.splitlines())
    docs = []
    for line in lines:
        if line.startswith("→ "):
            result["returnType"] = line[2:][:600]
        elif line.startswith("Type: "):
            result["type"] = line[6:][:600]
        elif line.startswith("Value = "):
            result["value"] = line[8:][:600]
        elif line == "Parameters:":
            line = next(lines, "")
            while line.startswith("- "):
                line = next(lines, "")
            if line:
                docs.append(line)
                docs.extend(lines)
            break
        elif line and not line.startswith(("Size: ", "Alignment: ", "Offset: ")):
            docs.append(line)
            docs.extend(lines)
            break
    if docs:
        result["documentation"] = "\n".join(docs).strip()[:2400]
    return result


def signature_spans(label, items):
    spans = [item.get("label") for item in items]
    if not spans or not all(isinstance(span, str) for span in spans):
        return spans
    # Keep the existing LSP negotiation used for completion. In that mode
    # clangd supplies each exact parameter label instead of its offsets.
    # Verify the whole argument list, rather than searching for loose
    # substrings (which can also occur in names, return types or defaults).
    joined = ", ".join(spans)
    declaration, delimiter, _ = label.rpartition(") -> ")
    declaration = declaration + ")" if delimiter else label
    if not declaration.endswith((f"({joined})", "{" + joined + "}")):
        return spans  # Unverifiable labels fail the span validation below.
    argument_start = len(declaration) - len(joined) - 1
    offset = utf16(declaration[:argument_start])
    ranges = []
    for text in spans:
        end = offset + utf16(text)
        ranges.append([offset, end])
        offset = end + 2
    return ranges


def signature_help(response, implicit_names=()):
    response = response or {}
    entries = response.get("signatures", [])
    selected = response.get("activeSignature", 0)
    if type(selected) is not int or not 0 <= selected < len(entries):
        selected = 0
    result = {"signatures": []}
    # Keep clangd's active overload even when the response has to be capped.
    indices = list(range(min(12, len(entries))))
    if indices and selected > indices[-1]:
        indices[-1] = selected
    for index in indices:
        entry = entries[index]
        label = entry.get("label")
        if not isinstance(label, str) or not 0 < utf16(label) <= 900:
            continue
        prefix = re.match(r"^(operator\(\)|operator\[\]|[~\w]+)\(", label)
        name = prefix[1] if prefix else None
        if name in implicit_names and not entry.get("parameters"):
            continue
        encoded = label.encode("utf-16-le")
        parameters = []
        end = 0
        items = entry.get("parameters", [])
        for item, span in zip(items, signature_spans(label, items), strict=True):
            if not (isinstance(span, list) and len(span) == 2 and
                    all(type(pos) is int for pos in span) and end <= span[0] < span[1] <= len(encoded) // 2):
                break
            start, end = span
            try:
                declaration = encoded[2 * start:2 * end].decode("utf-16-le")
            except UnicodeDecodeError:
                break
            parameters.append({"from": start, "to": end, "variadic": declaration == "...",
                               "documentation": documentation(item.get("documentation"))})
        else:
            signature = {"label": label, "documentation": documentation(entry.get("documentation")),
                         "parameters": parameters}
            if name:
                signature["name"] = name
            _, delimiter, returns = label.rpartition(") -> ")
            if delimiter and returns:
                signature["returnType"] = returns
            active = entry.get("activeParameter", response.get("activeParameter"))
            if type(active) is int and active >= 0 and parameters:
                if active < len(parameters) or parameters[-1]["variadic"]:
                    signature["activeParameter"] = min(active, len(parameters) - 1)
            if index == selected or "activeSignature" not in result:
                result["activeSignature"] = len(result["signatures"])
                result["activeParameter"] = signature.get("activeParameter")
            result["signatures"].append(signature)
    return result


class EditorAnalysis:
    def __init__(self, sandbox):
        self.sandbox = sandbox
        self.slot = threading.BoundedSemaphore(1)
        self.worker = None
        self.idle = None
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
            *self.sandbox.runtime_mounts,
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
                "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
                "-XX:TieredStopAtLevel=1", "-XX:CICompilerCount=1", "/JavaAnalysis.java",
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
                "--ro-bind", f"/usr/lib/gcc/{self.sandbox.triplet}", f"/usr/lib/gcc/{self.sandbox.triplet}",
                "--remount-ro", "/", "--", "/tool/bin/clangd", "-j=1",
                "--resource-dir=/tool/resource", "--enable-config=false", "--background-index=false",
                "--clang-tidy=false", "--completion-parse=always", "--limit-results=80",
            ]
        return command

    def run(self, language, operation, code, offset, name=None):
        deadline = time.monotonic() + TIMEOUT
        # Clangd retains symbols from closed documents in its dynamic index.
        # A navigation worker may therefore see only one source snapshot.
        snapshot = code if language in NATIVE and operation in NAVIGATION | REFACTORING | JUDGE else None
        if self.idle is not None:
            self.idle.cancel()
        try:
            if (self.worker is None or self.worker[0] != language or self.worker[2].process.poll() is not None
                    or time.monotonic() - self.worker[3] > 60 or self.worker[4] != snapshot):
                self.close(deadline)
                self.start(language, deadline, snapshot)
            else:
                self.worker[2].reset(deadline)
            pipe = self.worker[2]
            if language == "JAVA":
                data = code.encode()
                header = f"{operation} {offset} {len(data)}\n" if operation != "rename" else \
                    f"{operation} {offset} {len(data)} {name.encode().hex() if name else ''}\n"
                pipe.write(header.encode() + data)
                return pipe.line()
            result = self.native(pipe, language, operation, code, offset, name)
            if operation == "rename":
                # The fixed-point check may open a candidate with the same USRs.
                # didClose does not remove its symbols from clangd's dynamic index.
                self.close(deadline)
            return result
        except (OSError, ValueError, subprocess.SubprocessError):
            self.close(deadline + 1)
            raise
        finally:
            if self.worker is not None:
                self.idle = threading.Timer(10, self.expire)
                self.idle.daemon = True
                self.idle.start()

    def expire(self):
        with self.slot:
            if self.idle is threading.current_thread():
                self.close()

    def close(self, deadline=None):
        if self.idle is not None:
            self.idle.cancel()
            self.idle = None
        if self.worker is not None:
            _, unit, pipe, _, _ = self.worker
            self.worker = None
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

    def start(self, language, deadline, snapshot):
        if time.monotonic() >= deadline:
            raise TimeoutError("Plazo agotado al cambiar de analizador")
        unit = f"retolab-editor-{uuid.uuid4()}.service"
        process = subprocess.Popen(self.command(unit, language), stdin=subprocess.PIPE,
                                   stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        pipe = AnalysisPipe(process, deadline)
        self.worker = language, unit, pipe, time.monotonic(), snapshot
        self.verify_limits(unit, process, pipe.deadline)
        if language != "JAVA":
            pipe.navigation_document = None
            self.initialize_native(pipe, language, warmup=snapshot is None)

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
    def initialize_native(pipe, language, warmup=True):
        _, _, standard = NATIVE[language]
        pipe.send("initialize", {
            "rootUri": "file:///work", "capabilities": {
                "general": {"positionEncodings": ["utf-16"]},
                "textDocument": {"documentSymbol": {"hierarchicalDocumentSymbolSupport": True}},
            },
            "initializationOptions": {"fallbackFlags": [f"-std={standard}", "-xc++" if language == "CPP" else "-xc"]},
        }, 1)
        if "result" not in pipe.until(lambda message: message.get("id") == 1):
            raise ValueError("No se pudo iniciar clangd")
        pipe.send("initialized", {})
        if not warmup:
            return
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
    def native(pipe, language, operation, code, offset, name=None):
        filename, language_id, _ = NATIVE[language]
        navigation = operation in NAVIGATION | REFACTORING | JUDGE
        if navigation and pipe.navigation_document is not None:
            document, diagnostic = pipe.navigation_document
        else:
            document = NativeDocument(code, filename)
            pipe.send("textDocument/didOpen", {"textDocument": {
                "uri": document.uri, "languageId": language_id, "version": 1, "text": code,
            }})
            diagnostic = pipe.until(lambda message: message.get("method") == "textDocument/publishDiagnostics"
                                    and message["params"].get("uri") == document.uri)
            if navigation:
                pipe.navigation_document = document, diagnostic
        target = {"uri": document.uri}
        if operation == "diagnostics":
            pipe.send("textDocument/didClose", {"textDocument": target})
            return document.diagnostics(diagnostic["params"]["diagnostics"])
        if operation == "codeaction":
            raw_items = diagnostic["params"]["diagnostics"]
            responses = []
            for index, raw in enumerate(raw_items[:12]):
                if raw.get("severity") in (3, 4) and not isinstance(raw.get("code"), (str, int)):
                    continue
                pipe.send("textDocument/codeAction", {
                    "textDocument": target, "range": raw["range"],
                    "context": {"diagnostics": [raw], "only": ["quickfix"]},
                }, 2)
                offered = pipe.until(lambda message: message.get("id") == 2).get("result")
                responses.append((raw, offered if isinstance(offered, list) else []))
            pipe.send("textDocument/didClose", {"textDocument": target})
            allowed = C17_HEADERS if language == "C" else CPP11_HEADERS
            return document.code_actions(raw_items, responses, allowed)
        if operation == "judge":
            return EditorAnalysis.judge_findings(pipe, language, document,
                                                  diagnostic["params"]["diagnostics"])
        if operation in REFACTORING:
            result = EditorAnalysis.refactoring(pipe, language, document, diagnostic["params"]["diagnostics"],
                                                offset, name if operation == "rename" else None)
            if operation == "prepareRename":
                if result is None:
                    return []
                return result[0] if isinstance(result, tuple) else result
            if isinstance(result, tuple):
                result = result[0]
            if not isinstance(result, dict) or "edits" not in result:
                reason = result.get("reason") if isinstance(result, dict) else None
                return {"name": name, "edits": [], "reason": reason or "El símbolo no admite renombrado seguro."}
            return result
        method = {"signature": "signatureHelp"}.get(operation, operation)
        invalid = []
        if navigation and operation != "documentSymbol":
            invalid = list(document.unresolved_navigation_ranges(diagnostic["params"]["diagnostics"]))
            if any(item["from"] <= offset < item["to"] for item in invalid):
                return []
        params = {"textDocument": target}
        if operation != "documentSymbol":
            params["position"] = document.position(offset)
        if operation == "references":
            params["context"] = {"includeDeclaration": True}
        # En frío, el índice de la biblioteca estándar puede no estar listo en la
        # primera respuesta; una segunda consulta sobre el mismo documento ya lo usa.
        for attempt in (1, 2):
            pipe.send("textDocument/" + method, params, 2)
            response = pipe.until(lambda message: message.get("id") == 2).get("result")
            items = response.get("items", []) if isinstance(response, dict) else response
            if operation != "completion" or items:
                break
            time.sleep(.3)
        if not navigation:
            pipe.send("textDocument/didClose", {"textDocument": target})
        if operation == "completion":
            return document.completion(response, C17_HEADERS if language == "C" else CPP11_HEADERS)
        if operation == "signature":
            implicit_names = set()
            if language == "C":
                for item in diagnostic["params"]["diagnostics"]:
                    if item.get("code") != "-Wimplicit-function-declaration":
                        continue
                    span = item["range"]
                    line = span["start"]["line"]
                    start, end = span["start"]["character"], span["end"]["character"]
                    if line == span["end"]["line"] and document.starts[line] + end <= offset:
                        text = document.lines[line].encode("utf-16-le")
                        implicit_names.add(text[2 * start:2 * end].decode("utf-16-le"))
            return signature_help(response, implicit_names)
        if operation == "hover":
            return document.hover(response, offset, diagnostic["params"]["diagnostics"])
        locations = document.navigation(operation, response, invalid)
        if language == "CPP" and locations and operation in {
                "definition", "declaration", "references", "documentHighlight"}:
            constructor = EditorAnalysis.constructor_target(pipe, document, locations, offset, invalid)
            if constructor is not None:
                # On a declaration clangd toggles to the out-of-line body.
                if operation == "declaration":
                    return [{"from": constructor["from"], "to": constructor["to"]}]
                # Ask clangd at the resolved overload, not at the type spelling.
                params["position"] = document.position(constructor["from"])
                pipe.send("textDocument/" + method, params, 5)
                result = pipe.until(lambda message: message.get("id") == 5).get("result")
                return document.navigation(operation, result, invalid)
        if operation == "typeDefinition" and len(locations) == 1 and locations[0]["from"] != offset:
            # A second semantic lookup can resolve a typedef to its underlying
            # named type. Keep the alias when that lookup has no local target.
            params["position"] = document.position(locations[0]["from"])
            pipe.send("textDocument/typeDefinition", params, 3)
            underlying = pipe.until(lambda message: message.get("id") == 3).get("result")
            resolved = document.navigation(operation, underlying, invalid)
            if len(resolved) == 1:
                return resolved
        return locations

    @staticmethod
    def judge_tokens(code):
        tokens = []
        state = "code"
        index = 0
        units = 0
        while index < len(code):
            char = code[index]
            width = 2 if ord(char) > 0xFFFF else 1
            nxt = code[index + 1] if index + 1 < len(code) else ""
            if state == "code":
                if char == "/" and nxt == "/":
                    state = "line"; index += 2; units += 2; continue
                if char == "/" and nxt == "*":
                    state = "block"; index += 2; units += 2; continue
                if char == '"': state = "string"
                elif char == "'": state = "char"
                elif char == "_" or char.isalpha():
                    end = index + 1
                    end_units = units + width
                    while end < len(code) and (code[end] == "_" or code[end].isalnum()):
                        end_units += 2 if ord(code[end]) > 0xFFFF else 1
                        end += 1
                    tokens.append({"text": code[index:end], "from": units, "to": end_units, "_index": index})
                    units = end_units; index = end; continue
            elif state == "line":
                if char == "\n": state = "code"
            elif state == "block":
                if char == "*" and nxt == "/":
                    state = "code"; index += 2; units += 2; continue
            elif char == "\\":
                index += 1; units += width
                if index < len(code):
                    units += 2 if ord(code[index]) > 0xFFFF else 1
                    index += 1
                continue
            elif (state == "string" and char == '"') or (state == "char" and char == "'"):
                state = "code"
            index += 1; units += width
        return tokens

    @staticmethod
    def judge_findings(pipe, language, document, diagnostics):
        if any(item.get("severity") == 1 for item in diagnostics):
            return []
        code = "\n".join(document.lines)
        tokens = EditorAnalysis.judge_tokens(code)
        invalid = list(document.unresolved_navigation_ranges(diagnostics))
        target = {"uri": document.uri}
        findings = {}

        def semantic(token):
            if any(item["from"] <= token["from"] < item["to"] for item in invalid):
                return None, False
            pipe.send("textDocument/hover", {"textDocument": target,
                                             "position": document.position(token["from"])}, 41)
            response = pipe.until(lambda message: message.get("id") == 41).get("result")
            hovered = document.hover(response, token["from"], diagnostics)
            pipe.send("textDocument/definition", {"textDocument": target,
                                                  "position": document.position(token["from"])}, 42)
            definition = pipe.until(lambda message: message.get("id") == 42).get("result")
            local = bool(document.navigation("definition", definition, invalid))
            return (hovered[0] if hovered else None), local

        def add(token, rule, severity, category, url, message):
            findings.setdefault((token["from"], token["to"], rule), {
                "from": token["from"], "to": token["to"], "severity": severity, "source": "aceptaelreto",
                "profile": "aceptaelreto-public-v1", "rule": rule, "category": category,
                "url": url, "message": message})

        faq = "https://aceptaelreto.com/doc/faq.php#restricciones"
        # Punto de entrada.
        valid_main = False
        invalid_mains = []
        for token in tokens:
            if token["text"] != "main":
                continue
            hovered, _local = semantic(token)
            if not hovered or hovered.get("name") != "main" or hovered.get("kind") != "function":
                continue
            if hovered.get("returnType") == "int" and not hovered.get("scope"):
                valid_main = True
            else:
                invalid_mains.append(token)
        if not valid_main:
            entry_url = "https://aceptaelreto.com/doc/verdicts.php#CE"
            entry_message = "El punto de entrada debe ser int main() global en una aplicación de consola."
            if invalid_mains:
                for token in invalid_mains:
                    add(token, "JUDGE-C-ENTRY", "error", "incompatible", entry_url, entry_message)
            elif tokens:
                add(tokens[0], "JUDGE-C-ENTRY", "error", "incompatible", entry_url, entry_message)
        process = {"system", "popen", "fork", "vfork", "execl", "execle", "execlp", "execv", "execve", "posix_spawn"}
        file_functions = {"fopen", "freopen", "creat", "unlink"}
        network = {"socket", "bind", "listen", "accept", "connect", "send", "recv", "sendto", "recvfrom",
                   "getaddrinfo", "gethostbyname"}
        candidates = process | file_functions | network | {
            "fflush", "sync", "endl", "remove", "rename", "open", "ofstream", "ifstream", "fstream"}
        for position, token in enumerate(tokens):
            name = token["text"]
            if name not in candidates:
                continue
            hovered, local = semantic(token)
            if not hovered or local or hovered.get("name") != name:
                continue
            if name == "fflush" and hovered.get("kind") == "function":
                following = tokens[position + 1] if position + 1 < len(tokens) else None
                between = code[token["_index"] + len(name):following["_index"]] if following else ""
                if following and following["text"] == "stdin" and "(" in between and ";" not in between:
                    argument, _ = semantic(following)
                    if argument and argument.get("name") == "stdin":
                        add(token, "JUDGE-C-FFLUSH-STDIN", "error", "incompatible", faq,
                            "fflush(stdin) está prohibido por el juez (veredicto RF).")
            elif name == "sync" and language == "CPP":
                previous = tokens[position - 1] if position else None
                origin_ok = hovered.get("origin") == "<iostream>" or "basic_istream" in (hovered.get("scope") or "")
                if previous and previous["text"] == "cin" and origin_ok and "sync()" in (hovered.get("declaration") or ""):
                    receiver, receiver_local = semantic(previous)
                    if receiver and receiver.get("name") == "cin" and not receiver_local:
                        add(token, "JUDGE-CPP-CIN-SYNC", "error", "incompatible", faq,
                            "cin.sync() está prohibido por el juez (veredicto RF).")
            elif name == "endl" and language == "CPP" and hovered.get("kind") == "function":
                add(token, "JUDGE-CPP-ENDL", "warning", "recommendation",
                    "https://aceptaelreto.com/doc/firstproblem.php",
                    "Evita endl: vacía la salida en cada línea y puede provocar TLE; usa '\\n'.")
            elif name in {"remove", "rename"} and hovered.get("kind") == "function" \
                    and hovered.get("origin") in {"<stdio.h>", "<cstdio>"}:
                add(token, "JUDGE-C-FILE", "error", "incompatible", faq,
                    "El acceso a ficheros está prohibido por el juez; usa la entrada y salida estándar.")
            elif name == "open" and (hovered.get("kind") == "function" or "filebuf" in (hovered.get("scope") or "")
                                     or hovered.get("origin") == "<fstream>"):
                add(token, "JUDGE-C-FILE", "error", "incompatible", faq,
                    "El acceso a ficheros está prohibido por el juez; usa la entrada y salida estándar.")
            elif name in {"ofstream", "ifstream", "fstream"} and hovered.get("kind") in {"type-alias", "class", "struct"}:
                add(token, "JUDGE-C-FILE", "error", "incompatible", faq,
                    "Los flujos de fichero (ficheros) están prohibidos por el juez; usa la entrada y salida estándar.")
            elif name in process and hovered.get("kind") == "function":
                add(token, "JUDGE-C-PROCESS", "error", "incompatible", faq,
                    "Ejecutar otros procesos está prohibido por el juez.")
            elif name in file_functions and hovered.get("kind") == "function":
                add(token, "JUDGE-C-FILE", "error", "incompatible", faq,
                    "El acceso a ficheros está prohibido por el juez; usa la entrada y salida estándar.")
            elif name in network and hovered.get("kind") == "function":
                add(token, "JUDGE-C-NETWORK", "error", "incompatible", faq,
                    "El acceso a la red está prohibido por el juez.")
        if len(findings) > MAX_RESULTS:
            return []
        return [findings[key] for key in sorted(findings)]

    @staticmethod
    def rename_kind(hover_kind):
        return {
            "variable": "variable", "field": "field", "parameter": "parameter",
            "function": "function", "instance-method": "method", "static-method": "method",
            "class": "class", "struct": "class", "union": "class", "enum": "class",
            "type-alias": "class", "type-parameter": "typeParameter",
            "template-type-parameter": "typeParameter", "template-type-param": "typeParameter",
            "enumerator": "enumConstant",
            "constructor": "constructor", "macro": "macro", "namespace": "namespace",
        }.get(hover_kind)

    @staticmethod
    def refactoring(pipe, language, document, diagnostics, offset, new_name):
        invalid = list(document.unresolved_navigation_ranges(diagnostics))
        if any(item["from"] <= offset < item["to"] for item in invalid):
            return None
        if any(item.get("severity") == 1 for item in diagnostics):
            return None
        target = {"uri": document.uri}
        pipe.send("textDocument/prepareRename", {"textDocument": target,
                                                 "position": document.position(offset)}, 31)
        response = pipe.until(lambda message: message.get("id") == 31).get("result")
        span_data = response.get("range") if isinstance(response, dict) and "range" in response else response
        if not isinstance(span_data, dict) or not {"start", "end"} <= set(span_data):
            return None
        try:
            span = document.navigation_range(span_data)
        except (ValueError, KeyError, TypeError):
            return None
        if span["from"] == span["to"] or not span["from"] <= offset <= span["to"]:
            return None
        old_name = document.token_text(span)
        if isinstance(response, dict) and response.get("placeholder") not in (None, old_name):
            return None
        if not re.fullmatch(r"[^\W\d_][\w]*|_[\w]*", old_name, re.UNICODE):
            return None

        def hover_at(position_offset):
            pipe.send("textDocument/hover", {"textDocument": target,
                                             "position": document.position(position_offset)}, 32)
            hover = pipe.until(lambda message: message.get("id") == 32).get("result")
            found = document.hover(hover, position_offset, diagnostics)
            return found[0] if found else None

        pipe.send("textDocument/definition", {"textDocument": target,
                                              "position": document.position(span["from"])}, 33)
        definition = pipe.until(lambda message: message.get("id") == 33).get("result")
        destinations = document.navigation("definition", definition, invalid)
        if not destinations:
            pipe.send("textDocument/declaration", {"textDocument": target,
                                                   "position": document.position(span["from"])}, 37)
            declaration = pipe.until(lambda message: message.get("id") == 37).get("result")
            destinations = document.navigation("declaration", declaration, invalid)
        hover = hover_at(span["from"])
        if hover is None and destinations:
            hover = hover_at(destinations[0]["from"])
        if hover is None:
            pipe.send("textDocument/references", {"textDocument": target,
                                                  "position": document.position(span["from"]),
                                                  "context": {"includeDeclaration": True}}, 36)
            references = pipe.until(lambda message: message.get("id") == 36).get("result")
            for reference in document.navigation("references", references, invalid)[:12]:
                hover = hover_at(reference["from"])
                if hover is not None:
                    break
        kind = EditorAnalysis.rename_kind(hover.get("kind") if hover else None)
        if hover is not None and hover.get("name") != old_name:
            return None
        reason = None
        if not destinations:
            reason = "El símbolo está declarado fuera de este documento."
        elif kind is None:
            return None
        elif kind == "constructor":
            reason = "Renombra la clase para cambiar sus constructores."
        elif kind in {"macro", "namespace"}:
            reason = "Este símbolo no admite un renombrado seguro."
        public = {"name": old_name, "from": span["from"], "to": span["to"], "kind": kind,
                  "editable": reason is None}
        if reason is not None:
            public["reason"] = reason
            return (public, span, kind, old_name) if new_name is None else public
        if new_name is None:
            return (public, span, kind, old_name)
        if not valid_native_name(language, new_name):
            return {"name": new_name, "edits": [], "reason": "El nombre no es un identificador válido."}
        if new_name == old_name:
            return {"name": new_name, "edits": [], "reason": "El nuevo nombre coincide con el actual."}
        pipe.send("textDocument/rename", {"textDocument": target,
                                          "position": document.position(span["from"]),
                                          "newName": new_name}, 34)
        rename_result = pipe.until(lambda message: message.get("id") == 34).get("result")
        edits = document.workspace_edits(rename_result, old_name)
        if edits is None:
            return {"name": new_name, "edits": [], "reason": "No se pueden acreditar todas las referencias."}
        candidate = document.apply_utf16_edits("\n".join(document.lines), edits, new_name)
        if not EditorAnalysis.candidate_is_fixed_point(pipe, language, document, candidate, edits, new_name):
            return {"name": new_name, "edits": [], "reason": "El nuevo nombre introduce una colisión o captura."}
        return {"name": new_name,
                "edits": [{**edit, "insert": new_name} for edit in edits]}

    @staticmethod
    def candidate_is_fixed_point(pipe, language, document, candidate, edits, new_name):
        filename, language_id, _ = NATIVE[language]
        candidate_document = NativeDocument(candidate, filename)
        pipe.send("textDocument/didOpen", {"textDocument": {
            "uri": candidate_document.uri, "languageId": language_id, "version": 1, "text": candidate}})
        opened = True
        try:
            message = pipe.until(lambda item: item.get("method") == "textDocument/publishDiagnostics"
                                 and item["params"].get("uri") == candidate_document.uri)
            if any(item.get("severity") == 1 for item in message["params"].get("diagnostics", [])):
                return False
            expected = []
            shift = 0
            for edit in edits:
                start = edit["from"] + shift
                expected.append({"from": start, "to": start + utf16(new_name)})
                shift += utf16(new_name) - (edit["to"] - edit["from"])
            sentinel = "__algora_candidate_0"
            while sentinel in candidate:
                sentinel += "_"
            pipe.send("textDocument/rename", {
                "textDocument": {"uri": candidate_document.uri},
                "position": candidate_document.position(expected[0]["from"]),
                "newName": sentinel}, 35)
            result = pipe.until(lambda item: item.get("id") == 35).get("result")
            return candidate_document.workspace_edits(result, new_name) == expected
        finally:
            if opened:
                pipe.send("textDocument/didClose", {"textDocument": {"uri": candidate_document.uri}})

    @staticmethod
    def constructor_target(pipe, document, locations, offset, invalid):
        """A functional cast can point at the class. Require reverse semantic evidence."""
        target = {"uri": document.uri}
        if not hasattr(document, "constructors"):
            pipe.send("textDocument/documentSymbol", {"textDocument": target}, 3)
            tree = pipe.until(lambda message: message.get("id") == 3).get("result")
            document.constructors = [s for s in document.symbols(tree) if s["kind"] == 9 and "parent" in s]
        destinations = {location["from"] for location in locations}
        candidates = [s for s in document.constructors if s["parent"] in destinations]
        if len(candidates) > 12:
            return None
        matching = []
        for symbol in candidates:
            if symbol["from"] <= offset <= symbol["to"]:
                return None
            pipe.send("textDocument/references", {
                "textDocument": target, "position": document.position(symbol["from"]),
                "context": {"includeDeclaration": False},
            }, 4)
            result = pipe.until(lambda message: message.get("id") == 4).get("result")
            uses = document.navigation("references", result, invalid)
            if any(item["from"] <= offset < item["to"] for item in uses):
                matching.append(symbol)
        return matching[0] if len(matching) == 1 else None
