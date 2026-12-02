<div align="center">

<img src=".github/images/logo.svg" width="96" height="96" alt="TG WS Proxy logo" />

# TG WS Proxy (Android)

**Русский** | [English](README.en.md)

[![Release](https://img.shields.io/github/v/release/v3rtexx/tg-ws-proxy-android?style=flat)](https://github.com/v3rtexx/tg-ws-proxy-android/releases/latest)
[![Build](https://github.com/v3rtexx/tg-ws-proxy-android/actions/workflows/build-apk.yml/badge.svg)](https://github.com/v3rtexx/tg-ws-proxy-android/actions/workflows/build-apk.yml)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-0D9488?style=flat)](https://github.com/v3rtexx/tg-ws-proxy-android/releases/latest)
[![License](https://img.shields.io/github/license/v3rtexx/tg-ws-proxy-android?style=flat)](LICENSE)

</div>

Локальный MTProto WebSocket-прокси для Telegram на Android. Запускает Python-мост из [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) прямо на телефоне через Chaquopy без сторонних серверов, root и VPN-профиля.

<p align="center">
  <img src=".github/images/screenshot-app.jpg" width="240" alt="Главный экран TG WS Proxy" />
  <img src=".github/images/screenshot-connect.jpg" width="240" alt="Подключение прокси в Telegram" />
  <img src=".github/images/screenshot-connected.jpg" width="240" alt="Статус подключения в Telegram" />
</p>

## Чем отличается от VPN и обычного MTProto

| Параметр | TG WS Proxy | Системный VPN | Сторонний MTProto |
| :--- | :--- | :--- | :--- |
| Сторонний сервер | Не нужен | Нужен | Нужен |
| Слот системного VPN | Свободен (можно держать другой VPN) | Занят | Свободен |
| Трафик других приложений | Не затрагивает | Гонит всё через VPN | Не затрагивает |
| Где работает мост | Локально на `127.0.0.1` | На сервере | На чужом сервере |

## Скачать

Актуальные сборки и контрольные суммы `.sha256` лежат в [Releases](https://github.com/v3rtexx/tg-ws-proxy-android/releases/latest). Для автообновления добавьте репозиторий в [Obtainium](https://github.com/ImranR98/Obtainium) по ссылке `https://github.com/v3rtexx/tg-ws-proxy-android`.

| Файл | Архитектура | Для каких устройств |
| :--- | :--- | :--- |
| `tg-ws-proxy-*-arm64-v8a-release.apk` | `arm64-v8a` | Большинство современных Android-смартфонов |
| `tg-ws-proxy-*-x86_64-release.apk` | `x86_64` | Эмуляторы и планшеты/ПК на x86_64 |
| `tg-ws-proxy-*-universal-release.apk` | `arm64-v8a` + `x86_64` | Универсальный APK, если не знаете архитектуру |

## Использование

1. Установите подходящий APK.
2. Откройте **TG WS Proxy** и разрешите уведомления (при необходимости нажмите **Allow Background Mode**, чтобы открыть системные настройки батареи).
3. Нажмите **Start Proxy**, затем **Connect in TG** (подключит `127.0.0.1:1443`).

Порт (`Listen Port`), 32-символьный `Secret`, `DC IP Overrides` и `Fake TLS Domain (optional)` можно поменять в приложении до запуска.

## Как это работает

```text
Telegram (Android) -> MTProto Proxy (127.0.0.1:1443) -> WebSocket (TLS) -> Telegram DC
```

Если прямое WebSocket-соединение не проходит, прокси переключается на Cloudflare/HTTP2/TCP fallback. При смене сети или выходе из Doze приложение само сбрасывает пулы соединений и бэкоффы.

## FAQ и ограничения

### Нужен ли root или VPN?
Нет. Приложение поднимает локальный MTProto-прокси только для Telegram. Трафик остальных приложений и браузера через него не идёт.

### Почему нет сборки под 32-битные телефоны (`armeabi-v7a`)?
Сборка нацелена на `arm64-v8a` и `x86_64` (Android 7.0+, API 24+).

### Прокси отключается через 10–60 минут в фоне
На Vivo, Xiaomi (MIUI/HyperOS), Samsung и Huawei фоновый менеджер питания часто убивает сервисы даже с уведомлением. Разрешите приложению неограниченную работу в фоне в настройках батареи и закрепите его «замком» в списке недавних.

### Не грузятся фото или видео
В поле `DC IP Overrides` оставьте только `4:149.154.167.220` или полностью очистите его перед запуском.

### Высокий пинг на мобильной сети
Укажите в поле `Fake TLS Domain (optional)` нейтральный или доступный в вашей сети домен (например, `yandex.ru`, `passport.yandex.ru` или `microsoft.com`) и переподключите прокси.

## Сборка и тесты

Требования: JDK 17, Android SDK (`compileSdk = 35`), Python 3.11, установленный в `PATH` Gradle 8.9+.

```bash
python -m unittest discover -s tests -v
gradle assembleDebug
```

Для подписанной `release`-сборки создайте `keystore.properties` в корне проекта (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) или задайте `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS` и `RELEASE_KEY_PASSWORD` в переменных окружения, затем запустите:

```bash
gradle assembleRelease
```

## Безопасность и подпись

Официальные APK собираются в GitHub Actions, не содержат аналитики и трекеров (`allowBackup="false"`, `dependenciesInfo { includeInApk = false }`) и подписываются одним и тем же сертификатом:

- **SHA-256 отпечаток сертификата:** `B4:21:10:12:AC:D4:BE:46:DD:DF:87:69:A8:FC:4E:98:CD:B4:BA:E6:02:BD:2A:49:CB:52:00:D8:26:1F:95:F0`

Подробнее о политике безопасности читайте в [SECURITY.md](SECURITY.md).

## Лицензия

MIT ([LICENSE](LICENSE)). Основано на [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) (ядро v1.12.0).
