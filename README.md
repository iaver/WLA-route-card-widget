# Route Card Widget

An Android home-screen widget that shows routes from the
[Wiener Linien Austria](https://github.com/rolandzeiner/wiener-linien-austria) integration
for Home Assistant, the way the integration's route card does.

Not affiliated with Wiener Linien, Home Assistant or the integration's author.

| Route | Route, dark theme | Pick stops (German) |
|---|---|---|
| ![Route widget](docs/screenshots/widget-route.png) | ![Route widget in dark theme](docs/screenshots/widget-route-dark.png) | ![Pick stops widget in German](docs/screenshots/widget-pick-stops-de.png) |

## Features

- **Route mode**: shows a route's *Next connection* sensor.
- **Pick stops mode**: plans between any two stops, with *Früher / Später*, departure or
  arrival time, swap, and "Ab hier suchen" at each change.
- Countdown, rides in line colours, late times in red with the planned time struck
  through, stops along a ride (tap to unfold), changes with their buffer, lifts and
  escalators, disruptions, map pins, later connections.
- German and English, light / dark / auto theme, a compact layout at one row high.
- Tap the heading to open Home Assistant; tap *Last updated* to refresh.

## Requirements

- Android 8.0 or newer.
- Home Assistant with the Wiener Linien Austria integration and at least one route
  set up (for route mode).
- A Home Assistant address the phone can reach, e.g. `http://homeassistant.local:8123`
  at home and/or an https address such as Nabu Casa.

## Install

Download the APK from [Releases](https://github.com/iaver/WLA-route-card-widget/releases)
and open it on the phone (allow installing from your browser or file manager when asked).

Coming from 0.0.1? Uninstall it first: it was signed with a debug key, so newer releases
can't install over it. You then set up the connection and the widget once more.

Releases from 0.0.2 on are signed with this certificate (SHA-256), which
`apksigner verify --print-certs <apk>` shows:

```
cea15328c6b56a0cc463e48e3cc6aa55febed597ce65f89b8f5024edd800b428
```

## Setup

### 1. Create an access token

1. In Home Assistant, create a user just for the widget, **without** admin rights
   (*Settings → People → Add person*, allow login). Recommended, not required.
2. Log in as that user, open your profile → *Security* → *Long-lived access tokens* →
   *Create token*.
3. Keep the dialog open: either copy the token, or tap *Generate QR code* to scan it with
   the phone in the next step.

### 2. Connect the app

<img src="docs/screenshots/app-connection.png" alt="Connection settings" width="270" align="right">

1. Open **Route Card Widget**.
2. **Home Assistant URL**: your Home Assistant address.
3. **Fallback URL** (optional): a second address used when the first can't be reached,
   e.g. your Nabu Casa URL.
4. **Token**: paste it, or tap **Scan QR code** and point the camera at the QR code.
5. Tap **Save and test**. It should say *Connected to Home Assistant …*.

Good to know:

- Put a plain-http home address first and the https address second. Plain-http home
  addresses are not used on mobile data; the app then uses the https fallback.
- After saving, the token field stays empty and shows *(saved)*. Leave it empty to keep
  the token, or enter a new one.

<br clear="right">

### 3. Add the widget

<img src="docs/screenshots/app-widget-setup.png" alt="Widget setup" width="270" align="right">

1. Tap **Add widget to home screen** in the app, or long-press the home screen →
   *Widgets* → *Route Card Widget*.
2. The setup screen opens. If you dragged the widget into place and it doesn't, tap the
   new widget.
3. Choose **Route** and pick one of your route sensors, or choose **Pick stops** and set
   *From* and *To*.
4. Set the options: heading, more connections (0–3), map pins, data-source line,
   step-free, "search from here", language, theme, and the dashboard to open.
5. Tap **Save**.

To change it later, long-press the widget and open its settings.

<br clear="right">

### 4. Optional: exact countdown

In the app, under *Exact countdown*, tap **Allow exact alarms** and switch it on. Without
it, Android may update the countdown up to about 45 seconds late.

### 5. Optional: instant updates from Home Assistant

With the Home Assistant companion app on the phone, Home Assistant can tell the widget
to refresh as soon as the route sensor changes. Add this automation (the app's
**Copy automation YAML** button gives you the same), replacing the sensor and the notify
service with yours:

```yaml
alias: "Route card widget: push updates"
mode: queued
triggers:
  - trigger: state
    entity_id: sensor.home_work_next_connection
actions:
  - action: notify.mobile_app_YOUR_PHONE
    data:
      message: command_broadcast_intent
      data:
        intent_package_name: app.routecardwidget
        intent_action: app.routecardwidget.REFRESH
```

## How it refreshes

| | When |
|---|---|
| Countdown | Every minute while the screen is on. |
| Route mode | Every 2 minutes while the screen is on, about 90 s after the best connection leaves, and every 15 minutes in the background. Only reads the sensor from Home Assistant. |
| Pick stops mode | Every 2 minutes (every 10 minutes for a chosen time), only while the screen is on, and pauses after 30 minutes without a tap. Each refresh uses one of your Home Assistant user's 60 trip-planner requests per hour. |

## Security

- The token is stored encrypted on the device, excluded from backups, and never shown
  again after saving.
- It is sent only to the addresses you entered: no redirects, no plain http to home
  addresses on mobile data, and no fallback from https to plain http.
- A QR code can only fill in the token, never the server address. The camera is used
  only while the scanner is open; nothing is stored or sent.
- If you use the phone on networks you don't trust, give Home Assistant https on the
  local address too, or use only an https address.

## Build

Requirements:

- Android SDK with platform `android-37.2`, via `sdk.dir` in `local.properties` or
  `ANDROID_HOME`.
- Any Java runtime to start Gradle. The build runs on JDK 21, which Gradle finds or
  downloads into `~/.gradle/jdks` by itself.

Build the APK:

```bash
./gradlew :app:assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`.

Signing: without further setup the release build is signed with the debug key. To use
your own key, add these to `~/.gradle/gradle.properties` (not to the repository):

```properties
routecard.storeFile=/path/to/release.jks
routecard.storePassword=…
routecard.keyAlias=…
routecard.keyPassword=…
```

Tests and lint:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
```

## Development without Home Assistant

`tools/fake_ha.py` (Python 3 with `aiohttp`) serves the parts of Home Assistant the
widget uses, with sample routes, disruptions and a trip-planner budget:

```bash
python3 tools/fake_ha.py --port 8123
```

In the Android emulator, use `http://10.0.2.2:8123` and the token
`eyJhbGciOiJIUzI1NiJ9.ZmFrZS1oYQ.dGVzdC10b2tlbg`.

Source layout:

```
app/src/main/java/app/routecardwidget/
  data/     Home Assistant client (REST + WebSocket), models, settings, widget state
  logic/    ports of the route card's helpers and texts
  widget/   the Glance widget
  sync/     refresh rules, minute ticker, workers, receivers
  ui/       settings, widget setup, stop and time pickers, QR scanner
tools/fake_ha.py   fake Home Assistant for development
```

## Credits

- Data: Wiener Linien (data.wien.gv.at), CC BY 4.0, via the Wiener Linien Austria
  integration. Layout, rules and German/English texts follow its route card (MIT).
- Icons: [Material Design Icons](https://pictogrammers.com/library/mdi/).
- Third-party notices are in the app under *Open-source licences* and in
  [`third_party_notices.txt`](app/src/main/res/raw/third_party_notices.txt).

Departures can be late, cancelled or diverted at short notice: check the displays at
the stop.

## License

Copyright © 2026 Ivan Averintsev <ai@arrrrgh.org>

This program is free software: you can redistribute it and/or modify it under the terms
of the GNU General Public License as published by the Free Software Foundation, either
version 3 of the License, or (at your option) any later version. It is distributed
WITHOUT ANY WARRANTY; see [LICENSE](LICENSE) for details.
