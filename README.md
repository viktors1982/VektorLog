# VektorLog v2.0 — Local-First Android GPS Super-Tracker & Analytics Suite

**46 Integrated Pro Super-Tracking & Analytics Features (24 Core + 22 v2.0 Boost): Adaptive Multi-Profile GNSS Engine • 2D Kalman + Forward-Backward RTS Optimal Smoother • Live Multi-Constellation GNSS Skyplot, Dual-Band L5 & Real-Time HDOP/VDOP/PDOP • Barometric Altitude Fusion & Savitzky-Golay Elevation Denoiser • Offline Web-Mercator Map + Opt-in Cached OSM/Dark/Topo Tiles • Explorer Tiles (Z14 Max Square N×N, Max Cluster, Z17 Squadratinhos) • Fog of War & Density Heatmap • Virtual Ghost Pacer & Off-Route Alert • Hands-Free Bilingual TTS Voice Split Cues • Minetti Grade-Adjusted Pace (GAP) & Calories • Fiets Index Categorized Climbs (HC/Cat 1–5) & VAM • Sliding-Window Best Efforts & Speed-Duration Curve • 5-Zone Pacing & Negative-Split Fade • CTL/ATL/TSB Training Load & ACWR Readiness • Kinematics, G-G Friction Circle & Eco-Driving Score • Carbon Footprint (CO₂e) Ledger • Eddington Number • Discrete Fréchet Route Matching & Segment PRs • Auto Circuit Laps • DBSCAN Hotspot Discovery • Offline NOAA Daylight/Sunset Safety • 90-Day Consistency Calendar • Battery Efficiency Benchmarks • GPX/KML/GeoJSON/CSV/TCX/NMEA/Report Export & Google Maps Timeline JSON Importer**

[English](#english) · [Latviešu](#latviešu) · [Direct APK Download (Releases)](https://github.com/viktors1982/VektorLog/releases/latest) · [Research & 46-Feature Design](docs/RESEARCH_AND_DESIGN.md) · [Privacy Policy](PRIVACY.md) · [Google Play Release Guide](docs/GOOGLE_PLAY_RELEASE.md)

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
   - Douglas-Peucker simplification, outlier spike cleaner, **Forward-Backward Rauch-Tung-Striebel (RTS) Optimal Kalman Smoother**, **Savitzky-Golay Elevation Denoiser**, **Tunnel/Signal-Gap Interpolation Repair**, trim, split, merge, notes/tags/mode editing, speed & elevation charts, and km/mi/nm splits.
   - Offline **Backtrack Compass Radar** with **Tobler Hiking ETA**, **Virtual Ghost Pacer & Off-Route Deviation Alert**, **Hands-Free Bilingual TTS Voice Split Cues**, and **Offline NOAA Sunrise/Sunset/Twilight Safety Countdown**.
   - **Quick Settings Tile**, **Jetpack Glance Home Widget**, opt-in **Floating Telemetry HUD**, and **Dynamic Launcher Shortcuts**.

7. **v2.0 Pro Analytics, Kinematics & Exploration Suite (22 New Boost Features)**
   - **Endurance Biomechanics:** Minetti **Grade-Adjusted Pace (GAP)**, kcal, flat-equivalent distance, Tobler/Naismith trail difficulty, **Fiets Index Categorized Climbs (HC / Cat 1–5)** & **VAM (m/h)**, sliding-window **Best Efforts (100m–21.1km)** & **Speed-Duration Curve (5s–60m)**, 5-zone speed/pace distribution & negative/positive split fade analysis, and **Banister Training Load (CTL / ATL / TSB) + ACWR Readiness**.
   - **Kinematics, Mobility & Signal Intelligence:** Acceleration/braking/cornering **G-G Friction Circle**, PKE & **0–100 Eco-Driving Score**, **CO₂e Carbon Footprint & Active Mobility Offset**, live satellite sky-geometry **HDOP/VDOP/PDOP**, post-track **GNSS Quality Audit**, **Battery Runtime Forecast & Profile Efficiency Benchmarks**, and **TCX + NMEA 0183 + Markdown Analytics Report** export (plus TCX/NMEA import).
   - **Geo-Exploration & Pattern Mining:** **OSM Z14 Explorer Tiles** map layer (**Max Square $N\times N$**, **Max Cluster**, **Z17 Squadratinhos**), **Eddington Number ($E$)**, **Discrete Fréchet Route Similarity & Personal Segment PRs**, **Auto-Detected Circuit Laps**, **DBSCAN Auto-Discovered Stay Hotspots**, and **90-Day GitHub-Style Activity Calendar + 24h Circadian Rhythm**.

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
6. **Maršrutu rīkkopa un Android ekosistēma:** Douglas-Peucker vienkāršošana, GPS lēcienu tīrīšana, **RTS divvirzienu Kalmana izlīdzināšana**, **Savitzky-Golay augstuma attīrīšana**, **tuneļu pārrāvumu labošana**, apgriešana, dalīšana, apvienošana, atgriešanās kompass ar Tobler laiku, Quick Settings flīze, Glance logrīks un peldošais HUD.
7. **v2.0 Super-Analītikas un izpētes komplekts (+22 jaunas iespējas):** **GAP temps (Minetti)** un kalorijas, **Fiets kategorizētie kāpumi (HC/Cat 1–5) un VAM**, **labākie posmi (100m–21.1km)** un ātruma līkne, **5 ātruma zonas un negatīvais splits**, **CTL/ATL/TSB treniņu slodze un ACWR**, **G-G berzes aplis un Eko-braukšanas indekss**, **CO₂e oglekļa pēda**, **OSM Z14 Pētnieka flīzes (Maks. kvadrāts N×N, Klasteris, Z17)**, **Edingtona skaitlis**, **Discrete Fréchet maršrutu sakritības un PR**, **automātiskie apļi**, **DBSCAN pieturu atklāšana**, **Ēnas tempa turētājs (Ghost Pacer) un novirzes brīdinājums**, **balss posmu norādes (TTS)**, **bezsaistes saullēkta/saulrieta drošības skaitītājs**, **reāllaika HDOP/VDOP/PDOP un signāla audits**, **90 dienu aktivitāšu kalendārs**, **baterijas efektivitātes prognoze**, kā arī **TCX / NMEA 0183 / Markdown atskaites** eksports un imports.
