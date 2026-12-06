# WebToAPK Base

- Package Name: `com.webtoapk.webview`
- Version: `1.0.0 (1)`
- Source Mode: `link`

## Cara Build Menjadi APK

1. **Android Studio**: Buka folder ini di Android Studio -> tunggu Gradle Sync -> menu `Build > Build Bundle(s) / APK(s) > Build APK(s)`.
2. **Command Line (JDK 17 + Android SDK + Gradle)**: Jalankan `gradle assembleRelease` (atau klik `build-apk.bat` di Windows).
3. **GitHub Actions (Tanpa Install Android Studio)**: Upload folder ini ke repository GitHub lalu jalankan workflow `Build Android APK` pada tab **Actions**. File `.apk` akan muncul di bagian Artifacts.

Setelah `app-release.apk` selesai dibuat, salin atau upload file tersebut sebagai `base/base-webview.apk` di server WebToAPK agar server bisa langsung menghasilkan `.apk` dalam 1 detik.
