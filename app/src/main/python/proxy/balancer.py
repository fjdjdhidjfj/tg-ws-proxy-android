import random
from collections import Counter

from typing import Dict, List, Iterator 


class _Balancer:
    def __init__(self):
        self.domains: List[str] = []
        self._dc_to_domain: Dict[int, str] = {}
        self._domain_rtt: Dict[str, float] = {}
        self._domain_failures: Dict[str, int] = {}

    def update_domains_list(self, domains_list: List[str]) -> None:
        if Counter(self.domains) == Counter(domains_list):
            return

        self.domains = domains_list[:]
        known = set(self.domains)
        self._domain_rtt = {d: rtt for d, rtt in self._domain_rtt.items() if d in known}
        self._domain_failures = {d: c for d, c in self._domain_failures.items() if d in known}

        self._dc_to_domain = {
            dc_id: self._pick_initial_domain()
            for dc_id in (1, 2, 3, 4, 5, 203)
        } if self.domains else {}

    def _pick_initial_domain(self) -> str:
        tested = [d for d in self.domains if d in self._domain_rtt and not self._domain_failures.get(d)]
        if tested:
            return min(tested, key=lambda d: self._domain_rtt[d])
        return random.choice(self.domains)

    def report_latency(self, domain: str, rtt_seconds: float) -> None:
        if not domain or rtt_seconds < 0:
            return
        prev = self._domain_rtt.get(domain)
        self._domain_rtt[domain] = rtt_seconds if prev is None else (0.7 * prev + 0.3 * rtt_seconds)
        self._domain_failures.pop(domain, None)

    def report_failure(self, domain: str) -> None:
        if not domain:
            return
        self._domain_failures[domain] = self._domain_failures.get(domain, 0) + 1

    def reset_stats(self) -> None:
        self._domain_rtt.clear()
        self._domain_failures.clear()

    def update_domain_for_dc(self, dc_id: int, domain: str) -> bool:
        if self._dc_to_domain.get(dc_id) == domain:
            return False

        self._dc_to_domain[dc_id] = domain
        return True

    def get_domains_for_dc(self, dc_id: int) -> Iterator[str]:
        current_domain = self._dc_to_domain.get(dc_id)
        candidates = self.domains[:]
        random.shuffle(candidates)

        healthy_rtts = [
            self._domain_rtt[d]
            for d in candidates
            if self._domain_failures.get(d, 0) == 0 and d in self._domain_rtt
        ]
        fastest_rtt = min(healthy_rtts) if healthy_rtts else None

        def _sort_key(domain: str):
            failures = self._domain_failures.get(domain, 0)
            untested = domain not in self._domain_rtt
            rtt = self._domain_rtt.get(domain, 0.0)
            is_sticky = (
                domain == current_domain
                and failures == 0
                and (
                    fastest_rtt is None
                    or (not untested and fastest_rtt >= rtt * 0.8)
                )
            )
            return (failures > 0, failures, 0 if is_sticky else 1, untested, rtt)

        candidates.sort(key=_sort_key)
        for domain in candidates:
            yield domain


balancer = _Balancer()
