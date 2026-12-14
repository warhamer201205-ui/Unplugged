# Unplugged

**[English](#english) · [Русский](#русский)**

[![Latest release](https://img.shields.io/github/v/release/H-IDE4PDA/Unplugged?label=release)](https://github.com/H-IDE4PDA/Unplugged/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/H-IDE4PDA/Unplugged/total)](https://github.com/H-IDE4PDA/Unplugged/releases)

Where did the battery go since you unplugged the phone, and what happens while it charges.

**[⬇ Download the latest APK](https://github.com/H-IDE4PDA/Unplugged/releases/latest)** · Android 12+ ·
package `com.h_ide4pda.unplugged` · GPL-3.0 · made for the 4PDA forum by H_IDE

| Summary | Apps | Where the charge went |
|---|---|---|
| ![Summary](docs/screenshots/summary.jpg) | ![Apps](docs/screenshots/apps.jpg) | ![Where the charge went](docs/screenshots/timeline.jpg) |
| **App details** | **Battery** | **Charging** |
| ![App details](docs/screenshots/app-details.jpg) | ![Battery](docs/screenshots/battery.jpg) | ![Charging](docs/screenshots/charging.jpg) |
| **Settings** | **Access** | |
| ![Settings](docs/screenshots/settings.jpg) | ![Access](docs/screenshots/access.jpg) | |

![Charge chart, full screen](docs/screenshots/chart-expanded.jpg)

![Notification](docs/screenshots/notification.jpg)

## English

The app reads the same battery statistics as Android itself (`dumpsys batterystats`). It has been checked on
vivo phones; other firmware may report the statistics differently.

### Features

- **Since unplugged:** spent percentage and mAh, screen on and screen off separately, time left forecast.
- **Apps:** drain by app in mAh, % of battery or share; system processes on their own screen.
- **Activity:** how long an app kept mobile data active, held wake locks, scanned Bluetooth, used GPS, and how
  often its alarms woke the phone.
- **Where the charge went:** the app's own timeline of level, screen, network and open apps (session, day, week).
- **Own sessions:** the statistics can start again after charging, or from any moment.
- **Charging:** power, current, voltage, temperature, time to the charge limit, capacity estimate, history of 30
  charges with charts.
- **Persistent quiet notification** with a status bar icon.
- **Export / import** of all data as one ZIP file.
- English, Russian, Ukrainian and Polish, following the phone's language.

### Granting access

Android does not give battery statistics to ordinary apps. Two permissions are granted once; root is not needed.
Without them the app cannot show the drain by app.

With [Shizuku](https://shizuku.rikka.app/) and a terminal such as aShell, on the phone:

```
pm grant com.h_ide4pda.unplugged android.permission.DUMP
pm grant com.h_ide4pda.unplugged android.permission.PACKAGE_USAGE_STATS
```

With ADB from a computer:

```
adb shell pm grant com.h_ide4pda.unplugged android.permission.DUMP
adb shell pm grant com.h_ide4pda.unplugged android.permission.PACKAGE_USAGE_STATS
```

The permissions survive a reboot and are removed only with the app.

### Privacy

The app has **no internet permission**: nothing is sent anywhere. There are no ads, analytics or accounts. The
data stays in the app's private folder, system backup is off; it leaves the phone only if you export it yourself.
`QUERY_ALL_PACKAGES` is used to show the names and icons of apps.

### Liability

The app is free and provided "as is", without any warranty. Everyone uses it at their own risk.

## Русский

Куда ушёл заряд с момента отключения от зарядки и что происходит во время зарядки. Приложение читает ту же
статистику батареи, что и сам Android (`dumpsys batterystats`). Проверено на vivo; на других прошивках
статистика может отличаться.

Автор — [H_IDE](https://4pda.to/forum/index.php?showuser=4077878), сделано для форума 4PDA.

### Что умеет

- **С момента снятия:** потраченные проценты и мА·ч, отдельно с включённым и выключенным экраном, прогноз.
- **Приложения:** расход в мА·ч, % батареи или доле; системные процессы — отдельным экраном.
- **Активность:** сколько приложение держало мобильный интернет, не давало уснуть, сканировало Bluetooth,
  пользовалось GPS и как часто будило телефон.
- **Куда ушёл заряд:** своя хронология уровня, экрана, сети и открытых приложений (сессия, сутки, неделя).
- **Свои сессии:** статистику можно начать заново после зарядки или с любого момента.
- **Зарядка:** мощность, ток, напряжение, температура, время до лимита, оценка ёмкости, история 30 зарядок.
- **Тихое постоянное уведомление** со значком в строке состояния.
- **Экспорт и импорт** всех данных одним ZIP.
- Русский, украинский, польский и английский — по языку телефона.

### Как выдать доступ

Нужны два разрешения, они выдаются один раз, root не нужен. Без них приложение не сможет показать расход по
приложениям. Команды — выше, в разделе [Granting access](#granting-access): с телефона через Shizuku и aShell
или с компьютера через ADB. Их же показывает само приложение, с кнопками «Скопировать».

### Приватность

У приложения **нет доступа в интернет**: данные никуда не отправляются. Нет рекламы, аналитики и аккаунтов.
Данные лежат в закрытой папке приложения, системное резервное копирование выключено; они покидают телефон,
только если вы сами сделаете экспорт.

### Ответственность

Приложение бесплатное и предоставляется «как есть», без гарантий.

## Build

JDK 17 or newer and the Android SDK (platform 36):

```
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

For a signed release set `GAMECOURIER_KS` (keystore path), `GAMECOURIER_KS_PASS`, `GAMECOURIER_KS_ALIAS` and,
if it differs, `GAMECOURIER_KEY_PASS`, then run `./gradlew :app:assembleRelease`. The same release key as
GameCourier is used. R8 is off.

## License

GPL-3.0 (`LICENSE`). Third-party libraries are listed in `THIRD_PARTY_NOTICES.txt`.

© 2026 H_IDE
