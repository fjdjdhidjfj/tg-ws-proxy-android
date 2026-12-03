"""Android Chaquopy entrypoint for tg-ws-proxy."""
from __future__ import annotations

import asyncio
import base64
import json
import logging
import logging.handlers
import math
import os
import re
import socket
import sys
import threading
import time
from collections import deque
from concurrent.futures import ThreadPoolExecutor
from contextlib import nullcontext
from http.client import HTTPException
from itertools import zip_longest
from typing import Any, Callable, Optional
from urllib.request import Request

from proxy.balancer import balancer
from proxy.bridge import reset_tcp_backoff
from proxy.cf_websocket import reset_cf_timeouts
from proxy.config import (
    CFPROXY_DEFAULT_DOMAINS,
    coerce_domain_list,
    parse_dc_ip_list,
    proxy_config,
)
from proxy.pool import cf_worker_pool, ws_pool
from proxy.stats import stats
from proxy.tg_ws_proxy import _run
from proxy.utils import (
    DC_DEFAULT_IPS,
    DomainCensorFilter,
    build_github_opener,
    create_ssl_context,
    get_link_host,
)

UPDATE_REPO = "v3rtexx/tg-ws-proxy-android"
RELEASES_LATEST_API = f"https://api.github.com/repos/{UPDATE_REPO}/releases/latest"
RELEASES_PAGE_URL = f"https://github.com/{UPDATE_REPO}/releases/latest"

_TEST_DCS = [1, 2, 3, 4, 5, 203]
_NOISY_LOGGERS = ("asyncio", "httpx", "httpcore")
_MIN_LOG_BYTES = 32 * 1024

_lock = threading.Lock()
_log_lock = threading.Lock()
_logging_setup_lock = threading.Lock()
_thread: Optional[threading.Thread] = None
_loop: Optional[asyncio.AbstractEventLoop] = None
_stop_event: Optional[asyncio.Event] = None
_last_error: str = ""
_log_buffer: deque[str] = deque(maxlen=400)
_logging_configured = False
_logging_enabled = True
_verbose = False
_log_max_bytes = 5 * 1024 * 1024
_file_handler: Optional[logging.handlers.RotatingFileHandler] = None
_log = logging.getLogger("tg-ws-android")


class _RingLogHandler(logging.Handler):
    def emit(self, record: logging.LogRecord) -> None:
        if not _logging_enabled:
            return
        try:
            formatted = self.format(record)
            with _log_lock:
                _log_buffer.append(formatted)
        except Exception:
            pass


def _apply_log_levels() -> None:
    logging.getLogger().setLevel(logging.DEBUG if _verbose else logging.INFO)
    for noisy in _NOISY_LOGGERS:
        logging.getLogger(noisy).setLevel(logging.WARNING)


def _setup_logging() -> None:
    global _logging_configured, _file_handler
    with _logging_setup_lock:
        if _logging_configured:
            if _file_handler is not None:
                _file_handler.maxBytes = _log_max_bytes
            return
        fmt = logging.Formatter("%(asctime)s %(levelname)-5s [%(name)s] %(message)s", datefmt="%H:%M:%S")
        censor = DomainCensorFilter()

        ring_handler = _RingLogHandler()
        ring_handler.setFormatter(fmt)
        ring_handler.addFilter(censor)

        stream_handler = logging.StreamHandler(sys.stdout)
        stream_handler.setFormatter(fmt)
        stream_handler.addFilter(censor)

        root = logging.getLogger()
        root.addHandler(ring_handler)
        root.addHandler(stream_handler)

        try:
            from com.chaquo.python import Python
        except ImportError:
            Python = None

        if Python is not None:
            try:
                log_dir = str(Python.getPlatform().getApplication().getFilesDir())
                log_path = os.path.join(log_dir, "proxy.log")
                if os.path.exists(log_path):
                    with open(log_path, "r", encoding="utf-8", errors="replace") as f:
                        lines = [line.rstrip("\n") for line in deque(f, maxlen=200)]
                    with _log_lock:
                        _log_buffer.extend(lines)
                fh = logging.handlers.RotatingFileHandler(
                    log_path, maxBytes=_log_max_bytes, backupCount=1, encoding="utf-8"
                )
                fh.setFormatter(fmt)
                fh.addFilter(censor)
                root.addHandler(fh)
                _file_handler = fh
            except Exception as exc:
                _log.warning("Failed to configure file logging: %r", exc)
        _apply_log_levels()
        _logging_configured = True


def set_verbose(verbose: bool) -> None:
    """Enable or disable verbose (DEBUG) logging."""
    global _verbose
    _verbose = bool(verbose)
    _apply_log_levels()


def set_logging_enabled(enabled: bool) -> None:
    """Enable or disable Python and native log capture."""
    global _logging_enabled
    _logging_enabled = bool(enabled)
    logging.disable(logging.NOTSET if _logging_enabled else logging.CRITICAL)


def append_native_log(level: str, message: str) -> None:
    """Append an Android service/network event into the Python debug log stream."""
    if not _logging_enabled:
        return
    _setup_logging()
    lvl = getattr(logging, level.upper(), logging.INFO)
    _log.log(lvl, "%s", message)


def clear_logs() -> None:
    with _log_lock:
        _log_buffer.clear()


async def _reset_network_state(reason: str) -> None:
    _log.warning("Resetting proxy pools & backoff (%s)", reason)
    reset_tcp_backoff()
    reset_cf_timeouts()
    balancer.reset_stats()
    ws_pool.reset()
    cf_worker_pool.reset()
    try:
        await ws_pool.warmup()
        await cf_worker_pool.warmup()
    except Exception as exc:
        _log.warning("Pool warmup after reset failed: %r", exc)


def on_network_change(reason: str = "network_change") -> bool:
    """Reset stale sockets and backoffs when Android network state changes."""
    with _lock:
        loop = _loop
        ev = _stop_event
    if loop is None or loop.is_closed() or (ev is not None and ev.is_set()):
        return False

    def _schedule() -> None:
        asyncio.create_task(_reset_network_state(reason))

    try:
        loop.call_soon_threadsafe(_schedule)
        return True
    except RuntimeError:
        return False


def _parse_domain_list(raw: str) -> list[str]:
    cleaned: list[str] = []
    for token in (raw or "").replace(",", " ").replace(";", " ").split():
        item = token.strip()
        if "://" in item:
            item = item.split("://", 1)[1]
        item = item.split("/", 1)[0].strip()
        if item:
            cleaned.append(item)
    return coerce_domain_list(cleaned)


def _parse_worker_domains(raw: str) -> list[str]:
    return _parse_domain_list(raw)


def start_proxy(
    host: str = "127.0.0.1",
    port: int = 1443,
    secret: str = "",
    dc_ips: str = "2:149.154.167.220,4:149.154.167.220",
    fake_tls_domain: str = "",
    cf_worker_domains: str = "",
    fallback_cfproxy: bool = True,
    cfproxy_h2_media: bool = True,
    cfproxy_user_domain_enabled: Optional[bool] = None,
    cfproxy_user_domains: str = "",
    cf_worker_enabled: Optional[bool] = None,
    disable_secure: bool = False,
    buf_kb: int = 256,
    pool_size: int = 4,
    log_max_mb: float = 5.0,
    verbose: Optional[bool] = None,
) -> str:
    """Configure and start tg-ws-proxy in a background thread. Returns active 32-hex secret."""
    global _thread, _loop, _stop_event, _last_error, _log_max_bytes

    clean_host = (host or "").strip() or "127.0.0.1"
    try:
        socket.inet_pton(socket.AF_INET, clean_host)
    except OSError as exc:
        raise ValueError(f"Invalid IPv4 host: {clean_host}") from exc

    port = int(port)
    if not (1 <= port <= 65535):
        raise ValueError("Port must be between 1 and 65535")

    secret_hex = (secret or "").strip().lower()
    if not secret_hex:
        secret_hex = os.urandom(16).hex()
    elif len(secret_hex) != 32:
        raise ValueError("Secret must be exactly 32 hex characters")
    else:
        raw_secret = bytes.fromhex(secret_hex)
        if len(raw_secret) != 16:
            raise ValueError("Secret must be exactly 32 hex characters")

    log_max_mb_val = float(log_max_mb)
    if not math.isfinite(log_max_mb_val) or log_max_mb_val <= 0:
        raise ValueError("log_max_mb must be a finite number greater than 0")
    log_max_bytes = max(_MIN_LOG_BYTES, int(log_max_mb_val * 1024 * 1024))

    dc_list = [item.strip() for item in (dc_ips or "").replace("\n", ",").split(",") if item.strip()]
    dc_redirects = parse_dc_ip_list(dc_list)

    parsed_user_domains = _parse_domain_list(cfproxy_user_domains)
    if cfproxy_user_domain_enabled is False:
        parsed_user_domains = []

    parsed_worker_domains = _parse_domain_list(cf_worker_domains)
    if cf_worker_enabled is False:
        parsed_worker_domains = []

    buf_size_bytes = max(4, int(buf_kb)) * 1024
    pool_size_val = max(0, int(pool_size))

    stop_proxy()
    _log_max_bytes = log_max_bytes
    if verbose is not None:
        set_verbose(bool(verbose))
    _setup_logging()

    with _lock:
        _last_error = ""
        proxy_config.host = clean_host
        proxy_config.port = port
        proxy_config.secret = secret_hex
        proxy_config.dc_redirects = dc_redirects
        proxy_config.fake_tls_domain = (fake_tls_domain or "").strip()
        proxy_config.fallback_cfproxy = bool(fallback_cfproxy)
        proxy_config.cfproxy_h2_media = bool(cfproxy_h2_media)
        proxy_config.disable_secure = bool(disable_secure)
        proxy_config.cfproxy_user_domains = parsed_user_domains
        proxy_config.cfproxy_worker_domains = parsed_worker_domains
        proxy_config.buffer_size = buf_size_bytes
        proxy_config.pool_size = pool_size_val

        ready = threading.Event()

        async def _sleep_watchdog(stop_ev: asyncio.Event) -> None:
            last_wall = time.time()
            last_mono = time.monotonic()
            while not stop_ev.is_set():
                await asyncio.sleep(5.0)
                now_wall = time.time()
                now_mono = time.monotonic()
                drift = (now_wall - last_wall) - (now_mono - last_mono)
                last_wall, last_mono = now_wall, now_mono
                if drift > 15.0:
                    await _reset_network_state(f"doze_wake (+{drift:.0f}s)")

        async def _runner() -> None:
            global _loop, _stop_event
            loop = asyncio.get_running_loop()
            stop_ev = asyncio.Event()
            with _lock:
                _loop = loop
                _stop_event = stop_ev
            ready.set()
            watchdog = asyncio.create_task(_sleep_watchdog(stop_ev))
            try:
                await _run(stop_ev)
            finally:
                watchdog.cancel()
                try:
                    await watchdog
                except asyncio.CancelledError:
                    pass

        def _thread_main() -> None:
            global _last_error, _loop, _stop_event
            try:
                _log.info("Starting proxy loop on %s:%d", proxy_config.host, proxy_config.port)
                asyncio.run(_runner())
            except Exception as exc:
                err_msg = f"{type(exc).__name__}: {exc}"
                with _lock:
                    _last_error = err_msg
                logging.getLogger("tg-mtproto-proxy").exception("Proxy crashed")
            finally:
                with _lock:
                    last_err = _last_error
                    _loop = None
                    _stop_event = None
                _log.info("Proxy loop exited (error=%r)", last_err or None)
                ready.set()

        _thread = threading.Thread(target=_thread_main, name="tg-ws-proxy", daemon=True)
        _thread.start()

    ready.wait(timeout=5.0)
    with _lock:
        err = _last_error
    if err:
        raise RuntimeError(err)
    return secret_hex


def stop_proxy() -> None:
    """Signal the running proxy to stop and wait briefly for its thread."""
    global _thread
    with _lock:
        loop = _loop
        ev = _stop_event
        thread = _thread
        if loop is not None and ev is not None and not loop.is_closed():
            loop.call_soon_threadsafe(ev.set)
        _thread = None
    if thread is not None and thread.is_alive():
        thread.join(timeout=3.0)
        if thread.is_alive():
            _log.warning("Proxy thread did not exit within 3s")


def is_running() -> bool:
    with _lock:
        thread = _thread
    return thread is not None and thread.is_alive()


def get_status() -> str:
    with _lock:
        err = _last_error
        thread = _thread
    if err:
        return f"error: {err}"
    if thread is None or not thread.is_alive():
        return "stopped"
    return stats.summary()


def get_logs() -> str:
    with _log_lock:
        return "\n".join(_log_buffer)


def build_tg_link(host: str, port: int, secret: str, fake_tls_domain: str = "") -> str:
    clean_host = (host or "").strip() or "127.0.0.1"
    link_host = get_link_host(clean_host) or "127.0.0.1"
    clean_domain = (fake_tls_domain or "").strip()
    if clean_domain:
        full_secret = "ee" + secret + clean_domain.encode("utf-8").hex()
    else:
        full_secret = "dd" + secret
    return f"tg://proxy?server={link_host}&port={port}&secret={full_secret}"


def _probe_connectivity_case(
    case: tuple[int, str, str, str, str],
    port: int,
    ctx: Any,
    secure: bool,
) -> dict[str, Any]:
    dc, connect_host, sni_host, req_host, path = case
    try:
        with socket.create_connection((connect_host, port), timeout=5) as raw:
            connection = (
                ctx.wrap_socket(raw, server_hostname=sni_host)
                if secure
                else nullcontext(raw)
            )
            with connection as ssock:
                ws_key = base64.b64encode(os.urandom(16)).decode()
                req = (
                    f"GET {path} HTTP/1.1\r\n"
                    f"Host: {req_host}\r\n"
                    f"Upgrade: websocket\r\n"
                    f"Connection: Upgrade\r\n"
                    f"Sec-WebSocket-Key: {ws_key}\r\n"
                    f"Sec-WebSocket-Version: 13\r\n"
                    f"Sec-WebSocket-Protocol: binary\r\n"
                    f"\r\n"
                ).encode()
                ssock.sendall(req)
                ssock.settimeout(5)
                buf = b""
                while b"\r\n\r\n" not in buf:
                    chunk = ssock.recv(512)
                    if not chunk:
                        break
                    buf += chunk
                first = buf.decode("utf-8", errors="replace").split("\r\n")[0]
                if "101" in first:
                    return {"dc": dc, "ok": True, "error_code": "", "error": ""}
                if not first:
                    return {"dc": dc, "ok": False, "error_code": "no_response", "error": ""}
                err = first[:60] if len(first) > 60 else first
                return {"dc": dc, "ok": False, "error_code": "error", "error": err}
    except socket.timeout:
        return {"dc": dc, "ok": False, "error_code": "timeout", "error": "timeout"}
    except OSError as exc:
        msg = str(exc)
        err = msg[:60] if len(msg) > 60 else msg
        return {
            "dc": dc,
            "ok": False,
            "error_code": "error",
            "error": err or type(exc).__name__,
        }


def _run_connectivity_test(
    cases: list[tuple[int, str, str, str, str]],
    *,
    secure: bool = True,
) -> list[dict[str, Any]]:
    ctx = create_ssl_context() if secure else None
    port = 443 if secure else 80
    with ThreadPoolExecutor(max_workers=6) as executor:
        futures = [
            executor.submit(_probe_connectivity_case, case, port, ctx, secure)
            for case in cases
        ]
        return [f.result() for f in futures]


def _run_cfproxy_connectivity_test(domain: str, *, secure: bool = True) -> list[dict[str, Any]]:
    cases = []
    for dc in _TEST_DCS:
        host = f"kws{dc}.{domain}"
        cases.append((dc, host, host, host, "/apiws"))
    return _run_connectivity_test(cases, secure=secure)


def _run_cfworker_connectivity_test(domain: str, *, secure: bool = True) -> list[dict[str, Any]]:
    cases = []
    for dc in _TEST_DCS:
        dst = DC_DEFAULT_IPS[dc]
        path = f"/apiws?dst={dst}&dc={dc}&media=0"
        cases.append((dc, domain, domain, domain, path))
    return _run_connectivity_test(cases, secure=secure)


def _test_multi_domains(
    domains: list[str],
    probe_fn: Callable[..., list[dict[str, Any]]],
    *,
    secure: bool,
) -> str:
    domain_results = []
    for domain in domains:
        dcs = probe_fn(domain, secure=secure)
        domain_results.append({
            "domain": domain,
            "ok_count": sum(1 for item in dcs if item["ok"]),
            "dcs": dcs,
        })
    return json.dumps({
        "mode": "multi",
        "total": len(_TEST_DCS),
        "domains": domain_results,
    })


def test_cfproxy(
    user_domains: str = "",
    use_user_domains: bool = False,
    disable_secure: bool = False,
) -> str:
    """Test CF-Proxy WebSocket connectivity across DCs and return a JSON string."""
    secure = not bool(disable_secure)
    if use_user_domains:
        return _test_multi_domains(
            _parse_domain_list(user_domains),
            _run_cfproxy_connectivity_test,
            secure=secure,
        )

    domains = list(balancer.domains) or list(CFPROXY_DEFAULT_DOMAINS)
    merged: dict[int, dict[str, Any]] = {}
    best_domain = ""
    best_ok_count = 0
    for domain in reversed(domains):
        dcs = _run_cfproxy_connectivity_test(domain, secure=secure)
        if all(item["ok"] for item in dcs):
            return json.dumps({
                "mode": "auto",
                "total": len(_TEST_DCS),
                "domain": domain,
                "ok_count": len(_TEST_DCS),
                "dcs": dcs,
            })
        ok_count = sum(1 for item in dcs if item["ok"])
        if ok_count > best_ok_count:
            best_ok_count = ok_count
            best_domain = domain
        for item in dcs:
            dc = item["dc"]
            if item["ok"] or dc not in merged:
                merged[dc] = item

    final_dcs = [merged[dc] for dc in _TEST_DCS if dc in merged]
    return json.dumps({
        "mode": "auto",
        "total": len(_TEST_DCS),
        "domain": best_domain,
        "ok_count": sum(1 for item in final_dcs if item["ok"]),
        "dcs": final_dcs,
    })


def test_cfworker(worker_domains: str, disable_secure: bool = False) -> str:
    """Test CF-Worker WebSocket connectivity across DCs and return a JSON string."""
    return _test_multi_domains(
        _parse_domain_list(worker_domains),
        _run_cfworker_connectivity_test,
        secure=not bool(disable_secure),
    )


def get_releases_page_url() -> str:
    return RELEASES_PAGE_URL


def _parse_version_tuple(s: str) -> tuple[int, ...]:
    parts = []
    for part in (s or "").strip().lstrip("vV").split("."):
        match = re.match(r"\d+", part)
        parts.append(int(match[0]) if match else 0)
    return tuple(parts)


def _version_gt(a: str, b: str) -> bool:
    for x, y in zip_longest(_parse_version_tuple(a), _parse_version_tuple(b), fillvalue=0):
        if x != y:
            return x > y
    return False


_KNOWN_ABIS = ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")


def _name_has_abi(name_lower: str, abi_lower: str) -> bool:
    return bool(re.search(rf"(?<![a-z0-9]){re.escape(abi_lower)}(?![a-z0-9_])", name_lower))


def _select_apk_asset(assets: Any, supported_abis: str = "") -> tuple[str, str, int]:
    if not isinstance(assets, list):
        return "", "", 0

    candidates: list[tuple[str, str, int]] = []
    for asset in assets:
        if not isinstance(asset, dict):
            continue
        name = asset.get("name")
        url = asset.get("browser_download_url")
        if not isinstance(name, str) or not isinstance(url, str):
            continue
        if not name.lower().endswith(".apk") or not url.startswith("https://"):
            continue
        raw_size = asset.get("size")
        size = raw_size if isinstance(raw_size, int) and not isinstance(raw_size, bool) and raw_size > 0 else 0
        candidates.append((url, name, size))

    if not candidates:
        return "", "", 0

    abis = [item.strip().lower() for item in (supported_abis or "").split(",") if item.strip()]
    for abi in abis:
        for url, name, size in candidates:
            if _name_has_abi(name.lower(), abi):
                return url, name, size

    for url, name, size in candidates:
        if "universal" in name.lower():
            return url, name, size

    for url, name, size in candidates:
        name_lower = name.lower()
        if not any(_name_has_abi(name_lower, known) for known in _KNOWN_ABIS):
            return url, name, size

    return "", "", 0


def check_github_update(current_version: str, timeout: float = 12.0, supported_abis: str = "") -> str:
    """Check GitHub Releases for a newer version and return a JSON string."""
    req = Request(
        RELEASES_LATEST_API,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": "tg-ws-proxy-android-update-check",
        },
    )
    try:
        with build_github_opener().open(req, timeout=timeout) as resp:
            data = json.load(resp)
        if not isinstance(data, dict) or not isinstance(data.get("tag_name"), str):
            raise ValueError("Invalid release from GitHub")
        latest = data["tag_name"].strip().lstrip("vV")
        if not latest or not latest[0].isdigit():
            raise ValueError("Invalid release version from GitHub")
        html_url = data.get("html_url")
        if not isinstance(html_url, str) or not html_url:
            html_url = RELEASES_PAGE_URL
        apk_url, apk_name, apk_size = _select_apk_asset(data.get("assets"), supported_abis)
        return json.dumps({
            "checked": True,
            "current": current_version,
            "latest": latest,
            "has_update": _version_gt(latest, current_version),
            "ahead_of_release": _version_gt(current_version, latest),
            "html_url": html_url,
            "apk_url": apk_url,
            "apk_name": apk_name,
            "apk_size": apk_size,
            "error": "",
        })
    except (OSError, ValueError, HTTPException) as exc:
        return json.dumps({
            "checked": False,
            "current": current_version,
            "latest": "",
            "has_update": False,
            "ahead_of_release": False,
            "html_url": RELEASES_PAGE_URL,
            "apk_url": "",
            "apk_name": "",
            "apk_size": 0,
            "error": str(exc) or type(exc).__name__,
        })
