"""Android Chaquopy entrypoint for tg-ws-proxy."""
from __future__ import annotations

import asyncio
import logging
import logging.handlers
import os
import sys
import threading
import time
from collections import deque
from typing import Optional

from proxy.balancer import balancer
from proxy.bridge import reset_tcp_backoff
from proxy.cf_websocket import reset_cf_timeouts
from proxy.config import parse_dc_ip_list, proxy_config
from proxy.pool import cf_worker_pool, ws_pool
from proxy.stats import stats
from proxy.tg_ws_proxy import _run
from proxy.utils import DomainCensorFilter

_lock = threading.Lock()
_thread: Optional[threading.Thread] = None
_loop: Optional[asyncio.AbstractEventLoop] = None
_stop_event: Optional[asyncio.Event] = None
_last_error: str = ""
_log_buffer: deque[str] = deque(maxlen=400)
_logging_configured = False
_logging_enabled = True
_log = logging.getLogger("tg-ws-android")


class _RingLogHandler(logging.Handler):
    def emit(self, record: logging.LogRecord) -> None:
        if not _logging_enabled:
            return
        try:
            _log_buffer.append(self.format(record))
        except Exception:
            pass


def _setup_logging() -> None:
    global _logging_configured
    if _logging_configured:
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
    root.setLevel(logging.DEBUG)
    root.addHandler(ring_handler)
    root.addHandler(stream_handler)

    try:
        from com.chaquo.python import Python
        log_dir = str(Python.getPlatform().getApplication().getFilesDir())
        log_path = os.path.join(log_dir, "proxy.log")
        if os.path.exists(log_path):
            with open(log_path, "r", encoding="utf-8", errors="replace") as f:
                _log_buffer.extend(line.rstrip("\n") for line in deque(f, maxlen=200))
        fh = logging.handlers.RotatingFileHandler(
            log_path, maxBytes=512 * 1024, backupCount=1, encoding="utf-8"
        )
        fh.setFormatter(fmt)
        fh.addFilter(censor)
        root.addHandler(fh)
    except Exception:
        pass
    for noisy in ("asyncio", "httpx", "httpcore"):
        logging.getLogger(noisy).setLevel(logging.WARNING)
    _logging_configured = True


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


def start_proxy(
    host: str = "127.0.0.1",
    port: int = 1443,
    secret: str = "",
    dc_ips: str = "2:149.154.167.220,4:149.154.167.220",
    fake_tls_domain: str = "",
) -> str:
    """Configure and start tg-ws-proxy in a background thread. Returns active 32-hex secret."""
    global _thread, _loop, _stop_event, _last_error

    if not (1 <= port <= 65535):
        raise ValueError("Port must be between 1 and 65535")

    secret_hex = secret.strip().lower()
    if not secret_hex:
        secret_hex = os.urandom(16).hex()
    elif len(secret_hex) != 32:
        raise ValueError("Secret must be exactly 32 hex characters")
    else:
        bytes.fromhex(secret_hex)

    dc_list = [item.strip() for item in dc_ips.replace("\n", ",").split(",") if item.strip()]
    dc_redirects = parse_dc_ip_list(dc_list)

    stop_proxy()
    _setup_logging()

    with _lock:
        _last_error = ""
        proxy_config.host = host.strip() or "127.0.0.1"
        proxy_config.port = port
        proxy_config.secret = secret_hex
        proxy_config.dc_redirects = dc_redirects
        proxy_config.fake_tls_domain = fake_tls_domain.strip()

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
            _loop = asyncio.get_running_loop()
            _stop_event = asyncio.Event()
            ready.set()
            watchdog = asyncio.create_task(_sleep_watchdog(_stop_event))
            try:
                await _run(_stop_event)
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
                _last_error = f"{type(exc).__name__}: {exc}"
                logging.getLogger("tg-mtproto-proxy").exception("Proxy crashed")
            finally:
                _log.info("Proxy loop exited (error=%r)", _last_error or None)
                _loop = None
                _stop_event = None
                ready.set()

        _thread = threading.Thread(target=_thread_main, name="tg-ws-proxy", daemon=True)
        _thread.start()

    ready.wait(timeout=5.0)
    if _last_error:
        raise RuntimeError(_last_error)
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
    return _thread is not None and _thread.is_alive()


def get_status() -> str:
    if _last_error:
        return f"error: {_last_error}"
    if not is_running():
        return "stopped"
    return stats.summary()


def get_logs() -> str:
    return "\n".join(_log_buffer)


def build_tg_link(host: str, port: int, secret: str, fake_tls_domain: str = "") -> str:
    clean_domain = fake_tls_domain.strip()
    if clean_domain:
        full_secret = "ee" + secret + clean_domain.encode("utf-8").hex()
    else:
        full_secret = "dd" + secret
    return f"tg://proxy?server={host}&port={port}&secret={full_secret}"
