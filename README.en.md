<div align="center">

<img src=".github/images/logo.svg" width="96" height="96" alt="TG WS Proxy logo" />

# TG WS Proxy (Android)

[Русский](README.md) | **English**

[![Release](https://img.shields.io/github/v/release/v3rtexx/tg-ws-proxy-android?style=flat)](https://github.com/v3rtexx/tg-ws-proxy-android/releases/latest)
[![Build](https://github.com/v3rtexx/tg-ws-proxy-android/actions/workflows/build-apk.yml/badge.svg)](https://github.com/v3rtexx/tg-ws-proxy-android/actions/workflows/build-apk.yml)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-0D9488?style=flat)](https://github.com/v3rtexx/tg-ws-proxy-android/releases/latest)
[![License](https://img.shields.io/github/license/v3rtexx/tg-ws-proxy-android?style=flat)](LICENSE)

</div>

Local MTProto WebSocket proxy for Telegram on Android. Runs the Python bridge from [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) directly on the device via Chaquopy without third-party servers, root, or a system VPN profile.

<p align="center">
  <img src=".github/images/screenshot-app.jpg" width="240" alt="TG WS Proxy main screen" />
  <img src=".github/images/screenshot-connect.jpg" width="240" alt="Adding proxy in Telegram" />
  <img src=".github/images/screenshot-connected.jpg" width="240" alt="Connected proxy in Telegram" />
</p>

## Why not a VPN or public MTProto

| Feature | TG WS Proxy | System VPN | Public MTProto |
| :--- | :--- | :--- | :--- |
| Third-party server | None | Required | Required |
| System VPN slot | Free (works alongside another VPN) | Occupied | Free |
| Other apps traffic | Untouched | Routed through VPN | Untouched |
| Where the bridge runs | Locally on `127.0.0.1` | Remote server | Someone else's server |

## Download

Release APKs and `sha256sum.txt` are available in [Releases](https://github.com/v3rtexx/tg-ws-proxy-android/releases/latest). The app checks GitHub Releases on startup, and you can also track updates in [Obtainium](https://github.com/ImranR98/Obtainium) via `https://github.com/v3rtexx/tg-ws-proxy-android`.

Most modern phones use `arm64-v8a`.

| File | ABI | Target devices |
| :--- | :--- | :--- |
| `tg-ws-proxy-*-arm64-v8a-release.apk` | `arm64-v8a` | Most modern Android phones |
| `tg-ws-proxy-*-x86_64-release.apk` | `x86_64` | x86_64 emulators and tablets |
| `tg-ws-proxy-*-universal-release.apk` | `arm64-v8a` + `x86_64` | Universal APK if unsure about ABI |

## Usage

1. Install the APK (allow installation from unknown sources if prompted).
2. Open **TG WS Proxy**, grant notification permission, and tap **Allow Background Mode** if shown to disable battery optimization so the OS does not kill the proxy.
3. Tap **Start Proxy**, then **Connect in TG** (or **Copy Link** for third-party clients like Nekogram or Telegram X).

Before starting, you can adjust any of the four settings groups:
- MTProto Connection: `Host` (`127.0.0.1` by default), `Port` (`1443`), 32-hex `Secret` with regenerate button, `DC IP Overrides`, and `Fake TLS Domain`.
- Cloudflare Proxy & Cloudflare Worker: CF proxy toggle, HTTP/2 media multiplexing, custom domains, and built-in **Test** buttons to check Telegram DC reachability.
- Logs & Performance: verbose logging, disable TLS for CF, buffer size, WebSocket pool size, and max log file size.
- Interface & Updates: language (`Auto`, `English`, `Русский`), theme (`Auto`, `Dark`, `Light`), and GitHub update checks.

## How it works

```text
Telegram (Android) -> MTProto Proxy (127.0.0.1:1443) -> WebSocket (TLS) -> Telegram DC
```

If direct WebSocket connections fail, the proxy falls back to Cloudflare/HTTP2/TCP. MTProto end-to-end encryption stays intact between Telegram and its DCs: Cloudflare or a CF Worker only sees the connection to the DC, not your messages. Connection pools and backoffs reset on network switches and Doze wakeups.

## FAQ & Limitations

### Does it require root or a VPN?
No. It only runs a local MTProto proxy for Telegram and does not route traffic from other apps.

### Why is the APK around 30 MB?
It bundles an embedded Python 3.11 runtime via Chaquopy along with native libraries and dependencies (`certifi`, `httpx[http2]`, `cryptography`). The app does not download code at runtime; everything ships inside the APK.

### Why is there no 32-bit (`armeabi-v7a`) build?
Builds target `arm64-v8a` and `x86_64` only (Android 7.0+, API 24+).

### Proxy stops in the background after 10-60 minutes
OEM battery managers on Vivo, Xiaomi (MIUI/HyperOS), Samsung, and Huawei can still kill background services. Set battery usage to unrestricted in system settings and lock the app in recents.

### Photos or videos fail to load
In `DC IP Overrides`, keep only `4:149.154.167.220` or clear the field completely before starting. If logs show CF errors, run **Test** in the Cloudflare Proxy section.

### High ping on mobile data
Set `Fake TLS Domain` to a reachable domain (for example, `microsoft.com` or `yandex.ru`) and reconnect the proxy.

## Build & Tests

Requirements: JDK 17, Android SDK (`compileSdk = 35`), Python 3.11, Gradle 8.9+ on `PATH`.

```bash
python -m unittest discover -s tests -v
gradle assembleDebug
```

For a signed `release` build, create `keystore.properties` in the project root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or set `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` as environment variables, then run:

```bash
gradle assembleRelease
```

## Security & Signing

GitHub Actions builds official APKs with no analytics or tracking SDKs (`allowBackup="false"`, `dependenciesInfo { includeInApk = false }`) and signs them with the same release certificate.

SHA-256 certificate fingerprint: `B4:21:10:12:AC:D4:BE:46:DD:DF:87:69:A8:FC:4E:98:CD:B4:BA:E6:02:BD:2A:49:CB:52:00:D8:26:1F:95:F0`

See [SECURITY.md](SECURITY.md) for the security policy.

## License

MIT ([LICENSE](LICENSE)). Based on [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) (core v1.12.0).
