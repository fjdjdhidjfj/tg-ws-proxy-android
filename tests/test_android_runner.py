import os
import sys
import unittest

sys.path.insert(
    0,
    os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"),
)

import android_runner  # noqa: E402


class AndroidRunnerTest(unittest.TestCase):
    def tearDown(self) -> None:
        android_runner.stop_proxy()
        android_runner.set_logging_enabled(True)

    def test_validation_rejects_bad_port_and_secret(self) -> None:
        with self.assertRaises(ValueError):
            android_runner.start_proxy(port=0)
        with self.assertRaises(ValueError):
            android_runner.start_proxy(port=1443, secret="not-hex")

    def test_build_tg_link_modes(self) -> None:
        sec = "0123456789abcdef0123456789abcdef"
        self.assertEqual(
            android_runner.build_tg_link("127.0.0.1", 1443, sec),
            f"tg://proxy?server=127.0.0.1&port=1443&secret=dd{sec}",
        )
        self.assertEqual(
            android_runner.build_tg_link("127.0.0.1", 1443, sec, "example.com"),
            f"tg://proxy?server=127.0.0.1&port=1443&secret=ee{sec}6578616d706c652e636f6d",
        )

    def test_start_and_stop_proxy(self) -> None:
        secret = android_runner.start_proxy(host="127.0.0.1", port=11443)
        self.assertEqual(len(secret), 32)
        self.assertTrue(android_runner.is_running())
        self.assertIn("total=", android_runner.get_status())
        self.assertTrue(android_runner.on_network_change("test_switch"))
        android_runner.append_native_log("DEBUG", "native test event")
        logs = android_runner.get_logs()
        self.assertIn("native test event", logs)
        android_runner.clear_logs()
        self.assertEqual(android_runner.get_logs(), "")
        android_runner.stop_proxy()
        self.assertFalse(android_runner.is_running())
        self.assertFalse(android_runner.on_network_change("when_stopped"))
        self.assertEqual(android_runner.get_status(), "stopped")

    def test_toggle_logging_enabled(self) -> None:
        android_runner.clear_logs()
        android_runner.set_logging_enabled(False)
        android_runner.append_native_log("INFO", "hidden_event")
        self.assertNotIn("hidden_event", android_runner.get_logs())

        android_runner.set_logging_enabled(True)
        android_runner.append_native_log("INFO", "visible_event")
        self.assertIn("visible_event", android_runner.get_logs())


if __name__ == "__main__":
    unittest.main()
