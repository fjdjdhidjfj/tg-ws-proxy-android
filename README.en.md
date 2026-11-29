[Русский](./README.md) • **English**

# TG WS Proxy (Android)

Local MTProto WebSocket proxy for Telegram on Android, porting [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) via Chaquopy (Python 3.11).

## Usage

1. Download the latest APK from [Releases](https://github.com/fjdjdhidjfj/tg-ws-proxy-android/releases/latest) (also works with [Obtainium](https://github.com/ImranR98/Obtainium)) and install it (Android 7.0+, `arm64-v8a` / `x86_64`).
2. Open **TG WS Proxy** and tap **Start Proxy**.
3. Tap **Connect in Telegram** (or copy the `tg://proxy` link for `127.0.0.1:1443`).

Port, `secret`, `DC:IP` mappings, and Fake-TLS domain can be configured in the app before starting. On devices with aggressive background killers (Vivo, Xiaomi, Samsung, etc.), allow unrestricted battery usage and lock the app in recents.

## Changes vs. upstream

* Android wrapper (Kotlin, `MainActivity` + `ProxyService`) around `tg-ws-proxy` v1.12.0.
* `proxy/tg_ws_proxy.py` catches `ws.send_init` failures on pooled connections and falls back instead of dropping the connection handler.

## Build & Tests

Requirements: JDK 17, Android SDK (`compileSdk = 35`), Python 3.11, Gradle 8.9+.

```bash
gradle assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`.

```bash
python -m unittest discover -s tests -v
```

## License

MIT ([LICENSE](./LICENSE)). Based on [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy).
