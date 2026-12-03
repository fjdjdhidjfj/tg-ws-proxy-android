import io
import json
import logging
import os
import socket
import sys
import threading
import unittest
from unittest.mock import MagicMock, patch

sys.path.insert(
    0,
    os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"),
)

import android_runner  # noqa: E402
from proxy.config import proxy_config  # noqa: E402


class _FakeSocket:
    def __init__(self, response: bytes = b"HTTP/1.1 101 Switching Protocols\r\n\r\n", exc: Exception | None = None):
        self._response = response
        self._exc = exc
        self._sent = bytearray()
        self._offset = 0

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        return False

    def sendall(self, data: bytes) -> None:
        if self._exc is not None:
            raise self._exc
        self._sent.extend(data)

    def settimeout(self, timeout: float) -> None:
        pass

    def recv(self, size: int) -> bytes:
        if self._exc is not None:
            raise self._exc
        if self._offset >= len(self._response):
            return b""
        chunk = self._response[self._offset : self._offset + size]
        self._offset += len(chunk)
        return chunk

    def close(self) -> None:
        pass


class AndroidRunnerTest(unittest.TestCase):
    def tearDown(self) -> None:
        android_runner.stop_proxy()
        android_runner.set_logging_enabled(True)
        android_runner.set_verbose(False)

    def test_validation_rejects_bad_host_port_secret_and_log_max_mb(self) -> None:
        with self.assertRaises(ValueError):
            android_runner.start_proxy(host="not-an-ip")
        with self.assertRaises(ValueError):
            android_runner.start_proxy(port=0)
        with self.assertRaises(ValueError):
            android_runner.start_proxy(port=65536)
        with self.assertRaises(ValueError):
            android_runner.start_proxy(port=1443, secret="not-hex")
        with self.assertRaises(ValueError):
            android_runner.start_proxy(port=1443, secret="aa" + " " * 28 + "bb")
        for bad_mb in (0, -1.5, float("nan"), float("inf")):
            with self.assertRaises(ValueError):
                android_runner.start_proxy(log_max_mb=bad_mb)

    def test_build_tg_link_modes_and_0000_resolution(self) -> None:
        sec = "0123456789abcdef0123456789abcdef"
        self.assertEqual(
            android_runner.build_tg_link("127.0.0.1", 1443, sec),
            f"tg://proxy?server=127.0.0.1&port=1443&secret=dd{sec}",
        )
        self.assertEqual(
            android_runner.build_tg_link("127.0.0.1", 1443, sec, "example.com"),
            f"tg://proxy?server=127.0.0.1&port=1443&secret=ee{sec}6578616d706c652e636f6d",
        )
        with patch.object(android_runner, "get_link_host", return_value="192.168.1.42") as mock_glh:
            link = android_runner.build_tg_link("0.0.0.0", 1443, sec)
        mock_glh.assert_called_once_with("0.0.0.0")
        self.assertEqual(link, f"tg://proxy?server=192.168.1.42&port=1443&secret=dd{sec}")

    def test_start_and_stop_proxy_with_verbose_and_new_options(self) -> None:
        android_runner.clear_logs()
        secret = android_runner.start_proxy(
            host="",
            port=11443,
            dc_ips="2:149.154.167.220\n4:149.154.167.220",
            cf_worker_domains="https://worker.example.com/path",
            fallback_cfproxy=False,
            cfproxy_h2_media=False,
            cfproxy_user_domain_enabled=True,
            cfproxy_user_domains="custom1.example.com, custom2.example.com",
            cf_worker_enabled=None,
            disable_secure=True,
            buf_kb=1,
            pool_size=-3,
            log_max_mb=2.5,
            verbose=True,
        )
        self.assertEqual(len(secret), 32)
        self.assertTrue(android_runner.is_running())
        self.assertEqual(proxy_config.host, "127.0.0.1")
        self.assertEqual(proxy_config.buffer_size, 4 * 1024)
        self.assertEqual(proxy_config.pool_size, 0)
        self.assertFalse(proxy_config.fallback_cfproxy)
        self.assertFalse(proxy_config.cfproxy_h2_media)
        self.assertTrue(proxy_config.disable_secure)
        self.assertEqual(proxy_config.cfproxy_user_domains, ["custom1.example.com", "custom2.example.com"])
        self.assertEqual(proxy_config.cfproxy_worker_domains, ["worker.example.com"])
        self.assertEqual(android_runner._log_max_bytes, int(2.5 * 1024 * 1024))
        self.assertIn("total=", android_runner.get_status())
        self.assertTrue(android_runner.on_network_change("test_switch"))

        android_runner.append_native_log("DEBUG", "native debug visible")
        self.assertIn("native debug visible", android_runner.get_logs())

        android_runner.set_verbose(False)
        android_runner.append_native_log("DEBUG", "native debug hidden")
        self.assertNotIn("native debug hidden", android_runner.get_logs())
        self.assertEqual(logging.getLogger("asyncio").level, logging.WARNING)
        self.assertEqual(logging.getLogger("httpx").level, logging.WARNING)
        self.assertEqual(logging.getLogger("httpcore").level, logging.WARNING)

        android_runner.clear_logs()
        self.assertEqual(android_runner.get_logs(), "")
        android_runner.stop_proxy()
        self.assertFalse(android_runner.is_running())
        self.assertFalse(android_runner.on_network_change("when_stopped"))
        self.assertEqual(android_runner.get_status(), "stopped")

    def test_start_proxy_disabled_domain_flags_clear_lists(self) -> None:
        android_runner.start_proxy(
            port=11444,
            cfproxy_user_domain_enabled=False,
            cfproxy_user_domains="custom.example.com",
            cf_worker_enabled=False,
            cf_worker_domains="worker.example.com",
        )
        self.assertEqual(proxy_config.cfproxy_user_domains, [])
        self.assertEqual(proxy_config.cfproxy_worker_domains, [])

    def test_toggle_logging_enabled(self) -> None:
        android_runner.clear_logs()
        android_runner.set_logging_enabled(False)
        android_runner.append_native_log("INFO", "hidden_event")
        self.assertNotIn("hidden_event", android_runner.get_logs())

        android_runner.set_logging_enabled(True)
        android_runner.append_native_log("INFO", "visible_event")
        self.assertIn("visible_event", android_runner.get_logs())

    def test_concurrent_log_operations_are_thread_safe(self) -> None:
        android_runner.clear_logs()
        errors: list[BaseException] = []
        err_lock = threading.Lock()
        barrier = threading.Barrier(7)

        def _writer(tid: int) -> None:
            try:
                barrier.wait(timeout=5.0)
                for i in range(250):
                    android_runner.append_native_log("INFO", f"w{tid}-{i}")
            except BaseException as exc:
                with err_lock:
                    errors.append(exc)

        def _reader() -> None:
            try:
                barrier.wait(timeout=5.0)
                for _ in range(250):
                    logs = android_runner.get_logs()
                    self.assertIsInstance(logs, str)
            except BaseException as exc:
                with err_lock:
                    errors.append(exc)

        def _clearer() -> None:
            try:
                barrier.wait(timeout=5.0)
                for _ in range(250):
                    android_runner.clear_logs()
            except BaseException as exc:
                with err_lock:
                    errors.append(exc)

        threads = [
            *(threading.Thread(target=_writer, args=(idx,)) for idx in range(4)),
            *(threading.Thread(target=_reader) for _ in range(2)),
            threading.Thread(target=_clearer),
        ]
        for t in threads:
            t.start()
        for t in threads:
            t.join(timeout=10.0)
            self.assertFalse(t.is_alive())

        self.assertEqual(errors, [])

    def test_parse_worker_domains_normalizes_urls_and_lists(self) -> None:
        self.assertEqual(
            android_runner._parse_worker_domains("https://my-proxy.workers.dev/, backup.example.com; my-proxy.workers.dev"),
            ["my-proxy.workers.dev", "backup.example.com"],
        )

    def test_cfproxy_connectivity_auto_and_multi(self) -> None:
        fake_ctx = MagicMock()
        fake_ctx.wrap_socket.side_effect = lambda raw, server_hostname=None: raw

        with patch.object(android_runner, "create_ssl_context", return_value=fake_ctx), \
             patch.object(android_runner.balancer, "domains", ["a.example", "b.example"]), \
             patch.object(android_runner.socket, "create_connection", side_effect=lambda *a, **kw: _FakeSocket()) as mock_conn:
            auto_res = json.loads(android_runner.test_cfproxy())

        self.assertEqual(auto_res["mode"], "auto")
        self.assertEqual(auto_res["total"], 6)
        self.assertEqual(auto_res["domain"], "b.example")
        self.assertEqual(auto_res["ok_count"], 6)
        self.assertEqual(len(auto_res["dcs"]), 6)
        self.assertTrue(all(item["ok"] for item in auto_res["dcs"]))
        self.assertEqual(mock_conn.call_count, 6)

        def _side_effect(addr, timeout=5):
            host, port = addr
            self.assertEqual(port, 80)
            if host.startswith("kws1."):
                return _FakeSocket(exc=socket.timeout("timed out"))
            if host.startswith("kws2."):
                return _FakeSocket(response=b"")
            if host.startswith("kws3."):
                return _FakeSocket(response=b"HTTP/1.1 403 Forbidden\r\n\r\n")
            return _FakeSocket()

        with patch.object(android_runner.socket, "create_connection", side_effect=_side_effect):
            multi_res = json.loads(
                android_runner.test_cfproxy(
                    user_domains="https://custom.example/ws",
                    use_user_domains=True,
                    disable_secure=True,
                )
            )

        self.assertEqual(multi_res["mode"], "multi")
        self.assertEqual(multi_res["total"], 6)
        self.assertEqual(len(multi_res["domains"]), 1)
        dom = multi_res["domains"][0]
        self.assertEqual(dom["domain"], "custom.example")
        self.assertEqual(dom["ok_count"], 3)
        by_dc = {d["dc"]: d for d in dom["dcs"]}
        self.assertEqual(by_dc[1]["error_code"], "timeout")
        self.assertEqual(by_dc[2]["error_code"], "no_response")
        self.assertEqual(by_dc[3]["error_code"], "error")
        self.assertIn("403", by_dc[3]["error"])
        self.assertTrue(by_dc[4]["ok"])

    def test_cfproxy_auto_best_domain_keeps_highest_ok_count_while_merging(self) -> None:
        fake_ctx = MagicMock()
        fake_ctx.wrap_socket.side_effect = lambda raw, server_hostname=None: raw

        def _side_effect(addr, timeout=5):
            host, _port = addr
            dc_prefix, _, domain = host.partition(".")
            if domain == "a.example" and dc_prefix in {"kws1", "kws2", "kws3", "kws4"}:
                return _FakeSocket()
            if domain == "b.example" and dc_prefix == "kws5":
                return _FakeSocket()
            return _FakeSocket(response=b"HTTP/1.1 403 Forbidden\r\n\r\n")

        with patch.object(android_runner, "create_ssl_context", return_value=fake_ctx), \
             patch.object(android_runner.balancer, "domains", ["b.example", "a.example"]), \
             patch.object(android_runner.socket, "create_connection", side_effect=_side_effect):
            res = json.loads(android_runner.test_cfproxy())

        self.assertEqual(res["mode"], "auto")
        self.assertEqual(res["total"], 6)
        self.assertEqual(res["domain"], "a.example")
        self.assertEqual(res["ok_count"], 5)
        by_dc = {d["dc"]: d for d in res["dcs"]}
        for dc in (1, 2, 3, 4, 5):
            self.assertTrue(by_dc[dc]["ok"])
        self.assertFalse(by_dc[203]["ok"])

    def test_cfworker_connectivity_multi(self) -> None:
        sent_requests: list[bytes] = []

        class _CapturingSocket(_FakeSocket):
            def sendall(self, data: bytes) -> None:
                sent_requests.append(data)
                super().sendall(data)

        fake_ctx = MagicMock()
        fake_ctx.wrap_socket.side_effect = lambda raw, server_hostname=None: raw

        with patch.object(android_runner, "create_ssl_context", return_value=fake_ctx), \
             patch.object(android_runner.socket, "create_connection", side_effect=lambda *a, **kw: _CapturingSocket()):
            res = json.loads(android_runner.test_cfworker("https://w1.workers.dev/"))

        self.assertEqual(res["mode"], "multi")
        self.assertEqual(res["total"], 6)
        self.assertEqual(res["domains"][0]["domain"], "w1.workers.dev")
        self.assertEqual(res["domains"][0]["ok_count"], 6)
        self.assertTrue(any(b"/apiws?dst=149.154.175.50&dc=1&media=0" in r for r in sent_requests))

    def test_check_github_update_variants(self) -> None:
        self.assertEqual(
            android_runner.get_releases_page_url(),
            "https://github.com/v3rtexx/tg-ws-proxy-android/releases/latest",
        )

        def _mock_opener(payload: dict):
            resp = MagicMock()
            resp.__enter__.return_value = io.BytesIO(json.dumps(payload).encode("utf-8"))
            resp.__exit__.return_value = False
            opener = MagicMock()
            opener.open.return_value = resp
            return opener

        with patch.object(
            android_runner,
            "build_github_opener",
            return_value=_mock_opener({"tag_name": "v2.1.0", "html_url": "https://example.com/rel"}),
        ):
            res = json.loads(android_runner.check_github_update("2.0.5"))
        self.assertTrue(res["checked"])
        self.assertEqual(res["latest"], "2.1.0")
        self.assertTrue(res["has_update"])
        self.assertFalse(res["ahead_of_release"])
        self.assertEqual(res["html_url"], "https://example.com/rel")
        self.assertEqual(res["error"], "")

        with patch.object(
            android_runner,
            "build_github_opener",
            return_value=_mock_opener({"tag_name": "v2.0.5"}),
        ):
            res = json.loads(android_runner.check_github_update("2.0.5"))
        self.assertTrue(res["checked"])
        self.assertFalse(res["has_update"])
        self.assertFalse(res["ahead_of_release"])

        with patch.object(
            android_runner,
            "build_github_opener",
            return_value=_mock_opener({"tag_name": "v2.0.0"}),
        ):
            res = json.loads(android_runner.check_github_update("2.1.0"))
        self.assertTrue(res["checked"])
        self.assertFalse(res["has_update"])
        self.assertTrue(res["ahead_of_release"])

        failing_opener = MagicMock()
        failing_opener.open.side_effect = OSError("network unreachable")
        with patch.object(android_runner, "build_github_opener", return_value=failing_opener):
            res = json.loads(android_runner.check_github_update("2.0.5"))
        self.assertFalse(res["checked"])
        self.assertFalse(res["has_update"])
        self.assertEqual(res["html_url"], android_runner.RELEASES_PAGE_URL)
        self.assertEqual(res["apk_url"], "")
        self.assertEqual(res["apk_name"], "")
        self.assertEqual(res["apk_size"], 0)
        self.assertIn("network unreachable", res["error"])

    def test_check_github_update_abi_asset_selection(self) -> None:
        def _mock_opener(payload: dict):
            resp = MagicMock()
            resp.__enter__.return_value = io.BytesIO(json.dumps(payload).encode("utf-8"))
            resp.__exit__.return_value = False
            opener = MagicMock()
            opener.open.return_value = resp
            return opener

        assets = [
            {
                "name": "tg-ws-proxy-x86_64.apk",
                "browser_download_url": "https://github.com/rel/tg-ws-proxy-x86_64.apk",
                "size": 123456,
            },
            {
                "name": "tg-ws-proxy-ARM64-v8a.apk",
                "browser_download_url": "https://github.com/rel/tg-ws-proxy-arm64-v8a.apk",
                "size": 234567,
            },
            {
                "name": "tg-ws-proxy-universal.apk",
                "browser_download_url": "https://github.com/rel/tg-ws-proxy-universal.apk",
                "size": 345678,
            },
            {
                "name": "checksums.txt",
                "browser_download_url": "https://github.com/rel/checksums.txt",
                "size": 100,
            },
            {
                "name": "insecure-arm64-v8a.apk",
                "browser_download_url": "http://example.com/insecure.apk",
                "size": 999,
            },
        ]
        payload = {"tag_name": "v2.2.0", "html_url": "https://example.com/rel", "assets": assets}

        # Matches highest-priority ABI (arm64-v8a) case-insensitively
        with patch.object(android_runner, "build_github_opener", return_value=_mock_opener(payload)):
            res = json.loads(android_runner.check_github_update("2.0.5", supported_abis="arm64-v8a,x86_64"))
        self.assertEqual(res["apk_url"], "https://github.com/rel/tg-ws-proxy-arm64-v8a.apk")
        self.assertEqual(res["apk_name"], "tg-ws-proxy-ARM64-v8a.apk")
        self.assertEqual(res["apk_size"], 234567)

        # Matches x86_64 when prioritized first
        with patch.object(android_runner, "build_github_opener", return_value=_mock_opener(payload)):
            res = json.loads(android_runner.check_github_update("2.0.5", supported_abis="x86_64,arm64-v8a"))
        self.assertEqual(res["apk_url"], "https://github.com/rel/tg-ws-proxy-x86_64.apk")
        self.assertEqual(res["apk_name"], "tg-ws-proxy-x86_64.apk")
        self.assertEqual(res["apk_size"], 123456)

        # Falls back to universal when supported_abis doesn't match or is default empty
        with patch.object(android_runner, "build_github_opener", return_value=_mock_opener(payload)):
            res = json.loads(android_runner.check_github_update("2.0.5"))
        self.assertEqual(res["apk_url"], "https://github.com/rel/tg-ws-proxy-universal.apk")
        self.assertEqual(res["apk_name"], "tg-ws-proxy-universal.apk")
        self.assertEqual(res["apk_size"], 345678)

        # Falls back to untagged APK when no universal and no ABI match
        untagged_payload = {
            "tag_name": "v2.2.0",
            "assets": [
                {
                    "name": "tg-ws-proxy-x86_64.apk",
                    "browser_download_url": "https://github.com/rel/x86_64.apk",
                    "size": "invalid",
                },
                {
                    "name": "tg-ws-proxy-release.apk",
                    "browser_download_url": "https://github.com/rel/release.apk",
                    "size": 555,
                },
            ],
        }
        with patch.object(android_runner, "build_github_opener", return_value=_mock_opener(untagged_payload)):
            res = json.loads(android_runner.check_github_update("2.0.5", supported_abis="x86"))
        self.assertEqual(res["apk_url"], "https://github.com/rel/release.apk")
        self.assertEqual(res["apk_name"], "tg-ws-proxy-release.apk")
        self.assertEqual(res["apk_size"], 555)

        # No APK asset -> empty apk fields
        no_apk_payload = {
            "tag_name": "v2.2.0",
            "assets": [
                {"name": "source.tar.gz", "browser_download_url": "https://github.com/rel/src.tar.gz", "size": 100}
            ],
        }
        with patch.object(android_runner, "build_github_opener", return_value=_mock_opener(no_apk_payload)):
            res = json.loads(android_runner.check_github_update("2.0.5", supported_abis="arm64-v8a"))
        self.assertEqual(res["apk_url"], "")
        self.assertEqual(res["apk_name"], "")
        self.assertEqual(res["apk_size"], 0)


if __name__ == "__main__":
    unittest.main()
