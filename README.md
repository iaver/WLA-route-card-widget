# Route Card Widget

An Android home-screen widget that shows a **Wiener Linien Austria** route the way the
integration's **route card** does — countdown, the strand of rides in line colours,
changes with their buffer grade, lifts and stairs, disruptions, later connections —
using data from your Home Assistant instance.

It works with the [Wiener Linien Austria](https://github.com/rolandzeiner/wiener-linien-austria)
integration (route sensors and the `wiener_linien_austria/plan` / `stops` WebSocket
commands). No request goes from the phone to Wiener Linien: everything comes from
Home Assistant.

## What it does

Two modes, like the card:

| Mode | Source | Like the card's |
|---|---|---|
| **Route** | a route's `sensor.<route>_next_connection` (REST `GET /api/states/…`) | `entity: sensor.…` |
| **Pick stops** | `wiener_linien_austria/plan` over HA's WebSocket API | ad-hoc mode (no `entity`) |

What the widget shows and does, ported from the card's own code
(`src/wiener-linien-austria-route-card.ts`, `src/utils/route.ts`):

- **Hero**: "Abfahrt in 5 min" with departure–arrival and "16 min, 1 Umstieg"; for a
  chosen time, the clock time and day ("Abfahrt Di., 08.12. 18:55", "Ankunft 19:09").
- **Strand**: one row per stop with a time column, a rail in the line colour, the
  vehicle in a disk where each ride starts, a hollow ring where you get off, a dotted
  line for the walk, a filled dot at the destination.
- Late rides: expected time in red with the planned one struck through; live icon on
  realtime rides; "alle 4 min" or "danach 19:44, 19:52".
- **Tap "7 Stationen"** to unfold the stops in between with their times.
- **Changes**: "Umstieg, 4 min Fußweg", a solid chip for *Knapp* / *Anschluss
  gefährdet*, a quiet check line for enough buffer, lifts/stairs/escalators (an alarm
  chip when out of service), "Nächster erreichbar: 19:45".
- **Notices**: lift/escalator outages at stations the trip uses, then disruptions on
  its lines (same matching rules and limit as the card).
- **Map pins** after boarding stops and the destination (Vienna city map, or an
  OpenStreetMap search for stops without coordinates).
- **Weitere Verbindungen (n)**: tap to unfold, tap one to see its full strand.
- "Letzte Verbindung ohne Nachtbus 00:20" from 22:00 for routes.
- **Pick stops mode** adds: From/To pickers (search with the card's folding and
  ranking, so `wahringer strasse` finds *Währinger Straße*), swap, *Jetzt / Abfahrt um /
  Ankunft bis* with a date-time picker, **Früher / Später** paging with the card's exact
  rules, the request-budget note ("Noch 2 Abfragen, +1 in 30 s"), the integration's
  error table, "Ab hier suchen" at each change (optional), and the 30-minute idle pause.
- Line colours from the integration's `line_colors`, NightLines navy/yellow.
- German and English (the card's own strings), light/dark/auto theme.
- A **compact** layout when the widget is one row tall: the countdown, times, line
  badges and a warning chip if a change is tight.
- Tap the **heading** to open the Home Assistant companion app (optionally at a
  dashboard path); tap **"Zuletzt aktualisiert"** to refresh.

What it can't copy: the card's fonts (widgets can only use system fonts) and its exact
CSS wrapping — RemoteViews rows don't wrap, so long lines are packed by estimated width.

## Why a token, and how the companion app fits in

The Home Assistant companion app does not share its login with other apps, so this
app connects to Home Assistant on its own with a **long-lived access token**. The token
is encrypted with an Android Keystore key and never leaves the device (backups are off).
Plain `http://` works but sends the token unencrypted; the app warns when such a URL
points outside your home network, so use `https://` for external access.

**Use a separate Home Assistant user** for the widget, without admin rights: a long-lived
token can do everything its user can. The integration's commands work for any user, and
a separate user also gets its own trip-planner allowance.

### What the app does to protect the token

- Never puts the saved token back on screen; the field stays empty ("saved"), the
  settings screen is left out of recent-app thumbnails, and the clipboard is cleared if
  it still holds the pasted token.
- Sends it only to the configured addresses: no redirects are followed, no credentials
  in URLs, entity ids are checked so a request can't wander to other API endpoints.
- Plain http to a home-network address (192.168.x.x, `*.local`, …) is only used on Wi-Fi,
  Ethernet or a VPN, never on mobile data. After an https address fails, a plain-http
  address listed after it is skipped (no downgrade an attacker could provoke). Put the
  home address first and the https address (e.g. Nabu Casa) second.
- **Scan QR code** only ever fills the token field: a QR code can't change the server
  address, and nothing is sent until you tap *Save and test*. The camera permission is
  asked for only when you tap *Scan*, the camera runs only while the scanner is open and
  stops as soon as a token is read, frames are decoded on the phone (ZXing) and never
  stored or sent, and the scanner screen can't be captured in screenshots, recordings or
  the recent-apps view. Codes that don't hold a token are ignored.
- Limits what a server can send (4 MB per answer, 32 MB for the entity list, no
  WebSocket compression), shows no server-supplied error pages, logs nothing in release
  builds.

What it cannot do: on plain http inside a Wi-Fi network it cannot tell your home network
from another one that uses the same addresses. If you use the phone on networks you
don't trust, give Home Assistant https on the local address too, or use only an https URL.

The companion app is still used for two things:

1. **Opening Home Assistant**: tapping the widget heading opens the companion app
   (`homeassistant://navigate/<path>` when you set a dashboard path), or the browser if
   it isn't installed.
2. **Instant updates (optional)**: Home Assistant can poke the widget through the
   companion app's `command_broadcast_intent` notification command whenever the route
   sensor changes:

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

   The receiver only triggers a (debounced) re-read of the route sensors from your HA.

## Setup

1. Install the APK (see *Build*).
2. Open **Route Card Widget**, enter your Home Assistant URL (and optionally a fallback
   URL such as your Nabu Casa address), add a long-lived access token
   (*Profile → Security → Long-lived access tokens → Create token*) and tap **Save and test**.
   To skip copying the token between devices, tap **Generate QR code** in Home Assistant's
   token dialog and **Scan QR code** in the app.
3. Add the widget (button in the app, or long-press the home screen → Widgets). Pick
   a route sensor, or *Pick stops*, and the options (same as the card's editor:
   heading, more connections 0–3, map pins, data-source line, step-free, "search from
   here") plus language, theme and the dashboard to open.
4. Long-press the widget to reconfigure it later.
5. Optional: allow *Alarms & reminders* in the app so the countdown flips exactly on the
   minute (otherwise Android may deliver the minute tick up to ~45 s late).

## Refreshing and fair use

- **Countdown**: a non-waking alarm on every minute. While the screen is off it does
  nothing; the first one after the screen comes on fires at once.
- **Route mode**: re-reads the sensor every 2 minutes while the screen is on, and ~90 s
  after the best connection leaves (the integration rolls over 32–60 s after). This
  only talks to your HA; the integration decides how often Wiener Linien is asked.
  A 15-minute background job keeps it reasonably fresh while the screen is off.
- **Pick stops mode** spends your HA user's trip-planner allowance, so it follows the
  card's cadence exactly (every 120 s, or just after the best connection leaves, never
  sooner than 60 s; every 10 min for a chosen time; waits out `retry_after`), **only while
  the screen is on**, and pauses after 30 minutes without a tap (unlocking the phone
  counts as a visit, so only always-on screens pause).

## Build

Requirements: the Android SDK with platform `android-37.2` (the AndroidX libraries
in use require compileSdk ≥ 37.1), set as `sdk.dir` in `local.properties` or via
`ANDROID_HOME`. Any Java runtime can start the wrapper: the build itself runs on JDK 21,
which Gradle finds on the machine or downloads once into `~/.gradle/jdks`
(`gradle/gradle-daemon-jvm.properties`, foojay resolver). To use a JDK in an unusual
place instead, add `org.gradle.java.installations.paths=/path/to/jdk` to your own
`~/.gradle/gradle.properties`.

```bash
./gradlew :app:assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`. Without further setup it
is signed with the debug key, which is fine for your own phone. To give it to others,
sign it with your own key: put `routecard.storeFile`, `routecard.storePassword`,
`routecard.keyAlias` and `routecard.keyPassword` in `~/.gradle/gradle.properties`
(never in the repository).

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
```

The unit tests port the card's own test cases for the route helpers (countdown,
clock, delays, frequency, paging, refresh cadence, error table, stop search) and run
the HA client against a mock server (REST, the WebSocket auth handshake, command errors,
URL fallback).

## Developing without Home Assistant

`tools/fake_ha.py` serves the parts of Home Assistant the widget uses, with data shaped
like the integration's (a late U3, a change at risk with a broken lift, alternatives
incl. a NightLine, a disruption, a request budget):

```bash
python3 tools/fake_ha.py --port 8123 --token eyJhbGciOiJIUzI1NiJ9.ZmFrZS1oYQ.dGVzdC10b2tlbg
```

It listens on 127.0.0.1 only (`--host` to change). From the Android emulator, use
`http://10.0.2.2:8123` and the token `eyJhbGciOiJIUzI1NiJ9.ZmFrZS1oYQ.dGVzdC10b2tlbg`.

## Layout

```
app/src/main/java/app/routecardwidget/
  data/     HaClient (REST + WebSocket), models, settings (encrypted token), widget state
  logic/    RouteLogic, AdhocLogic, StopSearch, Strings — ports of the card's helpers
  widget/   Glance widget: RouteWidget, RouteContent (the card), Components, Actions
  sync/     Refresher (fetch + due rules), Ticker (minute alarm), workers, receivers
  ui/       Settings, widget configuration, stop and time pickers (Compose)
tools/fake_ha.py   fake Home Assistant for development
```

## Credits

Third-party notices (the card's MIT licence, Apache 2.0 for the libraries) ship in the
app under *Open-source licences* and are in
[`third_party_notices.txt`](app/src/main/res/raw/third_party_notices.txt).


- Data: Wiener Linien (data.wien.gv.at), CC BY 4.0, via the Wiener Linien Austria
  integration (MIT). Layout, rules and German/English texts follow its route card.
- Icons: [Material Design Icons](https://pictogrammers.com/library/mdi/) (Pictogrammers
  Free License).
- Not affiliated with Wiener Linien, Home Assistant or the integration's author.
  Departures can be late, cancelled or diverted at short notice: check the displays at
  the stop.

## License

Copyright © 2026 Ivan Averintsev <ai@arrrrgh.org>

This program is free software: you can redistribute it and/or modify it under the terms
of the GNU General Public License as published by the Free Software Foundation, either
version 3 of the License, or (at your option) any later version. It is distributed in
the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See [LICENSE](LICENSE) for the full text.

Parts of it are ported from the Wiener Linien Austria route card (MIT) and it uses
libraries under the Apache License 2.0; their notices are in
[`third_party_notices.txt`](app/src/main/res/raw/third_party_notices.txt).
If you distribute the APK, the GPL requires you to offer the corresponding source code.
