**Русский** • [English](./README.en.md)

# TG WS Proxy (Android)

Локальный MTProto WebSocket-прокси для Telegram на Android — порт [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) на базе Chaquopy (Python 3.11).

## Использование

1. Скачайте последний APK из [Releases](https://github.com/fjdjdhidjfj/tg-ws-proxy-android/releases/latest) (можно также подключить через [Obtainium](https://github.com/ImranR98/Obtainium)) и установите на устройство (Android 7.0+, `arm64-v8a` / `x86_64`).
2. Откройте **TG WS Proxy** и нажмите **Start Proxy**.
3. Нажмите **Connect in Telegram** (или скопируйте `tg://proxy`-ссылку для `127.0.0.1:1443`).

Порт, `secret`, `DC:IP` и Fake-TLS домен можно задать в интерфейсе до запуска. На прошивках с жёстким энергосбережением (Vivo, Xiaomi, Samsung и др.) разрешите фоновую работу без ограничений в настройках батареи и закрепите приложение в недавних.

## Отличия от upstream

* Android-оболочка (Kotlin, `MainActivity` + `ProxyService`) поверх Python-моста `tg-ws-proxy` v1.12.0.
* В `proxy/tg_ws_proxy.py` добавлен перехват ошибки `ws.send_init` при взятии соединения из пула с автоматическим переходом на fallback вместо падения обработчика.

## Сборка и тесты

Требования: JDK 17, Android SDK (`compileSdk = 35`), Python 3.11, Gradle 8.9+.

```bash
gradle assembleDebug
```

Готовый APK собирается в `app/build/outputs/apk/debug/app-debug.apk`.

```bash
python -m unittest discover -s tests -v
```

## Лицензия

MIT ([LICENSE](./LICENSE)). Основано на [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy).
