import unittest

from editor_analysis import CPP11_HEADERS, NativeDocument


class NativeDocumentTest(unittest.TestCase):
    def test_positions_count_utf16_code_units(self):
        document = NativeDocument("/*😀*/\nvalue", "solution.cpp")
        self.assertEqual(document.position(9), {"line": 1, "character": 2})
        self.assertEqual(document.offset({"line": 1, "character": 2}), 9)

    def test_external_definition_is_not_exposed(self):
        document = NativeDocument("printf", "solution.c")
        span = {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 6}}
        self.assertEqual(document.locations([
            {"uri": "file:///usr/include/stdio.h", "range": span},
            {"uri": document.uri, "range": span},
        ]), [{"from": 0, "to": 6}])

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


if __name__ == "__main__":
    unittest.main()
