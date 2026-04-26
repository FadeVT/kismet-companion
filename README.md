# Kismet Companion

An Android client for a [Kismet](https://www.kismetwireless.net/) server. Connects to Kismet's REST API over Wi-Fi or cellular, polls the device tables and GPS feed in real time, stamps each observation with the best available location, and stores everything in a local database that you can export to wiglecsv or upload directly to [WiGLE](https://wigle.net).

The intended use case: a Kismet server (e.g. a Raspberry Pi with one or more Wi-Fi adapters and a USB GPS) running headless in your vehicle, and your phone in the same vehicle running Kismet Companion. The phone is the operator's console — dashboard, map, filters, exports — and a redundant GPS source.

---

## Features at a glance

**Capture**
- Live REST polling of Kismet at 1–10 Hz (configurable scan rate)
- Phone GPS as the canonical observation source, with Kismet GPS as fallback when the phone fix goes stale (tunnel / dropout)
- Coordinate-divergence detector that flags a stuck Kismet GPS by comparing it against actual phone movement, with a high-priority push notification when it drifts into red
- Background foreground service so capture survives screen-off and app-backgrounded states
- Multi-source: tracks both APs and Wi-Fi clients separately
- Per-session route breadcrumb trail with movement-based dedup

**Dashboard**
- "Run Total" (distinct BSSIDs this session, APs + clients) and "New APs" (APs only — splits the AP count out from the client count in the same run)
- Live visible-nets / visible-clients / packets-per-second / DB size
- Two GPS pills (Phone, Kismet) with green/yellow/red health states
- Tap the Kismet pill to force-reconnect immediately

**Map**
- OSM tile rendering with offline tile caching for an arbitrary viewport
- Per-AP dots colored by signal strength
- Route polyline overlay for any session
- "Follow me" toggle that recenters on the phone position

**Servers**
- Multiple saved Kismet servers (one for home Wi-Fi, one for the hotspot, etc.)
- "Set active" or "Save & make active" both force the scanner to reconnect to the new endpoint immediately
- Reconnect action in the hamburger menu plus tap-on-pill, so you can always force a fresh dial

**Filters**
- Three actions: Hide (UI only), Block (skip recording), Alert (notification when seen)
- Three match types: SSID exact, BSSID exact, or OUI prefix
- Reachable from the AP detail sheet or the Filters page

**WiGLE integration**
- Direct upload of an incremental wiglecsv (only observations past the last upload marker)
- Sync your previously-uploaded BSSID set so the "New APs" counter is honest across devices
- WiGLE Stats page with discovered counts, monthly ranking, and a transactions list of past uploads

**Kismet control**
- Live datasource view: per-adapter packet rate, channel, hop state, error reasons
- Log format toggles: start/stop kismet, pcapng, wiglecsv, etc. log drivers without leaving the app

**Database**
- Per-table size readout (capture-only — excludes the WiGLE-discovered cache)
- CSV exports: raw observations, per-network rollup, or wiglecsv
- Upload marker controls (zero or max-out)
- Clear database action with confirm dialog

**Routes**
- One row per session with point count, distance, duration, source server, active/ended state
- Per-session GPX export
- Tap a row to open its route as a polyline on the map
- Per-session delete

**Quality of life**
- Light / dark / system theme; solid color or custom image background
- Keep-screen-on toggle (persists across launches)
- Battery-optimization exemption prompt on first run (OEM doze can otherwise kill the foreground service)
- Persistent on-device dev log for post-drive forensics

---

## Install

1. Install the latest debug APK (`kismet-companion-X.Y.Z.apk`) on a phone running Android 8 (Oreo, API 26) or later.
2. On first launch, grant **Location** ("Allow all the time" — required so GPS keeps updating with the screen off) and **Notifications**.
3. Accept the battery-optimization exemption when prompted; otherwise the OEM may kill the capture service in the background.

---

## Quickstart

1. Open the app. The drawer (hamburger icon, top-left) is where everything lives.
2. **Settings → Server → Add new server**. Enter:
   - Label (e.g. "warpig home" or "warpig hotspot")
   - Host (IP or hostname of the Kismet server)
   - Port (default `2501`)
   - API key (from your `~/.kismet/kismet_httpd.conf` on the server)
   - TLS toggle if you serve Kismet over `https/wss`
3. Tap **Save & make active**. Companion writes the prefs and forces a reconnect immediately.
4. Return to the **Dashboard**. Within a few seconds the footer should flip from `Disconnected` → `Connecting` → `Connected`, and the Run Total / Visible nets numbers will start populating.
5. Drive. Capture continues with the screen off thanks to the foreground service. Companion will auto-reconnect through brief Wi-Fi/cellular handoffs.

**One thing to know up front:** Companion is a battery hog. Continuous high-accuracy GPS, a foreground service that won't let Android go fully to sleep, and a REST poll every 200 ms add up — an unplugged phone will drop a lot of percent per hour, and an all-day session can flatten it before you're home. Keep it on the charger when you're driving. Don't run a long capture relying on whatever charge the phone happened to start with.

---

## The dashboard, explained

| Element | Meaning |
| --- | --- |
| **Run Total** | Distinct BSSIDs observed in the current app session — APs and clients combined |
| **New APs** | Same window, APs only — gives you the AP count separate from clients in this run |
| **Phone pill** | Green if the phone has a fix, red if not |
| **Kismet pill** | Grey (idle / not connected) → green (Kismet GPS moving) → yellow (stale / fix < 2D / mild divergence) → red (Kismet stuck while phone has clearly moved) |
| **Run duration** | Wall-clock time since the current session began |
| **Distance** | Approximate track length from this session's route points |
| **Visible nets / clients** | Count of APs / Wi-Fi clients heard in the last poll window |
| **DB nets / clients / Packets/s / DB size** | Cumulative DB stats across all sessions |
| **Footer status** | Live Kismet client connection state |

Tap the **Kismet pill** at any time to force an immediate reconnect attempt — handy if the Kismet server just appeared on the network and you don't want to wait for the 3-second retry cadence.

---

## GPS source-of-truth logic

Each observation is stamped with one of:

- `phone` — phone GPS fix that's less than 15 seconds old.
- `kismet` — phone fix is stale or absent, but the Kismet server's GPS has reported new coordinates (>5 m of movement) within the last 15 seconds.
- `none` — neither source qualifies. The observation is recorded without a location, and the wiglecsv export will skip it.

A stuck Kismet GPS (REST API returns the same lat/lon every poll, even with a fresh `time_sec`) is explicitly disqualified from being a fallback. The divergence detector watches for that case and raises the Kismet pill to red.

---

## Filters

Three actions:

- **Hide** — keep the row out of the AP list, but still record it.
- **Block** — skip recording entirely. Useful for your own SSIDs / OUIs you don't want polluting WiGLE uploads.
- **Alert** — fire a high-priority notification whenever the matching network is heard. Good for "ping me when I'm in range of X."

Three match types: full SSID, full BSSID, or 3-octet OUI prefix.

You can add a rule the slow way (Filters page → +) or the fast way (long-press an AP row → tap the Hide / Block / Alert button on the detail sheet).

---

## WiGLE workflow

1. **Settings → WiGLE** — paste your API Name and API Token from [wigle.net → Account → API Tokens](https://wigle.net/account).
2. **Database → Sync from WiGLE** (one-time, then re-run as you upload from other devices) — pulls every BSSID you've ever uploaded. The "New APs" counter on the dashboard is gated on this set.
3. **Database → Upload to WiGLE** — sends every observation past the current marker as a wiglecsv. Marker auto-advances on success.
4. **Uploads** page tracks each transaction WiGLE has processed for your account.
5. **WiGLE Stats** page shows discovered totals, monthly ranking, etc. — refresh to repull.

If you need to re-seed everything, **Database → Zero marker** rewinds to ID 0 (next upload includes every row in the DB). **Maxout marker** does the inverse — skip everything currently in the DB and only upload future captures.

---

## Kismet control

The same REST API used for capture is also used for control:

- **Settings → Data Sources** — see every Kismet datasource live: capture interface, channel or hop rate, packets, error packets, error reason. Useful for catching a wedged adapter mid-drive.
- **Settings → Log Formats** — toggle which Kismet log drivers are running. You can stop pcapng if you only care about the kismet sqlite, or kick wiglecsv on and off without restarting the server.

---

## Maps

- **Settings → Maps → Cache current viewport** — tap after panning the map page to the area you'll be driving. Companion downloads zoom 10–16 in the background over Wi-Fi.
- **Clear tile cache** — wipes everything cached.
- The Map page renders located APs as colored dots and overlays the current session's route as a polyline.

---

## Saved servers

`Settings → Server → Saved Servers`. Long-press a row for **Set active / Edit / Delete**. Set active force-reconnects to the picked server immediately. The dialog version of "Save & make active" does the same thing in one tap.

This is the path to use when warpig hands off between your home Wi-Fi and your hotspot mid-drive — bookmark both, switch in two taps.

---

## Troubleshooting

- **Stuck on "Disconnected"** — check the active server matches the network the Kismet server is on right now. Use Set active or Reconnect.
- **Kismet pill is yellow / red** — divergence detector. Yellow: mild stale or fix < 2D. Red: Kismet hasn't moved while you have. Companion automatically falls back to phone GPS when this happens, so capture continues correctly; you just have an unreliable server-side GPS to investigate.
- **Phone pill is red** — no GPS fix at all. Common indoors. Capture pauses location stamping until a fix returns.
- **Capture stops when phone is locked** — accept "Allow all the time" location permission and accept the battery-optimization exemption.
- **WiGLE upload fails** — re-check API Name + Token in Settings; WiGLE rejects expired or wrongly-paired tokens with a 401.

---

## Architecture notes

- Kotlin, AndroidX, Material 3.
- Room for the local DB (`kismet-companion.db`).
- OkHttp for both HTTP and the Kismet eventbus WebSocket.
- osmdroid for offline maps.
- FusedLocationProvider for phone GPS at 1 Hz / 500 ms minimum interval / `PRIORITY_HIGH_ACCURACY`.
- Long-lived `KismetClient` / `KismetScanner` / `LocationHelper` instances live on the `Application` so swiping the activity away doesn't restart the scan session.
- `CaptureService` is the always-on foreground service that keeps capture alive when the activity is gone.

---

## Acknowledgements

A lot of this app's shape is owed directly to the [WiGLE](https://wigle.net) team and their [WiGLE WiFi Wardriving](https://github.com/wiglenet/wigle-wifi-wardriving) Android app. The wiglecsv format, the upload semantics, the dashboard cadence, the AP-list-with-detail-sheet UX, the transactions/ranking model on the stats page — all of it is downstream of patterns they established.

Honest origin story: Companion was born out of a failed attempt to graft Kismet remote-capture support directly into a fork of the WiGLE app. That branch didn't work out the way I wanted, so this exists instead — a separate client purpose-built to talk to a Kismet server and feed its data into the WiGLE ecosystem rather than embedding into it. It's not where I started, it's not strictly what I wanted, and it's a permanent work in progress.

## Building

```sh
./gradlew assembleDebug
```

Output APK lands at `app/build/outputs/apk/debug/app-debug.apk`.

`compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`. JDK 17 toolchain.
