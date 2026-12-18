# VektorLog — Market Research, User Pain-Point Analysis & 24-Feature Architecture

This document records the research and product design completed prior to implementing **VektorLog**, an Android local-first GPS super-tracking application.

---

## 1. Market & Technology Trends (2025–2026)

1. **Post-Google Timeline Migration & Data Ownership Boom**: Following Google's deprecation of the web Timeline viewer and migration of Location History strictly on-device (accompanied by widespread accidental history wipes), Android users are migrating in droves to local-first and self-hosted solutions (Dawarich, OwnTracks, GPSLogger, Arc Timeline). Direct **Google Timeline JSON import** (both legacy Takeout `Records.json` E7 and modern Android `semanticSegments`) has become a top user requirement.
2. **Privacy-First & Zero Subscription Fatigue**: Backlash against cloud trackers monetizing location graphs (e.g., Life360) has shifted demand toward offline SQLite storage, **Privacy Zones** (automatic coordinate redaction around Home/Work on export), and zero mandatory cloud accounts.
3. **Dual-Frequency GNSS (L1+L5 / E1+E5a) & Multi-Constellation Telemetry**: Modern flagships (Pixel 10 Pro XL, Galaxy S25/S26, etc.) simultaneously track GPS, Galileo, GLONASS, BeiDou, and QZSS with L5/E5a carrier bands that dramatically reduce urban-canyon multipath errors. Power users expect a live **GNSS Skyplot Radar**, C/N0 signal meters, and L5 lock indicators.
4. **Semantic Daily Timelines (Trips + Stays)**: Raw breadcrumb polylines alone are insufficient; users want automatic daily segmentation into **Trips** (auto-classified by Walk/Run/Bike/Drive/Transit/Flight) and **Stays/Visits** matched to named Saved Places.
5. **Gamified World Exploration ("Fog of War") & Personal Heatmaps**: Visual lifetime footprint layers—clearing "Fog of War" tiles and rendering multi-trip density heatmaps—drive long-term retention for travelers, cyclists, and explorers.
6. **Hardware Sensor Fusion (Barometric Altimetry)**: Vertical GPS error is typically 2–3× worse than horizontal error. Blending hardware `Sensor.TYPE_PRESSURE` with GPS-calibrated sea-level pressure (`P0`) plus hysteresis deadband produces accurate elevation gain/loss and slope grade %.
7. **Strict Android 14–16 Background Execution Policies**: Reliable background GPS logging requires an explicit `foregroundServiceType="location"` `LifecycleService`, immediate `ServiceCompat.startForeground()` promotion, crash-safe WAL SQLite persistence, and transparent OEM battery-exemption diagnostics.

---

## 2. User Complaints & Core Requirements (Reddit, F-Droid & Play Store Analysis)

| # | Recurring User Complaint | Root Cause in Existing Apps | VektorLog Solution |
|---|---|---|---|
| 1 | *"Sitting indoors creates huge GPS spiderwebs and fake km"* | Unfiltered raw GPS fixes logged while stationary | **2D Kalman Filter + Anti-Drift Stationary Anchor Lock** (`TrackPointFilter`) |
| 2 | *"Phone battery dies halfway through the day"* | Fixed 1s polling even while stopped + aggressive cloud uploads | **5 Adaptive Profiles + Motion-Scaled Intervals + Auto-Pause + Low-Battery Guard** (`TrackingGuardEngine`) |
| 3 | *"OS kills my tracker 10 minutes after screen off"* | Missing `foregroundServiceType="location"` or no recovery after kill/reboot | **Android 14–16 `location` FGS + Crash-Safe SQLite + Reboot Recovery Banner + OEM Diagnostics** |
| 4 | *"Can't replay WHERE and HOW fast I moved"* | Static flat map lines without time scrubbing | **Interactive 1×–60× Trip Playback Scrubber** with rotating heading chevron & live HUD |
| 5 | *"Flat single-color routes hide speed/climbs"* | No telemetry styling on polylines | **6 Track Color Gradients**: Speed, Altitude, Grade %, Transport Mode, Accuracy, Solid |
| 6 | *"Exporting GPX reveals my home address"* | Raw coordinate dumps with no redaction | **Privacy Zones** (`PrivacyZoneRedactor`) automatically stripping sensitive zones on export & OLED cards |
| 7 | *"Lost years of Google Timeline data / locked formats"* | No universal importer or open export | **Universal Importer** (GPX, KML, GeoJSON, VektorLog JSON, **Google Timeline Legacy & Modern JSON**) + **GPX/KML/GeoJSON/CSV/JSON Export** |
| 8 | *"Maps break offline or need paid API keys"* | Hard dependency on Google Maps / Mapbox SDKs | **Custom 60fps Compose Web-Mercator Offline Tactical Grid** + opt-in disk-cached OSM/Dark/Topo tiles |
| 9 | *"One GPS glitch ruins my track stats"* | No in-app post-processing editor | **Track Toolkit**: Douglas-Peucker simplify, Outlier Spike Cleaner, Trim, Split, Merge |
| 10 | *"Elevation climb stats are wildly inflated"* | Summing noisy point-to-point GPS altitude jitter | **GPS-Calibrated Barometric Altimeter** + 3m hysteresis elevation deadband (`BarometerAltitudeEngine`) |

---

## 3. Complete 24-Feature Integration Matrix (All Implemented)

| # | Feature | Key Implementation Classes | Unit Tested |
|---|---|---|---|
| 1 | Multi-Profile Adaptive GPS Engine (5 presets + Custom) | `LocationTrackerService`, `TrackingProfile`, `TrackingGuardEngine` | Yes |
| 2 | Anti-Drift Stationary Lock & 2D Kalman Coordinate Filter | `TrackPointFilter` | Yes |
| 3 | Automatic Transport Mode Classifier (7 modes) | `ActivityModeClassifier` | Yes |
| 4 | Daily Semantic Timeline (Trips & Stays/Visits) | `TimelineSegmentationEngine`, `TimelineScreen` | Yes |
| 5 | Saved Places & Hysteresis Geofence Alerts | `GeofenceEngine`, `SavedPlaceEntity`, `InsightsScreen` | Yes |
| 6 | Privacy Zones & Automatic Export Redaction | `PrivacyZoneRedactor`, `TrackExporter`, `RouteCardRenderer` | Yes |
| 7 | Live GNSS Satellite Skyplot Radar & Dual-Band L1/L5 Monitor | `LocationTrackerService` (`GnssStatus`), `GnssSkyplotView` | Yes |
| 8 | Barometric Altitude Fusion, Climb Grade % & Storm Warning | `BarometerAltitudeEngine`, `LiveScreen` | Yes |
| 9 | Interactive Web-Mercator Compose Map (Offline Grid + Opt-In Cached OSM/Dark/Topo Tiles) | `VektorMapCanvas`, `MapTileCacheManager`, `GeoMath` | Yes |
| 10 | 6-Mode Multi-Metric Color-Coded Track Gradients | `VektorMapCanvas`, `VektorColors` | Yes |
| 11 | Interactive Trip Playback Engine (1×–60× scrubber + heading arrow) | `MapScreen`, `TrackDetailScreen`, `VektorMapCanvas` | Yes |
| 12 | Lifetime Multi-Track Density Heatmap | `HeatmapEngine`, `VektorMapCanvas` | Yes |
| 13 | "Fog of War" World Explorer Mode (cells, km², level & rank) | `FogOfWarEngine`, `MapScreen`, `InsightsScreen` | Yes |
| 14 | Geotagged Waypoints & Field Notes (10 categories + Park Car) | `WaypointEntity`, `WaypointDao`, `LiveScreen` | Yes |
| 15 | Offline Backtrack / Return-to-Start / Parked Car Compass Radar | `BacktrackCalculator`, `LiveScreen` | Yes |
| 16 | Rich Telemetry Charts, Distance Splits, Grade Distribution & Records | `TrackAnalyticsEngine`, `TelemetryCharts`, `TrackDetailScreen`, `InsightsScreen` | Yes |
| 17 | Track Post-Processing Toolkit (Douglas-Peucker, Outliers, Trim, Split, Merge) | `TrackEditorEngine`, `TrackingRepository`, `TrackDetailScreen` | Yes |
| 18 | Universal Multi-Format Exporter (GPX 1.1, KML 2.2, GeoJSON, CSV, JSON Archive) | `TrackExporter`, `TrackDetailScreen`, `SettingsScreen` | Yes |
| 19 | Universal Importer incl. Google Maps Timeline (Modern & Legacy E7 JSON) | `TrackImporter`, `SettingsScreen` | Yes |
| 20 | Smart Auto-Pause, Auto-Split & Low-Battery Protection Guard | `TrackingGuardEngine`, `LocationTrackerService` | Yes |
| 21 | Shareable 1080×1350 OLED Pure Black Route Story Card PNG | `RouteCardRenderer`, `TrackDetailScreen` | Yes |
| 22 | Android Ecosystem Surfaces: Quick Settings Tile, Glance Widget, Floating HUD, Shortcuts | `VektorLogTileService`, `VektorLogGlanceWidget`, `FloatingTrackHudOverlay`, `AppShortcutsManager` | Yes |
| 23 | Crash-Safe WAL Persistence, Reboot Recovery & Background Diagnostics | `VektorLogDatabase`, `BootCompletedReceiver`, `TrackingWatchdogWorker`, `SettingsScreen` | Yes |
| 24 | Bilingual EN + LV Localization, Metric/Imperial/Nautical, DD/DMS/DDM, 4 Themes & 3-Step Onboarding | `AppLocaleManager`, `FormatUtils`, `VektorLogTheme`, `OnboardingScreen` | Yes |
