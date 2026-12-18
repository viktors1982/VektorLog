# VektorLog v3.0 — Local-First Android GPS Super-Tracker, Security Vault & Analytics Suite

**64 Integrated Pro Super-Tracking, Security, Safety & Scientific Analytics Features (24 Core + 22 v2.0 Boost + 18 v3.0 Security & Science Boost): Live GNSS Anti-Spoofing, RF Jamming & Mock-Location Sentinel • Cryptographic SHA-256 Hash Chain + Binary Merkle Root Track Integrity & `.proof.json` Certificates • AES-256-GCM + PBKDF2-SHA256 Encrypted Local Backup Vault (`.vlvault.json`) • Planar Laplace Differential Privacy ($\epsilon$-Geo-Indistinguishability), Endpoint Crop Shield & Timestamp Scrubber • Salted PBKDF2 PIN App Lock, `FLAG_SECURE` Screen Shield & 7-Check Security Audit • Accelerometer Fall/Crash Impact & Immobility Detector • Backcountry Dead-Man Switch, Morse SOS Strobe & Offline SAR Beacon • Tactical MGRS, UTM & Open Location Code (Plus Codes) Grids • Monod-Scherrer Critical Speed ($CS$), $D'$ & Skiba Anaerobic Battery Curve • Jack Daniels Altitude-Adjusted VDOT & 5K–Marathon Race Predictor • Mechanical Power Physics (Watts, 30s NP, VI, W/kg, kJ) • Route Tortuosity, Fractal Dimension, Hairpin Switchbacks & Polar Compass Wind-Rose • Stop-Delay & Bottleneck Hotspots • Distance-Aligned PR Route Comparison Delta • ISA Altitude Physiology, Boiling Point & Hypoxia Advisor • Offline WMM Magnetic Declination • Reverse Route Ghost & Storage Deduplicator • Plus all 46 v1/v2 GNSS Skyplot, RTS Kalman, Explorer Tiles, Fog of War, GAP, Fiets Climbs, CTL/ATL/TSB & Google Timeline Migration features**

[English](#english) · [Latviešu](#latviešu) · [Direct APK Download (Releases)](https://github.com/viktors1982/VektorLog/releases/latest) · [Research & 64-Feature Design](docs/RESEARCH_AND_DESIGN.md) · [Privacy Policy](PRIVACY.md) · [Google Play Release Guide](docs/GOOGLE_PLAY_RELEASE.md)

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

8. **v3.0 Security, Backcountry Safety & Scientific Analytics Suite (18 New Boost Features)**
   - **Security, Cryptography & Hardening:** Live **GNSS Anti-Spoofing, RF Jamming & Mock-Location Sentinel** + post-track forensic audit, **SHA-256 Hash Chain + Binary Merkle Root** tamper-evident track sealing & verifiable `.proof.json` export, **AES-256-GCM + PBKDF2-SHA256 + GZIP Encrypted Local Vault** (`.vlvault.json`) export & seamless decrypt-on-import, **Planar Laplace Differential Privacy ($\epsilon$-Geo-Indistinguishability)**, export start/end crop shield & timestamp anonymizer, **Salted PBKDF2 PIN App Lock** with brute-force lockout & auto-lock timeout, **`FLAG_SECURE` Screenshot/Recents Shield**, and a **7-Check Security & Privacy Posture Score (0–100)**.
   - **Backcountry Safety & Tactical SAR:** 3-phase **Accelerometer Fall / Crash Impact & Post-Impact Immobility Detector** with cancelable 30s countdown, **Dead-Man Switch** overdue check-in timer, **Visual Morse Code SOS Strobe (`··· --- ···`)**, zero-permission offline SMS SAR Rescue Beacon, and full **MGRS**, **UTM** & **Open Location Code (Plus Codes)** tactical coordinate grids.
   - **Elite Analytics & Improvements:** **Monod-Scherrer Critical Speed ($CS$), $D'$ & Skiba Anaerobic Battery Curve**, **Jack Daniels Altitude-Adjusted VDOT & 5K–Marathon Race Predictor**, **Physics Mechanical Power Estimator** (Watts, 30s NP, VI, W/kg, peak 5s/1m/5m, kJ), **Route Geometry** (Straightness, Tortuosity, Richardson Fractal Dimension, Switchback/Hairpin Detector & Polar Compass Wind-Rose), **Stop-Delay & Tappable Bottleneck Hotspots**, **Distance-Aligned PR Route Comparison Delta Curve**, **ISA Altitude Physiology, Water Boiling Point & Hypoxia Advisor**, **Offline WMM Magnetic Declination**, **One-Tap Reverse Return Route (Ghost)**, **Manual Known-Altitude Barometer QNH Calibration**, and **Storage Health & Duplicate Track Cleaner**.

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
8. **v3.0 Drošības, glābšanas un zinātniskās analītikas komplekts (+18 jaunas iespējas, kopā 64):**
   - **Drošība un kriptogrāfija:** Reāllaika **GNSS pret-viltošanas, RF slāpēšanas un mock-lokāciju sargs**, **SHA-256 ķēdes + Merkle saknes** kriptogrāfiskais maršrutu zīmogs un `.proof.json` eksports, **AES-256-GCM + PBKDF2 šifrēts lokālais seifs (`.vlvault.json`)**, **Planar Laplace diferenciālais privātums ($\epsilon$-Geo-Indistinguishability)**, eksporta sākuma/beigu apgriešana un laika anonimizācija, **sālīts PBKDF2 PIN seifa bloķētājs**, **`FLAG_SECURE` ekrānuzņēmumu aizsardzība** un **7 punktu Drošības un privātuma audits (0–100)**.
   - **Ārpustelpu glābšana un SAR:** 3 fāžu **akselerometra kritiena/trieciena un nekustīguma detektors** ar 30s atcelšanas taimeri, **Dead-Man Switch** drošības atskaites taimeris, **Morzes koda SOS stroboskops**, bezsaistes **SMS SOS avārijas bāka**, kā arī taktiskie **MGRS**, **UTM** un **Open Location Code (Plus Code)** koordinātu režģi.
   - **Super-Analītika un uzlabojumi:** **Kritiskais ātrums ($CS$), $D'$ un Skiba anaerobā baterija**, **Jack Daniels VDOT (ar augstuma korekciju) un 5K–Maratona prognoze**, **mehāniskās jaudas fizika (W, 30s NP, VI, W/kg, kJ)**, **maršruta ģeometrija, fraktāļa dimensija, serpentīnu detektors un polārā vēju roze**, **apstāšanās/sastrēgumu analīze**, **salīdzinājuma delta līkne pret PR maršrutu**, **augstkalnu fizioloģija, ūdens viršanas punkts un hipoksijas risks**, **bezsaistes magnētiskā deklinācija**, **atpakaļceļa ēnas maršruta izveide**, **manuālā barometra QNH kalibrēšana** un **krātuves veselības dublikātu tīrītājs**.
