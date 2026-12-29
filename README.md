# LifeOps Phone

Русская версия: [README.ru.md](README.ru.md)

An Android app that keeps a personal ledger on the phone. It reads the push notifications of the
banking apps you tick, works out the amount and the merchant, asks what a purchase was for when it
does not know, and shows reports and budgets. Everything is stored on the phone; no server is
needed.

It is one person's own tool, published as it is:

- the interface is in Russian;
- the notification parser is written for banks of Kazakhstan (Kaspi and Halyk are ticked by default);
- it is installed from an APK file, it is not on Google Play;
- it has been used on one Samsung phone; other phones are untested.

## What is in it

| Part | What it does | Needs |
| --- | --- | --- |
| Ledger | Bank notifications → operations → categories, budgets, reports | Notification access |
| Telegram bot | The same reports and questions in a chat; the bot runs on the phone | Your own bot token |
| AI answers | Free-text questions about spending, answered by a Claude model | Your own Anthropic API key |
| Health | Steps, sleep, weight and heart rate read from Health Connect | Health Connect |
| Training | A weekly plan, a workout log, body measurements, charts, glasses of water, a home-screen widget | — |
| Sync | A copy of the data on a computer, over the USB cable | The LifeOps server, which is **not in this repository** |

Without the server the sync screens stay idle; everything else works.

## Download

**The built app.** Open **Releases** on this repository's page and take
`lifeops-phone-<version>.apk`. Each release lists the file's SHA-256; compare it before installing:

```powershell
Get-FileHash .\lifeops-phone-0.13.0.apk -Algorithm SHA256   # Windows
```

```sh
sha256sum lifeops-phone-0.13.0.apk                          # Linux, macOS: shasum -a 256
```

Install it over a cable, or copy the file to the phone and open it:

```sh
adb install -r lifeops-phone-0.13.0.apk
```

The release APK is signed with the author's key. Android updates an installed app only with a file
signed by the same key, so a build of your own cannot be installed over a release, or a release
over your build, without uninstalling first. Uninstalling deletes the app's data.

**The source.**

```sh
git clone https://github.com/AmrkaAyt/lifeops-phone.git
cd lifeops-phone
```

## Build

You need JDK 17 and the Android SDK with platform 35 and its build tools. Android Studio is not
required.

Tell Gradle where the SDK is, either with the `ANDROID_HOME` environment variable or with a file
`android/local.properties` holding one line, `sdk.dir=<path to the SDK>`.

```sh
cd android
./gradlew testDebugUnitTest assembleDebug        # Windows: .\gradlew.bat ...
```

The first run downloads Gradle 8.9 and the dependencies. The result is
`android/app/build/outputs/apk/debug/app-debug.apk`, signed with your debug key:

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Two things to know:

- `categories/` must stay beside `android/`. The build generates Kotlin from
  `categories/standard_keywords.json` and `categories/app_groups.json`, and one test reads
  `categories/examples.json`.
- There are 527 unit tests. One of them, a live check of the AI answers, is skipped unless
  `LIFEOPS_ANTHROPIC_API_KEY` is set; with it set, that test calls the Anthropic API and costs money.

**A release build with your own key.** The project has no signing configuration, so Gradle
produces an unsigned file and you sign it yourself:

```sh
./gradlew assembleRelease
apksigner sign --ks my-release.jks --out lifeops-phone.apk \
    app/build/outputs/apk/release/app-release-unsigned.apk
apksigner verify --verbose lifeops-phone.apk
```

`apksigner` is in the SDK's `build-tools/<version>/` folder. Keep the key: without it you cannot
update your own installs.

## First start on the phone

1. Open the app and allow notifications. They carry the question "на что потрачено?".
2. **Настройки → Дать доступ к уведомлениям.** On Android 13 and later the switch is grey for an
   app installed from a file: open the system's Settings → Apps → LifeOps → ⋮ →
   **Allow restricted settings**, then turn the switch on.
3. **Не ограничивать батарею.** On Samsung also add the app to Settings → Battery → Background
   usage limits → Never sleeping apps; One UI stops background apps otherwise.
4. Tick the banking apps to read. Others appear in the list after they post a notification.
5. Optional: connect Health Connect from the app's settings.

## The Telegram bot and the AI (optional)

The bot runs inside the app, as a foreground service, and answers one chat only. You need a bot
token from [@BotFather](https://t.me/BotFather), the numeric id of your chat with the bot, and, for
free-text questions, an Anthropic API key.

The app has no screen for typing these in. They are delivered once over the cable; the receiver
accepts the command only from the adb shell. The app checks each value's shape and stores it
encrypted with a key of the Android Keystore that cannot leave the phone. Send only the ones you
have:

```sh
adb shell am broadcast -a kz.lifeops.phone.SECRETS -n kz.lifeops.phone/.CableSyncReceiver -f 32 \
    --es bot_token "<token>" --es chat_id "<chat id>" --es ai_key "<key>"
```

The answer names what was stored and never repeats a value. The values do pass through your
shell, so clear its history afterwards. Then, in the app: **Настройки → Бот работает на:
телефоне**.

## What leaves the phone

- Nothing, until you set up the bot or the AI. There is no analytics and no crash reporting.
- With the bot: its messages go through Telegram to your chat.
- With the AI: a question and the data needed to answer it go to the Anthropic API. Every tool
  result passes through one filter first (`Minimise.kt`): amounts, categories, merchants and times
  are sent; notification texts, balances, card numbers and people's names are not.
- Training records, body measurements and glasses of water are never sent anywhere.
- Counting repetitions by breath uses the microphone only between «Считать по выдоху» and «Стоп»,
  reads loudness only, and stores no sound.

## Layout

```text
android/      the app: Kotlin, classic Android views built in code, no Compose
  app/src/main/java/kz/lifeops/phone/   the code
  app/src/test/java/kz/lifeops/phone/   unit tests (plain JUnit)
categories/   the standard categories and app groups the build reads
```

Comments in the code refer to ADRs, stages and tickets of a larger private repository this app is
developed in. This repository is a copy of the app made at each release, so its history is one
commit per release.

## Licence

No licence has been chosen yet. Until one is added here, the code is published for reading and
for building your own copy for personal use.
