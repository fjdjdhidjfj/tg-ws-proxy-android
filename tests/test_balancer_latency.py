import os
import sys
import unittest

sys.path.insert(
    0,
    os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"),
)

from proxy.balancer import _Balancer  # noqa: E402
from proxy.pool import _CfWorkerPool  # noqa: E402


class BalancerLatencyTest(unittest.TestCase):
    def test_prefers_lowest_rtt_and_deprioritizes_failures(self) -> None:
        bal = _Balancer()
        bal.update_domains_list(["slow.example", "fast.example", "untested.example", "broken.example"])

        bal.report_latency("slow.example", 0.60)
        bal.report_latency("fast.example", 0.08)
        bal.report_failure("broken.example")

        ordered = list(bal.get_domains_for_dc(2))
        self.assertEqual(ordered[0], "fast.example")
        self.assertEqual(ordered[1], "slow.example")
        self.assertEqual(ordered[2], "untested.example")
        self.assertEqual(ordered[3], "broken.example")

    def test_switches_sticky_domain_when_another_is_noticeably_faster(self) -> None:
        bal = _Balancer()
        bal.update_domains_list(["a.example", "b.example"])
        bal.update_domain_for_dc(4, "a.example")

        bal.report_latency("a.example", 0.50)
        bal.report_latency("b.example", 0.10)

        ordered = list(bal.get_domains_for_dc(4))
        self.assertEqual(ordered[0], "b.example")

    def test_reset_stats_clears_recorded_latencies(self) -> None:
        bal = _Balancer()
        bal.update_domains_list(["a.example", "b.example"])
        bal.report_latency("a.example", 0.1)
        bal.report_failure("b.example")

        bal.reset_stats()
        self.assertEqual(bal._domain_rtt, {})
        self.assertEqual(bal._domain_failures, {})


class CfWorkerPoolLatencyTest(unittest.TestCase):
    def test_available_domains_orders_by_lowest_rtt(self) -> None:
        pool = _CfWorkerPool()
        pool._domain_rtt["slow.workers.dev"] = 0.80
        pool._domain_rtt["fast.workers.dev"] = 0.12

        ordered = pool.available_domains([
            "untested.workers.dev",
            "slow.workers.dev",
            "fast.workers.dev",
        ])
        self.assertEqual(ordered, [
            "fast.workers.dev",
            "slow.workers.dev",
            "untested.workers.dev",
        ])


if __name__ == "__main__":
    unittest.main()
