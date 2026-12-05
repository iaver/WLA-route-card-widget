---
name: route-card-widget
description: Build, test and visually verify the Route Card Widget (Android Glance widget for the Wiener Linien Austria Home Assistant integration). Use when changing widget code, running the app on the emulator, testing against a fake Home Assistant, or porting behaviour from the integration's route card.
---

# Route Card Widget

Android home-screen widget (Jetpack Glance) that renders the
[Wiener Linien Austria](https://github.com/rolandzeiner/wiener-linien-austria) route card
from Home Assistant data. Package `app.routecardwidget`, module `:app`.

## Layout

| Package | What lives there |
|---|---|
| `data/` | `HaClient` (REST + one-shot WebSocket), models, `ServerSettings` (Keystore-encrypted token), `WidgetState` |
| `logic/` | Pure ports of the card's helpers: `RouteLogic`, `AdhocLogic`, `StopSearch`, `Strings` (card's de/en strings verbatim) |
| `widget/` | Glance UI: `RouteWidget`, `RouteContent` (mirrors the card's `_renderBody`), `Components`, `Actions`, `Launch` |
| `sync/` | `Refresher` (fetch + due rules), `Ticker` (minute alarm), workers, receivers |
| `ui/` | Compose activities: settings, widget config, stop/time pickers |
| `tools/fake_ha.py` | Fake HA (REST + WebSocket + request budget) for development |

Keep logic in `logic/` free of Android types so it stays unit-testable. When changing
behaviour, check the card's source (`src/wiener-linien-austria-route-card.ts`,
`src/utils/route.ts`) and keep the port faithful: same rules, same string keys.

## Build and test

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
./gradlew :app:assembleRelease    # app/build/outputs/apk/release/app-release.apk
```

- Gradle runs on JDK 21 via `gradle/gradle-daemon-jvm.properties`; it finds or
  downloads one. Never hard-code a JDK path in the repo's `gradle.properties`; a
  machine-specific path goes in `~/.gradle/gradle.properties`.
- compileSdk must be ≥ 37.1 (`release(37) { minorApiLevel = 2 }`); install
  `platforms;android-37.2` if the AAR metadata check fails.
- Every new user-visible string needs `values/` and `values-de/` entries (lint fails on
  missing translations). Card strings go in `logic/Strings.kt`; `AdhocLogicTest.everyStringKeyExists` checks
  that de and en have the same keys.
- Release builds run R8: new `ActionCallback`s and `@Serializable` classes are covered
  by `app/proguard-rules.pro`, but re-test the release APK after adding reflection.

## Verify on the emulator

1. Start the fake HA (listens on 127.0.0.1; the emulator reaches it as `10.0.2.2`):
   ```bash
   python3 -u tools/fake_ha.py --port 18123 --token eyJhbGciOiJIUzI1NiJ9.ZmFrZS1oYQ.dGVzdC10b2tlbg
   ```
2. Boot an AVD headless (`emulator -avd <name> -no-window -gpu swiftshader_indirect`),
   then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
3. In the app: URL `http://10.0.2.2:18123`, token `eyJhbGciOiJIUzI1NiJ9.ZmFrZS1oYQ.dGVzdC10b2tlbg`, *Save and test*, then
   *Add widget* (pinned widgets get configured through the pin callback).
4. Screenshot with `adb exec-out screencap -p > shot.png` and check the render.
   Check `adb logcat -s AndroidRuntime RouteRefresher` for crashes.
5. Trigger a push refresh:
   `adb shell am broadcast -a app.routecardwidget.REFRESH -p app.routecardwidget`.

The fake HA's budget is 5 plans refilling 1 per 60 s, so the budget note and the
`rate_limited` error can be reached by tapping *Später* quickly.

## Rules worth keeping

- Network work runs on `Dispatchers.IO` (`withFallback`); reading a response body on
  the main thread crashes with `NetworkOnMainThreadException`.
- Ad-hoc (pick stops) mode spends the user's trip-planner budget: fetch only while the
  screen is interactive and keep the card's cadence (`AdhocLogic`).
- The token never goes into logs, URLs, intents or the clipboard, and is never shown
  again after saving. `PushReceiver` is exported for the companion app, so it may only
  trigger a debounced route re-read.
- All HA traffic goes through `ServerSettings.client()` / `clientFor()` so the plain-http
  policy (`cleartextAllowed`: no LAN http on mobile data) and the no-downgrade rule in
  `HaClient.tryUrls` apply. Keep `followRedirects(false)`, the body-size limits and the
  entity-id check; `HaClientTest` covers each.
- QR scanning (`ui/QrScanner.kt`, CameraX + ZXing) may only ever fill the token
  field: never take a server URL from a QR code, keep the dialog `SecureFlagPolicy.SecureOn`
  with a TextureView preview, unbind the camera as soon as a token is read, and ask for
  the camera permission only on tap. `QrDecoderTest` covers decoding and the token-only rule.
- Every `adb` command names the emulator (`adb -s emulator-5554`): a real phone may be
  connected over USB.
- Exported `ConfigActivity` must reject widget ids that are not ours.
- The app is GPL-3.0-or-later (`LICENSE`); `app/src/main/res/raw/gpl_3_0.txt` must stay an
  identical copy (a unit test checks). Third-party code or assets added to the app go
  into `app/src/main/res/raw/third_party_notices.txt`, and must be GPL-3.0-compatible
  (no GPL-2.0-only, no proprietary licences).
