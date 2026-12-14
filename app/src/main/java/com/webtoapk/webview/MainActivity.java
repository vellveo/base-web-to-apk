package com.webtoapk.webview;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class MainActivity extends Activity {

    private static final int REQ_RUNTIME_PERMISSIONS = 1001;
    private static final int REQ_FILE_CHOOSER = 1002;
    private static final int REQ_WEB_PERMISSION = 1003;
    private static final int REQ_GEO_PERMISSION = 1004;

    private WebView webView;
    private ProgressBar progressBar;
    private View offlineView;

    private ValueCallback<Uri[]> filePathCallback;
    private Uri cameraImageUri;

    private PermissionRequest pendingWebPermissionRequest;
    private String pendingGeoOrigin;
    private GeolocationPermissions.Callback pendingGeoCallback;

    /* Sesi tulis file bertahap dari JavaScript (blob: WebView tidak bisa
       diunduh lewat DownloadListener). Token → sesi penyimpanan. */
    private final Map<String, LocalDownload> localDownloads = new HashMap<>();

    private static final class LocalDownload {
        OutputStream stream;
        File file;
        Uri uri;
        String name;
        String mime;
        long total;
    }

    /* Cache runtime: dibuka pertama kali dari jaringan, lalu disimpan di
       cache WebView; pembukaan berikutnya memakai cache lebih dulu. */
    private SharedPreferences prefs;
    private static final String PREFS = "vlp_app";
    private static final String KEY_FIRST_OPEN = "first_open_done";

    private String sourceType = "link";
    private String targetUrl = "https://example.com";
    private String mainFile = "index.html";
    private boolean openExternalLinks = false;
    private boolean enableZoom = true;
    /* Cache runtime: bila aktif, website dimuat dari internet pada pembukaan
       pertama lalu disimpan ke cache WebView; pembukaan berikutnya memakai cache. */
    private boolean runtimeCache = false;
    private boolean fullscreen = false;
    private String orientation = "unspecified";
    private final Set<String> declaredPermissions = new HashSet<>();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        loadManifestPermissions();
        loadAppConfig();
        applyOrientationAndFullscreen();
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);

        webView = new WebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams pbParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(4),
                Gravity.TOP
        );
        root.addView(progressBar, pbParams);

        // Halaman offline rapi (hanya muncul bila cache dan jaringan tidak ada)
        offlineView = buildOfflineView();
        offlineView.setVisibility(View.GONE);
        root.addView(offlineView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        setContentView(root);
        // Layar penuh diterapkan setelah decor view terpasang (aman di semua perangkat).
        if (fullscreen) {
            applyFullscreenFlags();
        }
        configureWebView();
        requestInitialRuntimePermissions();
        loadInitialContent();
    }

    /* Halaman offline yang tampil bila cache belum ada dan jaringan gagal. */
    private View buildOfflineView() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER);
        wrap.setPadding(dp(32), dp(32), dp(32), dp(32));
        wrap.setBackgroundColor(Color.parseColor("#0d0e11"));

        TextView title = new TextView(this);
        title.setText(getString(R.string.offline_title));
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        wrap.addView(title);

        TextView msg = new TextView(this);
        msg.setText(getString(R.string.offline_message));
        msg.setTextColor(Color.parseColor("#9aa0a6"));
        msg.setTextSize(15);
        msg.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        msgLp.setMargins(0, dp(16), 0, dp(32));
        msg.setLayoutParams(msgLp);
        wrap.addView(msg);

        android.widget.Button retry = new android.widget.Button(this);
        retry.setText(getString(R.string.offline_retry));
        retry.setAllCaps(false);
        retry.setOnClickListener(v -> {
            offlineView.setVisibility(View.GONE);
            loadInitialContent();
        });
        wrap.addView(retry);

        return wrap;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void loadManifestPermissions() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(
                    getPackageName(),
                    PackageManager.GET_PERMISSIONS
            );
            if (info.requestedPermissions != null) {
                declaredPermissions.addAll(Arrays.asList(info.requestedPermissions));
            }
        } catch (Exception ignored) {
        }
    }

    private void loadAppConfig() {
        try {
            InputStream is = getAssets().open("app_config.json");
            BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            reader.close();

            JSONObject json = new JSONObject(sb.toString());
            sourceType = json.optString("sourceType", sourceType);
            targetUrl = json.optString("targetUrl", targetUrl);
            mainFile = json.optString("mainFile", mainFile);
            openExternalLinks = json.optBoolean("openExternalLinks", openExternalLinks);
            enableZoom = json.optBoolean("enableZoom", enableZoom);
            runtimeCache = json.optBoolean("runtimeCache", runtimeCache);
            fullscreen = json.optBoolean("fullscreen", fullscreen);
            orientation = json.optString("orientation", orientation);

            JSONArray perms = json.optJSONArray("permissions");
            if (perms != null) {
                for (int i = 0; i < perms.length(); i++) {
                    String p = perms.optString(i, "");
                    if (!p.isEmpty()) declaredPermissions.add(p);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void applyOrientationAndFullscreen() {
        if ("portrait".equalsIgnoreCase(orientation)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        } else if ("landscape".equalsIgnoreCase(orientation)) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        }
        if (fullscreen) {
            applyFullscreenFlags();
        }
    }

    /* Dijalankan SETELAH setContentView: decor view sudah terpasang, sehingga
       getInsetsController() tidak null dan setDecorFitsSystemWindows() aman.
       Semua dibungkus try-catch supaya kesalahan API layar penuh di perangkat
       tertentu tidak pernah membuat aplikasi berhenti (force close). */
    private void applyFullscreenFlags() {
        try {
            // Layar penuh sampai atas: gambar di belakang status bar & notch.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                getWindow().setAttributes(lp);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                getWindow().setDecorFitsSystemWindows(false);
                WindowInsetsController controller = getWindow().getInsetsController();
                if (controller != null) {
                    controller.hide(WindowInsets.Type.statusBars());
                    controller.setSystemBarsBehavior(
                            WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                getWindow().setFlags(
                        WindowManager.LayoutParams.FLAG_FULLSCREEN,
                        WindowManager.LayoutParams.FLAG_FULLSCREEN
                );
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                );
            }
        } catch (Throwable ignored) {
            // Perangkat tidak mendukung salah satu API di atas: aplikasi tetap
            // berjalan normal tanpa layar penuh, bukan berhenti.
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(enableZoom);
        settings.setBuiltInZoomControls(enableZoom);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        /* Cache runtime (opsional, diaktifkan dari UI Web To Apk):
           - Pembukaan pertama  -> LOAD_DEFAULT (ambil dari internet, WebView menyimpan)
           - Pembukaan berikutnya -> LOAD_CACHE_ELSE_NETWORK (pakai cache dulu)
           Bila runtimeCache mati, WebView memakai perilaku default (LOAD_DEFAULT). */
        if (runtimeCache && "link".equalsIgnoreCase(sourceType)) {
            boolean firstOpen = !prefs.getBoolean(KEY_FIRST_OPEN, false);
            if (firstOpen) {
                settings.setCacheMode(WebSettings.LOAD_DEFAULT);
            } else {
                settings.setCacheMode(WebSettings.LOAD_CACHE_ELSE_NETWORK);
            }
        } else {
            settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        }
        // setAppCacheEnabled() sudah DIHAPUS dari Android SDK 34 (API 34),
        // jadi HTML5 App Cache tidak dipakai lagi. Cache HTTP WebView tetap
        // bekerja lewat setCacheMode di atas, dan localStorage lewat DOM storage.
        settings.setDomStorageEnabled(true);    // localStorage/sessionStorage
        settings.setDatabaseEnabled(true);      // WebSQL/indexedDB fallback

        CookieManager.getInstance().setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        }

        /* Bridge untuk tool yang memproses file di perangkat (Foto Live):
           halaman mengirim Blob per potongan agar bisa disimpan ke Download. */
        webView.addJavascriptInterface(new LocalDownloadBridge(), "VLPAndroid");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return handleUriNavigation(uri);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUriNavigation(Uri.parse(url));
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                // Tandai sudah pernah buka agar berikutnya memakai cache lebih dulu
                if (runtimeCache && "link".equalsIgnoreCase(sourceType)
                        && url != null && !url.startsWith("file")) {
                    prefs.edit().putBoolean(KEY_FIRST_OPEN, true).apply();
                    // Beralih ke mode cache-first untuk kunjungan berikutnya
                    view.getSettings().setCacheMode(WebSettings.LOAD_CACHE_ELSE_NETWORK);
                }
                offlineView.setVisibility(View.GONE);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request.isForMainFrame()) {
                    // Halaman offline hanya ditampilkan bila runtime cache aktif
                    // dan belum pernah ada halaman yang berhasil dimuat.
                    boolean cached = prefs.getBoolean(KEY_FIRST_OPEN, false);
                    if (runtimeCache && !cached) {
                        offlineView.setVisibility(View.VISIBLE);
                    }
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress < 100) {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                } else {
                    progressBar.setVisibility(View.GONE);
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                handleWebPermissionRequest(request);
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                handleGeoPermissionPrompt(origin, callback);
            }

            @Override
            public boolean onShowFileChooser(
                    WebView webView,
                    ValueCallback<Uri[]> filePathCallback,
                    FileChooserParams fileChooserParams
            ) {
                if (MainActivity.this.filePathCallback != null) {
                    MainActivity.this.filePathCallback.onReceiveValue(null);
                }
                MainActivity.this.filePathCallback = filePathCallback;

                Intent chooserIntent = buildFileChooserIntent(fileChooserParams);
                try {
                    startActivityForResult(chooserIntent, REQ_FILE_CHOOSER);
                } catch (Exception e) {
                    MainActivity.this.filePathCallback = null;
                    Toast.makeText(MainActivity.this, "Cannot open file chooser", Toast.LENGTH_SHORT).show();
                    return false;
                }
                return true;
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            handleDownloadRequest(url, userAgent, contentDisposition, mimeType);
        });
    }

    /* ------------------------------------------------------------
       UNDUHAN
       ------------------------------------------------------------
       WebView Android sering menampilkan "Download unsuccessful" untuk
       file dari aplikasi web (Content-Disposition: attachment di dalam
       iframe). Di sini file diunduh sendiri lewat HttpURLConnection lalu
       disimpan ke folder Download (Android 10+ memakai MediaStore),
       sehingga hasilnya selalu berhasil dan muncul di galeri/File Manager.
       ------------------------------------------------------------ */
    private void handleDownloadRequest(String url, String userAgent,
                                       String contentDisposition, String mimeType) {
        if (url == null || url.isEmpty()) return;

        /* URL non-http (blob:, data:) tidak bisa diunduh DownloadManager. */
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            openInExternalBrowser(Uri.parse(url));
            return;
        }

        final String guessedName = URLUtil.guessFileName(url, contentDisposition, mimeType);

        Toast.makeText(this, "Mengunduh " + guessedName + "...", Toast.LENGTH_SHORT).show();

        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                conn.setInstanceFollowRedirects(true);
                if (userAgent != null) conn.setRequestProperty("User-Agent", userAgent);

                /* Cookie sesi (vlp_tool) wajib diteruskan agar tidak 401. */
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null && !cookies.isEmpty()) {
                    conn.setRequestProperty("Cookie", cookies);
                }

                conn.connect();
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) {
                    throw new IOException("HTTP " + code);
                }

                String fileName = guessedName;
                String cd = conn.getHeaderField("Content-Disposition");
                if (cd != null) {
                    String fromHeader = URLUtil.guessFileName(url, cd, mimeType);
                    if (fromHeader != null && !fromHeader.isEmpty()) fileName = fromHeader;
                }

                /* Tentukan MIME dari nama file akhir bila listener tidak memberi. */
                String headerType = conn.getContentType();
                String saveMime;
                if (mimeType != null && !mimeType.isEmpty()) {
                    saveMime = mimeType;
                } else if (headerType != null && !headerType.isEmpty()
                        && !headerType.startsWith("application/octet-stream")) {
                    saveMime = headerType.split(";")[0].trim();
                } else {
                    saveMime = guessMimeFromName(fileName);
                }

                InputStream in = conn.getInputStream();
                Uri savedUri = writeDownloadToDisk(fileName, saveMime, in);
                in.close();

                final String shownName = fileName;
                runOnUiThread(() -> {
                    if (savedUri != null) {
                        Toast.makeText(this, "Tersimpan: " + shownName, Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(this, "Gagal menyimpan file", Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                final String msg = String.valueOf(e.getMessage());
                runOnUiThread(() -> {
                    Toast.makeText(this, "Unduhan gagal: " + msg, Toast.LENGTH_LONG).show();
                    /* Cadangan terakhir: buka di browser sistem. */
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    } catch (Exception ignored) {
                    }
                });
            } finally {
                if (conn != null) conn.disconnect();
            }
        }).start();
    }

    /* Simpan stream ke folder Download. Android 10+ → MediaStore (tanpa izin),
       Android 9 ke bawah → folder Download publik dengan WRITE_EXTERNAL_STORAGE. */
    private Uri writeDownloadToDisk(String fileName, String mimeType, InputStream in) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

                Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                Uri item = getContentResolver().insert(collection, values);
                if (item == null) return null;

                OutputStream out = getContentResolver().openOutputStream(item);
                if (out == null) return null;
                copyStream(in, out);
                return item;
            }

            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!dir.exists()) dir.mkdirs();
            File target = uniqueFile(dir, fileName);
            FileOutputStream out = new FileOutputStream(target);
            copyStream(in, out);

            /* Daftarkan ke MediaStore agar langsung muncul di galeri/File Manager. */
            try {
                MediaScannerConnection.scanFile(this,
                        new String[]{target.getAbsolutePath()},
                        new String[]{mimeType}, null);
            } catch (Exception ignored) {
            }
            return Uri.fromFile(target);
        } catch (Exception e) {
            return null;
        }
    }

    private void copyStream(InputStream in, OutputStream out) throws IOException {
        try {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
        } finally {
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    /* Hindari menimpa file yang sudah ada: nama (1).jpg, nama (2).jpg, dst. */
    private File uniqueFile(File dir, String fileName) {
        File file = new File(dir, fileName);
        if (!file.exists()) return file;

        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File candidate = new File(dir, base + " (" + i + ")" + ext);
            if (!candidate.exists()) return candidate;
        }
        return new File(dir, System.currentTimeMillis() + ext);
    }

    private String guessMimeFromName(String name) {
        if (name == null) return "application/octet-stream";
        String lower = name.toLowerCase();
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".apk")) return "application/vnd.android.package-archive";
        return "application/octet-stream";
    }

    /* ------------------------------------------------------------
       JEMBATAN PENYIMPANAN BLOB (Foto Live & tool lokal)
       ------------------------------------------------------------
       WebView Android tidak bisa mengunduh blob: lewat DownloadListener.
       Halaman mengirim file per potongan base64 lewat JavascriptInterface:
         VLPAndroid.beginFile(name, mime) → token
         VLPAndroid.appendChunk(token, base64) → true/false
         VLPAndroid.endFile(token) → nama file tersimpan
         VLPAndroid.abortFile(token) → batalkan
       Potongan kecil (±256 KB) menjaga memori tetap aman untuk file besar.
       ------------------------------------------------------------ */
    public class LocalDownloadBridge {
        @JavascriptInterface
        public String beginFile(String name, String mime) {
            return beginLocalDownload(name, mime);
        }

        @JavascriptInterface
        public boolean appendChunk(String token, String base64) {
            return appendLocalDownload(token, base64);
        }

        @JavascriptInterface
        public String endFile(String token) {
            return endLocalDownload(token);
        }

        @JavascriptInterface
        public void abortFile(String token) {
            abortLocalDownload(token);
        }
    }

    private String beginLocalDownload(String name, String mime) {
        try {
            String safeName = sanitizeFileName(name);
            String safeMime = (mime == null || mime.trim().isEmpty())
                    ? "application/octet-stream" : mime;

            LocalDownload session = new LocalDownload();
            session.name = safeName;
            session.mime = safeMime;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, safeMime);
                values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);

                Uri item = getContentResolver().insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (item == null) return "";

                session.uri = item;
                OutputStream out = getContentResolver().openOutputStream(item);
                if (out == null) {
                    getContentResolver().delete(item, null, null);
                    return "";
                }
                /* Buffer besar: potongan dari WebView datang per ~1 MB, jadi
                   penulisan ke MediaStore tidak memicu banyak syscall kecil. */
                session.stream = new BufferedOutputStream(out, 1024 * 1024);
            } else {
                if (!hasPermissionGranted(Manifest.permission.WRITE_EXTERNAL_STORAGE)) return "";

                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dir.exists() && !dir.mkdirs()) return "";

                File target = uniqueFile(dir, safeName);
                session.name = target.getName();
                session.file = target;
                session.stream = new BufferedOutputStream(new FileOutputStream(target), 1024 * 1024);
            }

            String token = UUID.randomUUID().toString();
            synchronized (localDownloads) {
                localDownloads.put(token, session);
            }
            return token;
        } catch (Exception e) {
            return "";
        }
    }

    private boolean appendLocalDownload(String token, String base64) {
        if (token == null || base64 == null) return false;

        LocalDownload session;
        synchronized (localDownloads) {
            session = localDownloads.get(token);
        }
        if (session == null || session.stream == null) return false;

        try {
            byte[] data = Base64.decode(base64, Base64.DEFAULT);
            session.stream.write(data);
            session.total += data.length;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private String endLocalDownload(String token) {
        LocalDownload session;
        synchronized (localDownloads) {
            session = localDownloads.remove(token);
        }
        if (session == null) return "";

        try {
            if (session.stream != null) {
                session.stream.flush();
                session.stream.close();
            }
        } catch (Exception ignored) {
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && session.uri != null) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            try {
                getContentResolver().update(session.uri, values, null, null);
            } catch (Exception ignored) {
            }
        } else if (session.file != null) {
            try {
                MediaScannerConnection.scanFile(this,
                        new String[]{session.file.getAbsolutePath()},
                        new String[]{session.mime}, null);
            } catch (Exception ignored) {
            }
        }
        return session.name;
    }

    private void abortLocalDownload(String token) {
        LocalDownload session;
        synchronized (localDownloads) {
            session = localDownloads.remove(token);
        }
        if (session == null) return;

        try {
            if (session.stream != null) session.stream.close();
        } catch (Exception ignored) {
        }
        try {
            if (session.uri != null) {
                getContentResolver().delete(session.uri, null, null);
            } else if (session.file != null) {
                //noinspection ResultOfMethodCallIgnored
                session.file.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private String sanitizeFileName(String name) {
        String base = (name == null || name.trim().isEmpty()) ? "foto-live.jpg" : name.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_");
        if (base.length() > 120) {
            int dot = base.lastIndexOf('.');
            String ext = dot > 0 ? base.substring(dot) : "";
            base = base.substring(0, Math.max(1, 120 - ext.length())) + ext;
        }
        return base;
    }

    private boolean handleUriNavigation(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "";
        if ("http".equals(scheme) || "https".equals(scheme)) {
            /* URL endpoint unduhan (file dikirim dengan Content-Disposition:
               attachment). Navigasi ini harus ditangkap dan diunduh sendiri,
               bukan dimuat sebagai halaman — terutama dari dalam iframe tool,
               yang membuat WebView menampilkan "Download unsuccessful". */
            if (isDownloadUrl(uri)) {
                handleDownloadRequest(uri.toString(), webView.getSettings().getUserAgentString(),
                        null, null);
                return true;
            }
            if (openExternalLinks && "link".equals(sourceType)) {
                Uri home = Uri.parse(targetUrl);
                if (home.getHost() != null && uri.getHost() != null
                        && !home.getHost().equalsIgnoreCase(uri.getHost())) {
                    openInExternalBrowser(uri);
                    return true;
                }
            }
            return false;
        }
        if ("file".equals(scheme) || "about".equals(scheme) || "data".equals(scheme) || "blob".equals(scheme)) {
            return false;
        }
        openInExternalBrowser(uri);
        return true;
    }

    /* Deteksi URL yang memang mengirim file sebagai lampiran. */
    private boolean isDownloadUrl(Uri uri) {
        String path = uri.getPath() != null ? uri.getPath().toLowerCase() : "";
        if (path.startsWith("/download/") || path.startsWith("/api/download/")) return true;
        String query = uri.getQuery() != null ? uri.getQuery().toLowerCase() : "";
        return query.contains("download=1") || query.contains("attachment=1");
    }

    private void openInExternalBrowser(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    private Intent buildFileChooserIntent(WebChromeClient.FileChooserParams params) {
        List<Intent> extraIntents = new ArrayList<>();
        boolean wantsCamera = hasPermissionGranted(Manifest.permission.CAMERA);

        if (wantsCamera) {
            try {
                Intent captureIntent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                if (captureIntent.resolveActivity(getPackageManager()) != null) {
                    File photoFile = File.createTempFile("capture_", ".jpg", getCacheDir());
                    cameraImageUri = FileProvider.getUriForFile(
                            this,
                            getPackageName() + ".fileprovider",
                            photoFile
                    );
                    captureIntent.putExtra(MediaStore.EXTRA_OUTPUT, cameraImageUri);
                    captureIntent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    extraIntents.add(captureIntent);
                }
            } catch (Exception ignored) {
                cameraImageUri = null;
            }
        }

        Intent contentIntent = new Intent(Intent.ACTION_GET_CONTENT);
        contentIntent.addCategory(Intent.CATEGORY_OPENABLE);
        String[] acceptTypes = params != null ? params.getAcceptTypes() : null;
        if (acceptTypes != null && acceptTypes.length > 0 && !acceptTypes[0].isEmpty()) {
            contentIntent.setType(acceptTypes[0]);
            if (acceptTypes.length > 1) {
                contentIntent.putExtra(Intent.EXTRA_MIME_TYPES, acceptTypes);
            }
        } else {
            contentIntent.setType("*/*");
        }
        if (params != null && params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
            contentIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }

        Intent chooser = Intent.createChooser(contentIntent, "Select File");
        if (!extraIntents.isEmpty()) {
            chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, extraIntents.toArray(new Intent[0]));
        }
        return chooser;
    }

    private void handleWebPermissionRequest(PermissionRequest request) {
        runOnUiThread(() -> {
            List<String> needed = new ArrayList<>();
            for (String res : request.getResources()) {
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)
                        && declaredPermissions.contains(Manifest.permission.CAMERA)
                        && !hasPermissionGranted(Manifest.permission.CAMERA)) {
                    needed.add(Manifest.permission.CAMERA);
                }
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)
                        && declaredPermissions.contains(Manifest.permission.RECORD_AUDIO)
                        && !hasPermissionGranted(Manifest.permission.RECORD_AUDIO)) {
                    needed.add(Manifest.permission.RECORD_AUDIO);
                }
            }

            if (needed.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                grantMatchingWebResources(request);
            } else {
                pendingWebPermissionRequest = request;
                requestPermissions(needed.toArray(new String[0]), REQ_WEB_PERMISSION);
            }
        });
    }

    private void grantMatchingWebResources(PermissionRequest request) {
        List<String> granted = new ArrayList<>();
        for (String res : request.getResources()) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                if (hasPermissionGranted(Manifest.permission.CAMERA)) granted.add(res);
            } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                if (hasPermissionGranted(Manifest.permission.RECORD_AUDIO)) granted.add(res);
            } else {
                granted.add(res);
            }
        }
        if (!granted.isEmpty()) {
            request.grant(granted.toArray(new String[0]));
        } else {
            request.deny();
        }
    }

    private void handleGeoPermissionPrompt(String origin, GeolocationPermissions.Callback callback) {
        boolean hasFine = hasPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION);
        boolean hasCoarse = hasPermissionGranted(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (hasFine || hasCoarse) {
            callback.invoke(origin, true, false);
            return;
        }

        List<String> toAsk = new ArrayList<>();
        if (declaredPermissions.contains(Manifest.permission.ACCESS_FINE_LOCATION)) {
            toAsk.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (declaredPermissions.contains(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            toAsk.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }

        if (toAsk.isEmpty() || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            callback.invoke(origin, false, false);
        } else {
            pendingGeoOrigin = origin;
            pendingGeoCallback = callback;
            requestPermissions(toAsk.toArray(new String[0]), REQ_GEO_PERMISSION);
        }
    }

    private boolean hasPermissionGranted(String permission) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestInitialRuntimePermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;

        List<String> candidates = Arrays.asList(
                Manifest.permission.CAMERA,
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_MEDIA_AUDIO",
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.BLUETOOTH_CONNECT"
        );

        List<String> toRequest = new ArrayList<>();
        for (String perm : candidates) {
            if (declaredPermissions.contains(perm) && !hasPermissionGranted(perm)) {
                toRequest.add(perm);
            }
        }
        if (!toRequest.isEmpty()) {
            requestPermissions(toRequest.toArray(new String[0]), REQ_RUNTIME_PERMISSIONS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_WEB_PERMISSION && pendingWebPermissionRequest != null) {
            PermissionRequest req = pendingWebPermissionRequest;
            pendingWebPermissionRequest = null;
            grantMatchingWebResources(req);
        } else if (requestCode == REQ_GEO_PERMISSION && pendingGeoCallback != null) {
            boolean ok = hasPermissionGranted(Manifest.permission.ACCESS_FINE_LOCATION)
                    || hasPermissionGranted(Manifest.permission.ACCESS_COARSE_LOCATION);
            pendingGeoCallback.invoke(pendingGeoOrigin, ok, false);
            pendingGeoOrigin = null;
            pendingGeoCallback = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE_CHOOSER || filePathCallback == null) return;

        Uri[] results = null;
        if (resultCode == RESULT_OK) {
            if (data == null || (data.getData() == null && data.getClipData() == null)) {
                if (cameraImageUri != null) {
                    results = new Uri[]{cameraImageUri};
                }
            } else if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                results = new Uri[count];
                for (int i = 0; i < count; i++) {
                    results[i] = data.getClipData().getItemAt(i).getUri();
                }
            } else if (data.getData() != null) {
                results = new Uri[]{data.getData()};
            }
        }

        filePathCallback.onReceiveValue(results);
        filePathCallback = null;
        cameraImageUri = null;
    }

    private void loadInitialContent() {
        if ("file".equalsIgnoreCase(sourceType)) {
            String cleanMain = mainFile == null || mainFile.trim().isEmpty()
                    ? "index.html"
                    : mainFile.trim().replaceAll("^/+", "");
            webView.loadUrl("file:///android_asset/www/" + cleanMain);
            return;
        }

        // Buka URL dari deep link / intent (data URI atau extra "url")
        String url = resolveIntentUrl();
        if (url == null || url.isEmpty()) {
            url = targetUrl == null ? "" : targetUrl.trim();
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "https://" + url;
        }
        webView.loadUrl(url);
    }

    /* Ambil URL yang dikirim lewat deep link / intent. */
    private String resolveIntentUrl() {
        Intent intent = getIntent();
        if (intent == null) return null;

        String url = intent.getStringExtra("url");
        if (url != null && !url.isEmpty()) return url;

        Uri data = intent.getData();
        if (data != null && ("http".equals(data.getScheme()) || "https".equals(data.getScheme()))) {
            return data.toString();
        }
        return null;
    }

    /* Jika aplikasi sudah terbuka dan ada intent baru, buka URL-nya. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String url = resolveIntentUrl();
        if (url != null && !url.isEmpty() && webView != null) {
            webView.loadUrl(url);
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
