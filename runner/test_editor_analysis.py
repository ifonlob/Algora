import unittest

from editor_analysis import CPP11_HEADERS, NativeDocument, hover_symbol, signature_help, valid_native_name

from editor_analysis import C17_HEADERS


class NativeDocumentTest(unittest.TestCase):
    def test_completion_prefers_existing_symbols_over_header_insertions_stably(self):
        document = NativeDocument("val", "solution.c")
        start = {"line": 0, "character": 0}
        span = {"start": start, "end": {"line": 0, "character": 3}}
        items = [{"label": label, "textEdit": {"range": span, "newText": label}}
                 for label in ("VAL_ONE", "value", "VAL_TWO", "valid")]
        for item in items[::2]:
            item["additionalTextEdits"] = [{"range": {"start": start, "end": start},
                                           "newText": "#include <stdint.h>\n"}]
        result = document.completion(items, C17_HEADERS)
        self.assertEqual([entry["label"] for entry in result], ["value", "valid", "VAL_ONE", "VAL_TWO"])
        self.assertEqual(result[-1]["additional"][0]["insert"], "#include <stdint.h>\n")

    def test_positions_count_utf16_code_units(self):
        document = NativeDocument("/*😀*/\nvalue", "solution.cpp")
        self.assertEqual(document.position(9), {"line": 1, "character": 2})
        self.assertEqual(document.offset({"line": 1, "character": 2}), 9)

    def test_external_definition_is_not_exposed(self):
        document = NativeDocument("printf", "solution.c")
        span = {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 6}}
        self.assertEqual(document.navigation("definition", [
            {"uri": "file:///usr/include/stdio.h", "range": span},
            {"uri": document.uri, "range": span},
        ], []), [{"from": 0, "to": 6}])

    def test_navigation_links_are_deduplicated_and_strictly_utf16(self):
        document = NativeDocument("/*😀*/\r\nitem", "solution.cpp")

        def span(line, start, end):
            return {"start": {"line": line, "character": start}, "end": {"line": line, "character": end}}

        self.assertEqual(document.navigation("references", [
            {"targetUri": document.uri, "targetSelectionRange": span(1, 0, 4), "targetRange": span(1, 0, 0)},
            {"uri": document.uri, "range": span(1, 0, 4)},
            {"uri": document.uri, "range": span(0, 2, 3)},
            {"uri": document.uri, "range": span(0, 6, 7)},
        ], []), [{"from": 8, "to": 12}])

    def test_inverted_and_out_of_bounds_edits_are_rejected(self):
        document = NativeDocument("word", "solution.c")
        for start, end in [(3, 2), (2, 5)]:
            span = {"start": {"line": 0, "character": start}, "end": {"line": 0, "character": end}}
            self.assertEqual(document.completion([
                {"label": "word", "textEdit": {"range": span, "newText": "word"}},
            ], CPP11_HEADERS), [])

    def test_modern_header_is_excluded_but_cpp11_header_remains(self):
        document = NativeDocument("#include <", "solution.cpp")
        span = {"start": {"line": 0, "character": 10}, "end": {"line": 0, "character": 10}}
        items = [{"label": f" {header}>", "kind": 17,
                  "textEdit": {"range": span, "newText": f"{header}>"}}
                 for header in ("optional", "vector")]
        self.assertEqual([item["insert"] for item in document.completion(items, CPP11_HEADERS)], ["vector>"])

    def test_large_proposals_are_rejected_as_a_whole(self):
        document = NativeDocument("word", "solution.cpp")
        span = {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 4}}
        insertion = {"start": span["start"], "end": span["start"]}
        self.assertEqual(document.completion([
            {"label": "large", "textEdit": {"range": span, "newText": "x" * 513}},
            {"label": "many", "textEdit": {"range": span, "newText": "word"},
             "additionalTextEdits": [{"range": insertion, "newText": "#include <vector>\n"}] * 5},
        ], CPP11_HEADERS), [])


class RenameTest(unittest.TestCase):
    def test_valid_native_name_rejects_keywords_digits_and_dollar(self):
        self.assertTrue(valid_native_name("C", "café"))
        self.assertTrue(valid_native_name("CPP", "total_1"))
        for language, name in (("C", "sizeof"), ("C", "1x"), ("C", "$x"), ("CPP", "class"), ("CPP", "namespace"), ("CPP", "")):
            self.assertFalse(valid_native_name(language, name), (language, name))

    def test_workspace_edits_require_one_local_document_and_exact_tokens(self):
        document = NativeDocument("int count; int f(){return count;}", "solution.c")
        span = {"start": {"line": 0, "character": 4}, "end": {"line": 0, "character": 9}}
        edits = [{"range": span, "newText": "total"}]
        self.assertEqual(document.workspace_edits({"changes": {document.uri: edits}}, "count"),
                         [{"from": 4, "to": 9}])
        self.assertIsNone(document.workspace_edits({"changes": {"file:///work/other.c": edits}}, "count"))
        self.assertIsNone(document.workspace_edits({"changes": {document.uri: edits,
                                                                 "file:///work/other.c": edits}}, "count"))
        self.assertIsNone(document.workspace_edits({"changes": {document.uri: edits}}, "other"))
        many = [edits[0]] * 81
        self.assertIsNone(document.workspace_edits({"changes": {document.uri: many}}, "count"))
        versioned = {"documentChanges": [{"textDocument": {"uri": document.uri, "version": 2}, "edits": edits}]}
        self.assertIsNone(document.workspace_edits(versioned, "count"))


class SignatureHelpTest(unittest.TestCase):
    def test_selects_lsp_overload_and_preserves_utf16_spans(self):
        result = signature_help({"activeSignature": 1, "activeParameter": 0, "signatures": [
            {"label": "f() -> int", "parameters": []},
            {"label": "f(int 😀) -> void", "activeParameter": 0, "parameters": [
                {"label": [2, 8], "documentation": {"kind": "plaintext", "value": "Parámetro"}},
            ]},
        ]})
        self.assertEqual(result["activeSignature"], 1)
        self.assertEqual(result["activeParameter"], 0)
        self.assertIsNone(result["signatures"][0].get("activeParameter"))
        self.assertEqual(result["signatures"][1]["returnType"], "void")
        self.assertEqual(result["signatures"][1]["parameters"],
                         [{"from": 2, "to": 8, "variadic": False, "documentation": "Parámetro"}])

    def test_ignores_invalid_spans_and_implicit_c_declarations(self):
        result = signature_help({"signatures": [
            {"label": "missing() -> int", "parameters": []},
            {"label": "f(int 😀) -> void", "parameters": [{"label": [2, 7]}]},
            {"label": "f(int a) -> void", "activeParameter": 4, "parameters": [{"label": [2, 7]}]},
        ]}, {"missing"})
        self.assertEqual([entry["label"] for entry in result["signatures"]], ["f(int a) -> void"])
        self.assertEqual(result["activeSignature"], 0)
        self.assertIsNone(result["activeParameter"])

    def test_variadic_parameter_remains_active_for_additional_arguments(self):
        result = signature_help({"activeParameter": 4, "signatures": [
            {"label": "log(int level, ...) -> void", "parameters": [{"label": [4, 13]}, {"label": [15, 18]}]},
        ]})
        self.assertEqual(result["activeParameter"], 1)
        self.assertTrue(result["signatures"][0]["parameters"][1]["variadic"])

    def test_derives_offsets_from_exact_string_labels_in_order(self):
        result = signature_help({"activeParameter": 1, "signatures": [
            {"label": "f(int, int) -> void", "parameters": [{"label": "int"}, {"label": "int"}]},
            {"label": "wrong(int prefix) -> void", "parameters": [{"label": "int"}]},
            {"label": "operator()(void (*cb)(int), int 😀) -> int",
             "parameters": [{"label": "void (*cb)(int)"}, {"label": "int 😀"}]},
        ]})
        self.assertEqual(len(result["signatures"]), 2)
        self.assertEqual(result["activeParameter"], 1)
        self.assertEqual([(p["from"], p["to"]) for p in result["signatures"][0]["parameters"]], [(2, 5), (7, 10)])
        self.assertEqual(result["signatures"][1]["parameters"][1]["to"], 34)


class CodeActionTest(unittest.TestCase):
    def test_equivalent_standard_header_fix_has_same_title_with_or_without_clangd_offer(self):
        document = NativeDocument("int f(){ std::map<int,int> m; }", "solution.cpp")
        raw = {"range": {"start": document.position(9), "end": document.position(12)},
               "severity": 1, "code": "undeclared_var_use", "message": "Use of undeclared identifier 'std'"}
        start = document.position(0)
        offer = {"title": "Apply fix: Include <map> for symbol std::map",
                 "edit": {"changes": {document.uri: [
                     {"range": {"start": start, "end": start}, "newText": "#include <map>\n"}]}}}
        fallback = document.code_actions([raw], [(raw, [])], CPP11_HEADERS)
        self.assertEqual(fallback[0]["title"], "Include <map> for std::map")
        self.assertEqual(document.code_actions([raw], [(raw, [offer])], CPP11_HEADERS), fallback)

    def test_workspace_edits_reject_resource_changes_stale_versions_and_split_boundaries(self):
        document = NativeDocument("/*😀*/\r\nvalue\r\n", "solution.cpp")
        start = {"line": 1, "character": 0}
        valid = {"newText": "#include <vector>\n", "range": {"start": start, "end": start}}
        changes = {"textDocument": {"uri": document.uri, "version": 1}, "edits": [valid]}
        action = {"title": "fix", "edit": {"documentChanges": [changes]}}
        self.assertEqual(document.parse_action(action, CPP11_HEADERS, True),
                         ("fix", [{"from": 8, "to": 8, "insert": "#include <vector>\r\n"}]))
        for invalid in (
            {"documentChanges": [changes, {"kind": "create", "uri": document.uri}]},
            {"documentChanges": [{**changes, "textDocument": {"uri": document.uri, "version": 2}}]},
        ):
            self.assertIsNone(document.parse_action({"title": "fix", "edit": invalid}, CPP11_HEADERS, True))
        for column in (3, 7):
            point = {"line": 0, "character": column}
            split = {**valid, "range": {"start": point, "end": start}}
            self.assertIsNone(document.parse_action(
                {"title": "fix", "edit": {"changes": {document.uri: [split]}}}, CPP11_HEADERS, True))

    def test_command_shaped_action_is_attached_to_its_diagnostic(self):
        source = "#include <iostream>\nint f(){ cout << 1; }"
        document = NativeDocument(source, "solution.cpp")
        raw = [{"range": {"start": document.position(29), "end": document.position(33)},
                "severity": 1, "code": "undeclared_var_use_suggest", "message": "Use of undeclared identifier 'cout'"}]
        action = {"title": "Apply fix: change 'cout' to 'std::cout'", "command": "clangd.applyFix",
                  "arguments": [{"changes": {document.uri: [
                      {"range": raw[0]["range"], "newText": "std::cout"}]}}]}
        result = document.code_actions(raw, [(raw[0], [action])], CPP11_HEADERS)
        self.assertEqual(len(result), 1)
        self.assertEqual(result[0]["edits"], [{"from": 29, "to": 33, "insert": "std::cout"}])
        self.assertEqual(result[0]["diagnostic"]["code"], "undeclared_var_use_suggest")
        self.assertTrue(result[0]["preferred"])

    def test_external_overlapping_and_modern_header_edits_are_rejected_wholly(self):
        source = "int f(){ return missing(); }"
        document = NativeDocument(source, "solution.c")
        raw = [{"range": {"start": document.position(16), "end": document.position(23)},
                "severity": 2, "code": "-Wimplicit-function-declaration", "message": "implicit"}]
        span = raw[0]["range"]
        def action(uri, rng, text, title="fix"):
            return {"title": title, "command": "clangd.applyFix",
                    "arguments": [{"changes": {uri: [{"range": rng, "newText": text}]}}]}
        external = action("file:///usr/include/stdio.h", span, "x")
        modern = action(document.uri, {"start": document.position(0), "end": document.position(0)},
                        "#include <optional>\n")
        overlapping = {"title": "dup", "command": "clangd.applyFix", "arguments": [{"changes": {document.uri: [
            {"range": span, "newText": "a"}, {"range": span, "newText": "b"}]}}]}
        ok = action(document.uri, {"start": document.position(0), "end": document.position(0)},
                    "#include <stdio.h>\n", "include")
        result = document.code_actions([raw[0]], [(raw[0], [external, modern, overlapping, ok])], C17_HEADERS)
        self.assertEqual([item["title"] for item in result], ["include"])

    def test_standard_edit_shape_and_duplicate_actions(self):
        document = NativeDocument("int f(){ return 0 }", "solution.cpp")
        raw = [{"range": {"start": document.position(17), "end": document.position(17)},
                "severity": 1, "code": "expected_semi_after_stmt", "message": "Expected ';'"}]
        action = {"title": "insert ;", "edit": {"changes": {document.uri: [
            {"range": raw[0]["range"], "newText": ";"}]}}}
        result = document.code_actions(raw, [(raw[0], [action, action])], CPP11_HEADERS)
        self.assertEqual(len(result), 1)
        self.assertEqual(result[0]["edits"], [{"from": 17, "to": 17, "insert": ";"}])


class HoverTest(unittest.TestCase):
    def test_metadata_and_documentation_are_separate(self):
        symbol = hover_symbol("function put\nprovided by <stdio.h>\n\n→ int\nParameters:\n- int a\n"
                              "<b>Doc</b>\n\n// In scope\nint put(int a)")
        self.assertEqual(symbol, {"engine": "clangd", "kind": "function", "name": "put", "origin": "<stdio.h>",
                                  "returnType": "int", "documentation": "<b>Doc</b>", "scope": "scope",
                                  "declaration": "int put(int a)"})

    def test_macro_expansion_is_not_confused_with_declaration(self):
        info = hover_symbol("macro TEST\n\nType: int\nValue = 2\n\n#define TEST 2\n\n// Expands to\n2")
        self.assertEqual(info["declaration"], "#define TEST 2")
        self.assertEqual(info["value"], "2")

    def test_utf16_span_and_unresolved_native_symbols(self):
        document = NativeDocument("/*😀*/ num", "solution.c")
        span = {"start": document.position(7), "end": document.position(10)}
        response = {"range": span, "contents": {"kind": "plaintext", "value": "variable num\n\nType: int\n\nint num"}}
        self.assertEqual(document.hover(response, 8, [])[0]["from"], 7)
        self.assertEqual(document.hover(response, 10, []), [])
        self.assertEqual(document.hover(response, 8, [{"code": "ovl_ambiguous_call", "range": span}]), [])
        self.assertEqual(hover_symbol("string-literal\n\nType: char[2]"), None)


class DiagnosticTest(unittest.TestCase):
    def test_suppresses_only_the_cast_recovery_at_the_end_of_a_missing_template_call(self):
        source = "/*😀*/ lib::missing<int>(1); int > 2; lib::other<int> + 1;"
        document = NativeDocument(source, "solution.cpp")

        def error(text, code, message, start=0):
            index = source.index(text, start)
            offset = len(source[:index].encode("utf-16-le")) // 2
            return {"range": {"start": document.position(offset), "end": document.position(offset + len(text))},
                    "severity": 1, "code": code, "message": message}

        missing = error("missing", "no_member", "No member named 'missing' in namespace 'lib'")
        other = error("other", "no_member", "No member named 'other' in namespace 'lib'")
        code = "expected_lparen_after_type"
        message = "Expected '(' for function-style cast or type construction"
        cascade = error(">", code, message)
        independent = error(">", code, message, source.index(";"))
        non_call = error(">", code, message, source.index("other"))
        result = document.diagnostics([cascade, missing, independent, other, non_call])
        self.assertEqual([(item["code"], item["from"]) for item in result], [
            ("no_member", document.offset(missing["range"]["start"])),
            (code, document.offset(independent["range"]["start"])),
            ("no_member", document.offset(other["range"]["start"])),
            (code, document.offset(non_call["range"]["start"])),
        ])

    def test_related_notes_are_grouped_without_changing_primary_range(self):
        document = NativeDocument("int α;\nint α;", "solution.c")
        prior = {"start": document.position(4), "end": document.position(5)}
        current = {"start": document.position(11), "end": document.position(12)}
        error = {"range": current, "severity": 1, "code": "redefinition",
                 "message": "Duplicate α\n\nsolution.c:1:5: note: Previous declaration\n\n"
                            "some-header.h:1:5: note: From a header"}
        note = {"range": prior, "severity": 3, "message": "Previous declaration\n\nsolution.c:2:5: error: Duplicate α"}
        self.assertEqual(document.diagnostics([error, error, note]), [{
            "from": 11, "to": 12, "severity": "error", "code": "redefinition", "source": "clangd",
            "message": "Duplicate α", "related": [
                {"from": 4, "to": 5, "message": "Previous declaration"}, {"message": "From a header"},
            ],
        }])

    def test_preserves_severity_eof_and_utf16_boundary(self):
        document = NativeDocument("/*😀*/", "solution.cpp")
        eof = document.position(6)
        invalid = document.position(3)
        findings = document.diagnostics([
            {"range": {"start": invalid, "end": eof}, "severity": 2, "message": "invalid range"},
            {"range": {"start": eof, "end": eof}, "severity": 1, "code": "expected", "message": "Expected '}'"},
            {"range": {"start": eof, "end": eof}, "severity": 4, "code": "hint", "message": "Hint"},
        ])
        self.assertEqual([(item["severity"], item["from"], item["to"], item.get("context")) for item in findings],
                         [("error", 6, 6, "incomplete"), ("hint", 6, 6, None)])


if __name__ == "__main__":
    unittest.main()
