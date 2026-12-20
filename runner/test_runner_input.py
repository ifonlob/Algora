import io
import json
import unittest
from unittest.mock import Mock, patch

from server import Handler


class RunnerInputTest(unittest.TestCase):
    def request(self, path, raw):
        handler = object.__new__(Handler)
        handler.server = Mock(authorization=b"Bearer test")
        handler.headers = {"Content-Length": str(len(raw)), "Authorization": "Bearer test"}
        handler.rfile = io.BytesIO(raw)
        handler.path = path
        handler.reply = Mock()
        handler.dispatch("POST")
        handler.reply.assert_called_once_with(400, {})
        handler.server.analyzer.run.assert_not_called()
        handler.server.runner.start.assert_not_called()

    def test_invalid_nesting_is_a_client_error_on_each_route(self):
        for path in ("/editor/analyze", "/jobs/00000000-0000-0000-0000-000000000001", "/debug"):
            with self.subTest(path=path), patch("server.json.loads", side_effect=RecursionError):
                self.request(path, b"[]")

    def test_invalid_utf16_boundary_is_rejected_before_taking_the_slot(self):
        for code in ("a😀b", "a\r\nb"):
            with self.subTest(code=code):
                self.request("/editor/analyze", json.dumps(dict(
                    language="JAVA", operation="hover", code=code, offset=2)).encode())
