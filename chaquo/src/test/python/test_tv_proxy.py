import importlib.util
import pathlib
import socket
import unittest
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import Mock, patch

try:
    import requests
    import socks
except ImportError as error:
    raise unittest.SkipTest("Install requests[socks] to run SOCKS integration tests") from error

path = pathlib.Path(__file__).resolve().parents[2] / "main/python/tv_proxy.py"
spec = importlib.util.spec_from_file_location("tv_proxy", path)
proxy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(proxy)


class ProxyTest(unittest.TestCase):
    def setUp(self):
        self.selector = Mock()
        self.selector.socksUrl.return_value = "socks5://user:pass@127.0.0.1:1080"
        self.selector.canLearn.return_value = True
        self.send = Mock()
        self.get = requests.Request("GET", "https://media.test/").prepare()
        self.post = requests.Request("POST", self.get.url, data="test").prepare()

    def wrap(self, send):
        return proxy.wrap(send, lambda: self.selector, lambda code: code == 404)

    def test_retry_only_learns_success(self):
        first = Mock(status_code=404)
        self.send.side_effect = [first, Mock(status_code=403)]
        self.assertEqual(403, self.wrap(self.send)(None, self.get).status_code)
        first.close.assert_called_once()
        self.selector.learn.assert_not_called()
        self.assertEqual({"https": "socks5h://user:pass@127.0.0.1:1080"},
                         self.send.call_args.kwargs["proxies"])

    def test_unreachable_proxy_preserves_direct_response_and_body(self):
        first = Mock(status_code=404)
        self.send.side_effect = [first, requests.Timeout()]
        self.assertIs(first, self.wrap(self.send)(None, self.get, stream=True))
        first.close.assert_not_called()
        self.selector.learn.assert_not_called()

    def test_failed_learned_route_is_forgotten_without_replaying_post(self):
        self.selector.canLearn.return_value = False
        self.selector.isLearned.return_value = True
        self.send.side_effect = requests.ConnectionError()
        with self.assertRaises(requests.ConnectionError):
            self.wrap(self.send)(None, self.post)
        self.selector.forget.assert_called_once_with("media.test")
        self.send.assert_called_once()

    def test_no_direct_response_propagates_proxy_error(self):
        self.send.side_effect = [requests.ConnectionError(), requests.Timeout()]
        with self.assertRaises(requests.Timeout):
            self.wrap(self.send)(None, self.get)
        self.selector.learn.assert_not_called()

    def test_no_replay(self):
        for request in (self.get, self.post, requests.Request("GET", self.get.url, data="x").prepare()):
            self.send.reset_mock()
            self.send.return_value.status_code = 401 if request is self.get else 404
            self.wrap(self.send)(None, request)
            self.send.assert_called_once()
            self.assertIsNone(self.send.call_args.kwargs["proxies"])

    def test_explicit_proxy_and_known_post(self):
        routes = {"https": "http://custom.test"}
        self.selector.canLearn.return_value = False
        self.wrap(self.send)(None, self.get, proxies=routes)
        self.assertEqual(routes, self.send.call_args.kwargs["proxies"])
        self.wrap(self.send)(None, self.post)
        self.assertEqual(2, self.send.call_count)
        self.assertIn("socks5h://", self.send.call_args.kwargs["proxies"]["https"])

    def test_redirect_to_local_service_does_not_inherit_proxy(self):
        self.selector.socksUrl.side_effect = [self.selector.socksUrl.return_value, None]
        self.selector.canLearn.return_value = False
        redirect = requests.Response()
        redirect.status_code = 302
        redirect.request = self.get
        redirect.url = self.get.url
        redirect.headers["Location"] = "http://127.0.0.1/local"
        redirect._content = b""
        final = requests.Response()
        final.status_code = 200
        final._content = b"ok"
        self.send.side_effect = [redirect, final]
        adapter = requests.adapters.HTTPAdapter
        with patch.object(adapter, "send", self.wrap(self.send)), requests.Session() as session:
            session.trust_env = False
            self.assertEqual(200, session.get(self.get.url).status_code)
        self.assertIn("https", self.send.call_args_list[0].kwargs["proxies"])
        self.assertFalse(self.send.call_args.kwargs["proxies"])
        self.selector.socksUrl.assert_called_with("127.0.0.1")

    def test_dns_failure_uses_remote_dns(self):
        def serve():
            conn, _ = listener.accept()
            with conn, conn.makefile("rb") as reader:
                conn.settimeout(4)
                self.assertEqual(b"\x05", reader.read(1))
                reader.read(reader.read(1)[0])
                conn.sendall(b"\x05\x00")
                self.assertEqual(b"\x05\x01\x00\x03", reader.read(4))
                self.assertEqual(b"media.test", reader.read(reader.read(1)[0]))
                self.assertEqual(b"\x00P", reader.read(2))
                conn.sendall(bytes([5, 0, 0, 1, 127, 0, 0, 1, 0, 80]))
                while reader.readline() not in (b"", b"\r\n"):
                    pass
                conn.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK")

        resolve = socket.getaddrinfo

        def dns(host, *args, **kwargs):
            if host == "media.test":
                raise socket.gaierror("blocked")
            return resolve(host, *args, **kwargs)

        adapter = requests.adapters.HTTPAdapter
        with socket.create_server(("127.0.0.1", 0)) as listener, ThreadPoolExecutor(1) as pool:
            listener.settimeout(4)
            self.selector.socksUrl.return_value = "socks5://127.0.0.1:%d" % listener.getsockname()[1]
            future = pool.submit(serve)
            with patch.object(adapter, "send", self.wrap(adapter.send)), patch.object(socket, "getaddrinfo", dns):
                with requests.Session() as session:
                    session.trust_env = False
                    self.assertEqual("OK", session.get("http://media.test/", timeout=4).text)
            future.result()
            self.selector.learn.assert_called_once_with("media.test")
