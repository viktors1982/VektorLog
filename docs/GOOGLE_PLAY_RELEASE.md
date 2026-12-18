# Google Play Release Guide — VektorLog

## 1. Release Signing Setup
Create `keystore.properties` in the repository root (git-ignored):

```properties
storeFile=vektorlog-release.jks
storePassword=YOUR_STORE_PASSWORD
keyAlias=vektorlog
keyPassword=YOUR_KEY_PASSWORD
```

## 2. Build Verified Artifacts

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease bundleRelease
```

Outputs:
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK: `app/build/outputs/apk/release/app-release.apk`
- Play Store AAB: `app/build/outputs/bundle/release/app-release.aab`

## 3. Google Play Console Declarations
- **Foreground Service (`location`)**: Continuous user-initiated GPS route & personal timeline logging with persistent notification showing live distance, speed, duration, and Pause/Pin/Stop actions.
- **Background Location (`ACCESS_BACKGROUND_LOCATION`)**: Optional upgrade strictly requested with prominent in-app explanation so tracking continues when the screen is off.
- **Data Safety**: Data is not collected or shared with any developer server; all telemetry remains on device unless the user manually exports/shares a file.
