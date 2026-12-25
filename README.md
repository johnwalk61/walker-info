# Walker Info

Developed by John Walker.

Kotlin/Jetpack Compose Android app that shows Home Assistant `person.*` users on a map with their history helpers, plus a weather tab for Pirate Weather. The people map does not show zones, place sensors, or `device_tracker.*` entities and does not request phone-location permission.

## Android support

- Minimum Android version: Android 12 (API 31)
- Release version: 2.64 (`com.walker.walkerinfo`)

## Home Assistant data expected

For each HA `person.<slug>` (or friendly name), the app looks up:

- `input_text.<slug>_location_history` — shown as the person's current/recent location text
- `sensor.<slug>_last_changed` — shown as a relative “Since …” time

It first matches the person entity ID suffix, then tries a slug made from the person's friendly name. For example, `person.john` matches `input_text.john_location_history` and `sensor.john_last_changed`.

Only `person.*` entities can appear as map markers. A marker is shown when that person's HA entity has latitude and longitude attributes. The map fits located people on first load; tapping a person card or marker focuses and highlights them. Marker colors and initials distinguish the people. Cards highlight stale helper timestamps after an hour and very stale ones after a day. The menu also includes a persistent light/dark theme toggle. A who's-home strip above the map shows each person's name with a status dot, and tapping a chip focuses that person. While a person is selected the map stays focused on them as they move, and a Family button in the strip clears the selection and zooms back out to everyone. If you pinch-zoom or pan the map yourself, the camera stays where you put it — location updates won't move it again until you tap a person (refocus) or Family (fit everyone). On load the map starts on the family view framed on everyone. The map style toggles between standard and satellite (menu). Map popups and person cards include a Navigate button that opens directions in your maps app. The bottom navigation shows badges: a count on Info when house sensors need attention, and the active-alert count on Weather.

## Home Assistant setup

1. Open the overflow menu in Walker Info and choose **Home Assistant settings**.
2. Enter the HA base URL and a long-lived access token, then tap **Save and connect**.
3. HTTPS is recommended. HTTP is allowed for trusted local networks, but sends the token unencrypted over that network.

The app reconnects automatically after temporary connection loss, retrying with a delay that grows up to one minute. An invalid token requires updating the credentials in settings. The URL and token are stored with Android encrypted preferences. The last people/weather snapshot is cached locally (without credentials or location history beyond the current helper values) so the app and widget can show it while disconnected, with a "Showing cached data from …" banner. Walker Info does not create its own history database. Menu → Diagnostics shows connection status, last websocket message age, tracked-state count, reconnect attempts, the last forecast fetch result, and cache age, with a Copy button (it never shows the token).

## Pirate Weather

The Weather tab reads `weather.pirateweather` and all `sensor.pirateweather_*` entities exposed by HA. It shows current weather attributes, enabled Pirate Weather sensors, alerts, summaries, and hourly/daily forecasts requested from HA's `weather.get_forecasts` service. The sections are stacked vertically in one scroll, each with a full-width horizontal heading; the long sensor groups (Current measurements, Today, Next 24 hours) start collapsed — tap a heading to expand it. A search box filters sensors by name, entity ID, or value. An hourly temperature chart (with precipitation-chance bars) appears above "Next hours". Forecasts can be refreshed from the Weather tab or the app menu. An optional menu toggle enables notifications when a new Pirate Weather alert appears (checked every 15 minutes in the background). Arrival, weather, waste and door alerts can each optionally be spoken aloud with text-to-speech (Settings → Notifications, with a Test voice preview); a Respect Do Not Disturb toggle makes all voice announcements silent while DND is on. Door alerts notify when a door contact has been open over 15 minutes (contacts only, not locks). The Weather tab uses an Overcast-inspired presentation: tall condensed Google Sans Flex for the big temperature (which shrinks as you scroll, like Overcast), a condition-keyed ambient gradient with animated rain/snow/sun/stars behind the content, dynamic Material You colors, and a moon-phase row in Current fields. An animated RainViewer radar card (last 6 past frames + nowcast at zoom 7, play/pause, centered on the HA home location) sits below the daily strip. When Walker Climate is installed with fresh cached weather (under 3 hours old), the Weather tab uses Climate's shared ContentProvider data instead — with the same flat transparent-over-gradient presentation — and skips HA forecast fetches; otherwise it reads HA exactly as before. Today-conditions fields that Climate doesn't expose appear under their usual names, and HA remains the source for people/house/waste.

## Info tab (house status)

The Info tab groups live house sensors with a summary banner at the top (problems first, then warnings, otherwise "No problems detected"):

- **Smoke & CO (X-Sense)** — alarm status, connection, mute and end-of-life sensors, plus smoke-alarm battery, signal strength and self-test results (`*smoke*` entities).
- **Doors & locks** — front/back door contact sensors, the opening sensor, door open/closed sensor, lock status and the front-door lock, each with its last-changed time. Lock states are informational only (the lock sensor reports unreliably); open-door contacts still warn.
- **Water & leaks** — leak/moisture binary sensors (e.g. laundry).
- **Climate** — thermostat entities (e.g. Ecobee) with current/target temperature and HVAC action, plus Heating/Cooling Today runtime durations (`sensor.heating_today` / `sensor.cooling_today`, shown as e.g. "1h 45m today") and a locally tracked 7-day heating/cooling runtime chart with totals.
- **Batteries** — `*_battery` levels and `*_battery_low` sensors, flagging low ones.
- **Motion** — motion binary sensors (occupancy and camera-only motion excluded).

A waste-collection card shows the next three pickups (any stream, full dates, today/tomorrow emphasized) from HA's Waste Collection Schedule sensor, with optional evening-before put-out and next-day bring-back-in reminders. A house-secured checklist summarizes smoke/CO, doors & locks, water, and batteries. Climate rows include −/+ target-temperature buttons (with a confirmation dialog) that set the thermostat through HA.

House items are included in the offline cache, so the Info tab also works from cached data.

## Home-screen widget

Long-press the home screen → Widgets → Walker Info. The widget shows today's Pirate Weather condition/temperature/high/low and each person's cached location history with its age. It reads the same local cache as the app and updates whenever the app receives new data; it does not connect to Home Assistant on its own. Tap it to open the app. It also shows the next waste pickup and a badge when house sensors need attention. The widget follows the system light/dark theme; tapping its weather line opens the Weather tab and tapping a person opens People. Long-pressing the app icon offers Refresh weather and Zoom to people shortcuts.

## Build and install

Use JDK 21 and the Android SDK, then run:

```bash
./gradlew assembleRelease
```

The signed release APK is `app/build/outputs/apk/release/app-release.apk`.

This checkout contains a local release signing key at `signing/walker-info-release.jks` and its ignored password file at `keystore.properties`. Back up both securely and keep them private; the same key is required to sign future updates. They are excluded from Git. If the debug version was previously installed, uninstall it before installing this release because debug and release APKs use different signing keys.
