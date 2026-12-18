# Privacy Policy — VektorLog

**Effective Date:** December 18, 2026

VektorLog is designed from the ground up as a **100% local-first, privacy-respecting GPS logger**.

## 1. Local Storage Only — Zero Accounts, Zero Cloud, Zero Tracking
- All GPS tracks, coordinates, waypoints, saved places, privacy zones, and geofence logs are stored exclusively in an on-device Room SQLite database (`vektorlog.db`) inside app-private storage.
- VektorLog has **no user accounts**, **no analytics SDKs**, **no crash reporters**, **no advertising SDKs**, and **no backend servers**.
- Cloud backup (`android:allowBackup="false"`) is disabled so sensitive location history is never silently uploaded to third-party cloud storage.

## 2. Optional Online Map Tiles (Strictly Opt-In)
- By default, VektorLog operates in **Offline Tactical Grid** mode and makes **zero network requests**.
- If you explicitly enable **"Online Map Tiles"** in Settings or select an online tile style (CartoDB Dark, OpenStreetMap Standard, OpenTopoMap), VektorLog fetches standard `z/x/y.png` map tiles over HTTPS for the visible viewport and caches them locally in `cacheDir/map_tiles/`. You can disable online tiles and wipe the tile cache at any time in Settings.

## 3. Permissions Used
- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION` / `ACCESS_BACKGROUND_LOCATION`: Required to record GPS/GNSS coordinates and geofences while foregrounded or in the background during active tracking.
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_LOCATION`: Required by Android 14–16 to keep the user-visible live tracking notification active when the screen is off.
- `POST_NOTIFICATIONS`: Used for the ongoing tracking notification and optional geofence / low-battery alerts.
- `SYSTEM_ALERT_WINDOW`: Optional; used only if you enable the Floating Telemetry HUD overlay.
- `RECEIVE_BOOT_COMPLETED`: Detects interrupted tracks across device restarts so you can safely resume.
- Battery optimization guidance uses Android's standard `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS` system screen without requesting the restricted `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission.

## 4. Privacy Zones & Data Portability
- You may define **Privacy Zones** (e.g., Home, Work). When enabled, exporting tracks to GPX, KML, GeoJSON, CSV, or OLED Route Story Card PNG automatically strips all points and waypoints inside those circles.
- You own 100% of your data and can export or delete it at any time.
