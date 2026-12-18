# VektorLog v1.0 — Local-First Android GPS Super-Tracker

**24 Integrated Pro Super-Tracking Features: Adaptive Multi-Profile GNSS Engine • 2D Kalman Anti-Drift Filter • Live Multi-Constellation GNSS Skyplot & Dual-Band L1/L5 • Barometric Altitude Fusion & Storm Trend • Offline Web-Mercator Vector Map + Opt-in Cached OSM/Dark/Topo Tiles • 6-Mode Color-Coded Tracks • 1×–60× Trip Playback • Lifetime Density Heatmap • Fog of War World Explorer • Daily Semantic Timeline (Trips & Stays) • Saved Places & Geofence Alerts • Privacy Zone Redaction • Geotagged Waypoints & Park-Car Backtrack Compass Radar • Speed/Elevation Charts & Splits • Track Toolkit (Douglas-Peucker, Outlier Cleaner, Trim, Split, Merge) • GPX/KML/GeoJSON/CSV/JSON Export • Google Maps Timeline JSON Importer • Shareable OLED Route Story Card PNG • Glance Widget, QS Tile, Floating HUD & Shortcuts**

[English](#english) · [Latviešu](#latviešu) · [Direct APK Download (Releases)](https://github.com/viktors1982/VektorLog/releases/latest) · [Research & 24-Feature Design](docs/RESEARCH_AND_DESIGN.md) · [Privacy Policy](PRIVACY.md) · [Google Play Release Guide](docs/GOOGLE_PLAY_RELEASE.md)

> Native Android application built with **Kotlin 2.0**, **Jetpack Compose (Material 3 + OLED Pure Black `#000000`)**, **Jetpack Glance**, **Room SQLite (WAL mode + schema export)**, **DataStore**, and **WorkManager**. Zero Google Play Services lock-in, zero accounts, zero ads, English default UI with full **Latvian (`lv`)** localization, targeting **Android 16 (`compileSdk / targetSdk 36`)** with compatibility down to **Android 8.0 (API 26)**.

---

## English

### Key Capabilities

1. **Live Super-Tracking Cockpit & Adaptive GNSS Engine**
   - 5 built-in profiles (**Ultra 1s**, **Sport 2s**, **Balanced Smart 5s**, **Battery Saver 15s**, **All-Day Timeline 30s**) plus **Custom** interval/distance/accuracy controls.
   - Android 14–16 compliant `foregroundServiceType="location"` service with crash-safe WAL SQLite persistence and immediate reboot/interruption recovery.
   - **2D Kalman Filter & Anti-Drift Stationary Lock:** Rejects poor-accuracy fixes, impossible teleport spikes, and indoor stationary GPS spiderwebs.

2. **GNSS Satellite Skyplot Radar & Barometric Altimeter**
   - Live polar skyplot plotting GPS, Galileo, GLONASS, BeiDou, and QZSS satellites by azimuth & elevation with C/N0 signal bar chart, quality grade (`A+`–`D`), TTFF, and **Dual-Frequency L5/E5a** lock counter.
   - Hardware `TYPE_PRESSURE` barometer fused with GPS-calibrated sea-level pressure (`P0`), hysteresis-filtered climb/descent, live slope grade `%`, and rapid pressure-drop storm alerts.

3. **Interactive Super-Map: Tracks, Heatmap, Fog of War & Trip Playback**
   - Custom 60fps Jetpack Compose Web-Mercator Slippy Map working **100% offline** in OLED Tactical Grid mode, with opt-in disk-cached **CartoDB Dark**, **OpenStreetMap**, and **OpenTopoMap** tile layers.
   - Color-code routes by **Speed**, **Altitude**, **Slope Grade %**, **Transport Mode**, **Accuracy**, or **Solid**.
   - **Lifetime Density Heatmap** & **"Fog of War" World Explorer** (counts unique ~100m cells cleared, total `km²` uncovered, Explorer Level & Rank).
   - **Interactive 1×–60× Route Playback** with timeline scrubber, rotating heading chevron, and live telemetry readout.

4. **Daily Semantic Timeline, Saved Places & Privacy Zones**
   - Automatically segments daily GPS history into **Stays/Visits** (labeled by Saved Places) and **Trips** (auto-classified into Walk, Run, Bike, Drive, Transit, Flight).
   - Hysteresis-protected **Geofence** arrival/departure alerts and event log.
   - **Privacy Zones:** Automatically strip private coordinates (e.g., Home/Work) when exporting GPX/KML/GeoJSON/CSV or generating OLED Route Cards.

5. **Universal Interoperability (Including Google Maps Timeline Migration)**
   - **Export:** GPX 1.1, KML 2.2, GeoJSON (RFC 7946), raw telemetry CSV, VektorLog Full JSON Backup, and `1080×1350` OLED Route Story Card PNG.
   - **Import:** GPX, KML, GeoJSON, VektorLog JSON Backup, and **Google Maps Timeline JSON** (both modern on-device `semanticSegments` and legacy Takeout `Records.json` E7 format).

6. **Track Post-Processing Toolkit & Android Ecosystem Surfaces**
   - Douglas-Peucker simplification, outlier spike cleaner, trim, split, merge, notes/tags/mode editing, speed & elevation charts, and km/mi/nm splits.
   - Offline **Backtrack Compass Radar** (return to Track Start, Parked Car pin, or Saved Place).
   - **Quick Settings Tile**, **Jetpack Glance Home Widget**, opt-in **Floating Telemetry HUD** (draggable or click-through), and **Dynamic Launcher Shortcuts**.

### Building & Testing

VektorLog ships with the official Gradle 8.11.1 Wrapper (`./gradlew`):

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease bundleRelease
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## Latviešu

**VektorLog** ir 100% lokāla, privātumu cienoša natīva Android GPS super-izsekošanas lietotne (Kotlin + Jetpack Compose Material 3 + OLED Pure Black + Room SQLite + Jetpack Glance), bez reklāmām, bez kontiem un bez Google Play Services piesaistes. Noklusējuma valoda ir **angļu**, ar pilnu **latviešu** tulkojumu, metriskajām/imperiālajām/jūras mērvienībām un valodas pārslēgu sadaļā *Iestatījumi*.

### Galvenās iespējas

1. **Adaptīvs GPS dzinējs un 2D Kalmana pret-dreifa filtrs:** 5 profili (*Ultra 1s*, *Sport 2s*, *Smart 5s*, *Saver 15s*, *Timeline 30s*), automātiskā pauze, maršrutu sadalīšana un zemas baterijas aizsardzība, novēršot GPS "zirnekļu tīklus" telpās.
2. **GNSS satelītu radars un barometriskais altimetrs:** Reāllaika polārais satelītu radars (GPS, Galileo, GLONASS, BeiDou, QZSS), Dual-Band L5/E5a indikators, barometra augstuma sapludināšana, slīpuma `%` un vētras spiediena krituma brīdinājums.
3. **Interaktīva Super-Karte (Bezsaistes režģis + izvēles OSM/Dark/Topo kartes):** Maršruti ar 6 krāsu gradientiem (ātrums, augstums, slīpums, transports, precizitāte), **Siltumkarte**, **Miglas karte (Fog of War)** ar atklātajiem `km²` un rangu, kā arī **1×–60× maršruta atskaņošana**.
4. **Dienas laika josla (Timeline), Saglabātās vietas un Privātuma zonas:** Automātiski sadala dienu braucienos un pieturās, reģistrē ģeozonu notikumus un eksportējot automātiski dzēš koordinātas privātuma zonās (piem., Mājas).
5. **Universāls imports/eksports + Google Maps Timeline migrācija:** GPX 1.1, KML 2.2, GeoJSON, CSV, JSON rezerves kopija, `1080×1350` OLED maršruta kartīte un pilns **Google Maps Timeline JSON** imports.
6. **Maršrutu rīkkopa un Android ekosistēma:** Douglas-Peucker vienkāršošana, GPS lēcienu tīrīšana, apgriešana, dalīšana, apvienošana, atgriešanās kompass (*Auto stāvvieta*), Quick Settings flīze, Glance logrīks un peldošais HUD.
