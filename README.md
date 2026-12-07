# Unofficial Web Wrapper for AstroPrint

> **Disclaimer:** This project is an **unofficial**, independent, open-source personal Android WebView wrapper for accessing the AstroPrint Cloud web interface on mobile devices. It is **not affiliated with, endorsed by, sponsored by, or connected to AstroPrint or PRINT&GO** in any way. "AstroPrint" and related marks are trademarks of their respective owners. No proprietary AstroPrint assets, logos, or source code are included in this repository.

---

## Overview

**Unofficial Web Wrapper for AstroPrint** is a lightweight Kotlin Android application (`minSdk 26`, `targetSdk 35`) that wraps `https://cloud.astroprint.com` inside a hardened Android `WebView` with mobile usability enhancements:

- **Mobile Viewport & Responsive Layout Adjustments:** Injects custom client-side CSS and JavaScript at document start to keep layouts within phone screen bounds, prevent horizontal overflow, stack desktop grids on narrow screens, and improve touch target ergonomics.
- **Native Navigation Shell & Themes:** Provides a Material 3 top bar, bottom navigation bar (**Library**, **Monitor**, **History**, **More**), pull-to-refresh, and live-switchable **Dark** and **Light** themes.
- **Persistent Sessions & Sign-In Support:** Persists first- and third-party WebView cookies across launches and supports web-based Google OAuth sign-in inside a scoped popup dialog.
- **Portrait Orientation Lock & Monitor Keep-Awake:** Locks the app to portrait orientation for single-handed use and includes an optional **Keep Screen On** toggle while viewing the Monitor screen.
- **3D Model Uploads & HTTPS Downloads:** Handles `.stl`, `.gcode`, `.3mf`, and `.obj` file selection via Android's document picker and downloads files securely over HTTPS (enforcing `usesCleartextTraffic="false"`).
- **First-Launch Unofficial Notice:** Displays a one-time notice confirming the app is an independent open-source WebView wrapper.

---

## Download & Install

Pre-built signed APKs are available on the [GitHub Releases](https://github.com/nirzons/unofficial-astroprint-wrapper/releases/latest) page. Download `unofficial-astroprint-wrapper-v1.0.0-release.apk` on your Android phone (Android 8.0 / API 26+) and sideload it directly.

---

## Building from Source

### Option 1: Android Studio (Recommended)

1. Install **Android Studio** (Ladybug or newer) with **Android SDK 35** and **JDK 17**.
2. Clone this repository:
   ```bash
   git clone https://github.com/nirzons/unofficial-astroprint-wrapper.git
   cd unofficial-astroprint-wrapper
   ```
3. Open the project folder in Android Studio and wait for Gradle sync to complete.
4. Connect an Android device (Android 8.0 / API 26+) or start an emulator, then click **Run** (`Shift+F10`), or build an APK via **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

### Option 2: Command Line (Gradle Wrapper)

Ensure **JDK 17** (`JAVA_HOME`) and the **Android SDK** (`ANDROID_HOME` or `local.properties`) are configured, then run:

```bash
# Run unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug
```

On Windows PowerShell:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

The compiled debug APK will be written to:
`app/build/outputs/apk/debug/unofficial-astroprint-wrapper-v1.0.0-debug.apk`

### Building a Signed Release APK (Optional)

Release builds are minified with R8. To produce a signed, installable release APK, create a local `keystore.properties` file in the project root (already excluded by `.gitignore`):

```properties
storeFile=/path/to/your-release.jks
storePassword=your-store-password
keyAlias=release
keyPassword=your-key-password
```

Then run `./gradlew assembleRelease` (or `.\gradlew.bat assembleRelease` on Windows). The signed APK will be written to `app/build/outputs/apk/release/unofficial-astroprint-wrapper-v1.0.0-release.apk`. Without `keystore.properties`, release builds remain unsigned.

---

## Security & Privacy Notes

- All traffic is restricted to HTTPS (`android:usesCleartextTraffic="false"` and `network_security_config.xml`).
- Android cloud/device backups are disabled (`android:allowBackup="false"`).
- No analytics, tracking SDKs, or external servers are used—the app connects directly to `https://cloud.astroprint.com` (and Google OAuth endpoints during sign-in).
- WebView communication uses AndroidX `WebViewCompat.addWebMessageListener` scoped to AstroPrint HTTPS origins rather than `@JavascriptInterface`.

---

## Third-Party Libraries

All dependencies are standard open-source libraries compatible with the MIT License:

- AndroidX (`core-ktx`, `core-splashscreen`, `appcompat`, `activity-ktx`, `swiperefreshlayout`, `webkit`) — Apache 2.0
- Material Components for Android (`com.google.android.material:material`) — Apache 2.0
- JUnit 4 (`testImplementation`) — Eclipse Public License 1.0 (test scope only)

---

## License

Licensed under the [MIT License](LICENSE).
