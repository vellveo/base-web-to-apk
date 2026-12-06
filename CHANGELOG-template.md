# Perubahan Template Web To Apk

## 2026-12-06 (2) — Dua mode cache

Sekarang ada **dua tombol cache** di UI Web To Apk:

1. **Cache Website (Offline)** — diunduh saat *build*. Server mengambil HTML/CSS/JS/gambar
   lalu membungkusnya ke dalam APK. APK langsung bisa dibuka tanpa internet.

2. **Cache Runtime (Simpan Saat Dibuka)** — berjalan saat *APK dipakai*.
   - Pembukaan pertama: website dimuat dari internet (`LOAD_DEFAULT`), WebView menyimpannya.
   - Pembukaan berikutnya: memakai cache lebih dulu (`LOAD_CACHE_ELSE_NETWORK`).
   - Tanpa internet & belum ada cache: muncul halaman offline + tombol **Coba Lagi**.
   - Cocok untuk website dinamis yang tidak bisa diunduh saat build.

Keduanya bisa digabung: aset dibungkus ke APK, data tetap di-cache saat runtime.
Bila **Cache Website** aktif, `sourceType` menjadi `file` sehingga **Cache Runtime
otomatis dimatikan** (tidak relevan — aset sudah lokal).

### Perubahan kode

- `app/build.gradle` → `app_config.json` menulis field `runtimeCache`.
- `MainActivity.java`:
  - Field baru `boolean runtimeCache` dibaca dari `app_config.json`.
  - `configureWebView()`: mode cache hanya diatur bila `runtimeCache` aktif;
    selain itu memakai `LOAD_DEFAULT`.
  - `onPageFinished()`: menandai `first_open_done` dan beralih ke cache-first
    hanya bila `runtimeCache` aktif.
  - `onReceivedError()`: halaman offline hanya tampil bila `runtimeCache` aktif
    dan belum pernah ada halaman yang berhasil dimuat.
- `apk-builder.js`: menerima field `runtimeCache`, memaksa `false` bila `cacheSite`
  aktif, dan mencatat status cache di log build.
- `index.html`: toggle baru `chkRuntimeCache` + panel penjelasan biru
  (`runtimeCacheInfo`), ikut tersimpan di Export/Import Setting.

## 2026-12-06 — Notifikasi Firebase dihapus

Firebase Cloud Messaging **dihapus sepenuhnya** dari template karena terlalu rumit
(butuh `google-services.json`, plugin Gradle, rebuild base APK, dan pendaftaran
package name di Firebase Console).

### Dihapus

- `PushNotificationService.java`
- `FIREBASE.md`
- `google-services.json`
- Dependensi `firebase-messaging` + Firebase BOM di `app/build.gradle`
- Plugin `com.google.gms.google-services` di `build.gradle` dan `app/build.gradle`
- Service FCM + meta-data channel notifikasi di `AndroidManifest.xml`
- Izin `POST_NOTIFICATIONS`, `VIBRATE`, `WAKE_LOCK` dari manifest
- String `notification_channel_*` di `strings.xml`
- Toggle "Notifikasi Firebase (FCM)" + panel dokumentasinya di UI Web To Apk
- Flag `firebaseEnabled` di `app_config.json` dan builder

### Tetap ada

1. **Cache runtime WebView**
   - Pembukaan pertama: `LOAD_DEFAULT` (ambil dari jaringan, WebView simpan cache).
   - Pembukaan berikutnya: `LOAD_CACHE_ELSE_NETWORK` (pakai cache dulu).
   - `SharedPreferences` (`vlp_app` → `first_open_done`) menandai cache siap.
   - `setDomStorageEnabled` + `setDatabaseEnabled` untuk localStorage/indexedDB.
   - Catatan SDK 34: `setAppCacheEnabled()` sudah dihapus Google, tidak dipakai.

2. **Halaman offline rapi** (`buildOfflineView`) dengan tombol **Coba Lagi**.

3. **Download yang andal**
   - Meneruskan cookie sesi via `CookieManager`.
   - Hanya `http://` / `https://` yang diproses `DownloadManager`; `blob:`/`data:` dibuka di browser.
   - Simpan ke folder **Download** sistem via `setDestinationInExternalPublicDir`.
   - Fallback ke browser bila `DownloadManager` gagal.

4. **Deep link** (`resolveIntentUrl`, `onNewIntent`) — tetap berguna untuk membuka
   halaman tertentu dari link luar.

### Cara build

```bat
cd "tools\web to apk\android-template"
gradlew.bat clean assembleRelease
```

Lalu salin:

```bat
copy app\build\outputs\apk\release\app-release.apk "..\base\base-webview.apk"
```

Atau lewat GitHub Actions (workflow sudah memasang Android SDK + platform 34).
