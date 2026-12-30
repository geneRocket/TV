import pathlib
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

try:
    import requests
except ImportError as error:
    raise unittest.SkipTest("Install requests to test the EXT cache") from error

with patch.object(sys, "path", [str(pathlib.Path(__file__).resolve().parents[2] / "main/python")] + sys.path):
    import tv_extension


class ExtensionCacheTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        policy = Mock()
        policy.ttl.return_value = 60000
        policy.directory.return_value.getAbsolutePath.return_value = folder.name
        self.send = Mock()
        self.cached = tv_extension.wrap(self.send, lambda url: True, policy)
        self.request = requests.Request("GET", "https://example.test/ext").prepare()

    def test_byte_headers_preserve_request_and_cache_identity(self):
        self.request.headers.update({"User-Agent": b"Spider", "X-Key": b"\xff"})
        response = requests.Response()
        response.status_code = 200
        response.url = self.request.url
        response._content = b'{"ok":true}'
        self.send.return_value = response
        self.assertIs(self.cached(None, self.request), response)
        self.assertEqual(self.request.headers["X-Key"], b"\xff")
        self.request.headers["User-Agent"] = "Spider"
        self.assertEqual(self.cached(None, self.request).content, response.content)
        self.send.assert_called_once()
        self.request.headers["X-Key"] = b"\xfe"
        self.cached(None, self.request)
        self.assertEqual(self.send.call_count, 2)

    def test_unsupported_header_bypasses_cache(self):
        self.request.headers["X-Key"] = object()
        self.assertIs(self.cached(None, self.request, timeout=5), self.send.return_value)
        self.send.assert_called_once_with(None, self.request, timeout=5)
