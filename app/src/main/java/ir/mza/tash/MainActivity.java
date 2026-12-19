package ir.mza.tash;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import java.net.URISyntaxException;
import java.util.HashMap;
import java.util.Map;

public class MainActivity extends AppCompatActivity {

    private static final String SITE_URL = "https://tashweb.ir/";
    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_WEB_PERMISSIONS = 2001;
    private static final int REQ_STORAGE = 2003;

    private WebView webView;
    private ProgressBar progressBar;
    private FrameLayout offlineOverlay;
    private FrameLayout fullscreenContainer;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> filePathCallback;
    private PermissionRequest pendingWebPermissionRequest;
    private String pendingDownloadUrl;
    private String pendingDownloadMime;
    private String pendingDownloadDisposition;
    private final Map<Long, String> downloadIds = new HashMap<>();
    private BroadcastReceiver downloadReceiver;
    private BillingBridge billing;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        showSystemBars();

        webView = findViewById(R.id.webview);
        progressBar = findViewById(R.id.progress);
        offlineOverlay = findViewById(R.id.offlineOverlay);
        fullscreenContainer = findViewById(R.id.fullscreenContainer);
        Button btnRetry = findViewById(R.id.btnRetry);
        Button btnClose = findViewById(R.id.btnOfflineClose);

        btnRetry.setOnClickListener(v -> {
            if (isOnline()) {
                hideOffline();
                loadOrReload();
            } else {
                Toast.makeText(this, R.string.offline_still, Toast.LENGTH_SHORT).show();
            }
        });
        btnClose.setOnClickListener(v -> finish());

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(webView, true);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        // The site never needs local file:// access; uploads go through content:// URIs.
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        // Lets tashweb.ir know which store build this is (Myket build => Myket in-app payment only).
        String ua = settings.getUserAgentString();
        String tag = " TashApp/" + BuildConfig.VERSION_NAME + " TashMarket/" + BuildConfig.MARKET;
        if (ua == null) ua = "";
        if (!ua.contains("TashMarket/")) settings.setUserAgentString(ua + tag);

        webView.addJavascriptInterface(new TashDownloadBridge(), "TashAndroid");
        billing = new BillingBridge(this, webView);
        webView.addJavascriptInterface(billing, "TashBilling");
        // window.TashPay (payment helper for tashweb.ir) before the site's scripts run.
        final boolean payShimAtStart = BillingWeb.installDocumentStartScript(webView);

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                enqueueDownload(url, contentDisposition, mimeType));

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progressBar.setVisibility(View.GONE);
                if (isOnline()) hideOffline();
                view.evaluateJavascript(
                        "document.querySelectorAll('a[target]').forEach(function(a){a.removeAttribute('target');});"
                                + "window.open=function(u){if(u)location.href=u;return null;};"
                                + "window.TashAndroid && (window.tashDownload = function(url, name){ try { TashAndroid.download(url, name || ''); } catch(e){} });",
                        null);
                if (!payShimAtStart && BillingWeb.isTrusted(url)) view.evaluateJavascript(BillingWeb.SHIM, null);
                CookieManager.getInstance().flush();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                // Only the main page matters; a failed image or script must not cover the app.
                if (request.isForMainFrame() && !isOnline()) showOffline();
            }

            @SuppressWarnings("deprecation")
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M && !isOnline()) showOffline();
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                handler.cancel();
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progressBar.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                progressBar.setProgress(newProgress);
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                WebView popup = new WebView(MainActivity.this);
                popup.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView popupView, WebResourceRequest request) {
                        Uri uri = request.getUrl();
                        if (!handleUrl(uri)) webView.loadUrl(uri.toString());
                        return true;
                    }
                });
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(popup);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                // An unanswered previous callback makes WebView ignore every later upload tap.
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE_CHOOSER);
                } catch (ActivityNotFoundException e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> handleWebPermission(request));
            }

            // Fullscreen only while a video is playing fullscreen; bars come back afterwards.
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fullscreenContainer.setVisibility(View.VISIBLE);
                hideSystemBarsForVideo();
            }

            @Override
            public void onHideCustomView() {
                exitVideoFullscreen();
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (customView != null) {
                    exitVideoFullscreen();
                } else if (offlineOverlay.getVisibility() == View.VISIBLE) {
                    finish();
                } else if (webView.canGoBack()) {
                    webView.goBack();
                } else {
                    finish();
                }
            }
        });

        registerDownloadReceiver();

        if (!isOnline()) {
            showOffline();
            return;
        }
        // The site opens straight away; the microphone is asked for only when the user records audio.
        if (savedInstanceState == null || webView.restoreState(savedInstanceState) == null) {
            webView.loadUrl(SITE_URL);
        }
    }

    /** Forces normal (non-fullscreen) mode: status bar and navigation bar visible, content below them. */
    private void showSystemBars() {
        Window window = getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.addFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
        WindowCompat.setDecorFitsSystemWindows(window, true);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
        controller.show(WindowInsetsCompat.Type.systemBars());
        controller.setAppearanceLightStatusBars(false);
        controller.setAppearanceLightNavigationBars(false);
    }

    private void hideSystemBarsForVideo() {
        Window window = getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_FORCE_NOT_FULLSCREEN);
        WindowInsetsControllerCompat controller =
                WindowCompat.getInsetsController(window, window.getDecorView());
        controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        controller.hide(WindowInsetsCompat.Type.systemBars());
    }

    private void exitVideoFullscreen() {
        if (customView == null) return;
        fullscreenContainer.removeView(customView);
        fullscreenContainer.setVisibility(View.GONE);
        customView = null;
        if (customViewCallback != null) customViewCallback.onCustomViewHidden();
        customViewCallback = null;
        showSystemBars();
    }

    private void loadOrReload() {
        String current = webView.getUrl();
        if (current == null || current.isEmpty() || current.startsWith("about:")) webView.loadUrl(SITE_URL);
        else webView.reload();
    }

    private boolean isOnline() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Network net = cm.getActiveNetwork();
            if (net == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            // Any network with internet counts, VPN included. VALIDATED is deliberately not
            // required: Android's check uses Google servers, which often fail in Iran.
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        }
        NetworkInfo info = cm.getActiveNetworkInfo();
        return info != null && info.isConnected();
    }

    private void showOffline() {
        if (offlineOverlay != null) offlineOverlay.setVisibility(View.VISIBLE);
    }

    private void hideOffline() {
        if (offlineOverlay != null) offlineOverlay.setVisibility(View.GONE);
    }

    private void registerDownloadReceiver() {
        downloadReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (!downloadIds.containsKey(id)) return;
                String mime = downloadIds.remove(id);
                openDownloaded(id, mime);
            }
        };
        // DOWNLOAD_COMPLETE comes from the system download app, a different process.
        // With NOT_EXPORTED it never arrives on Android 14, so the file never opened.
        ContextCompat.registerReceiver(this, downloadReceiver,
                new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_EXPORTED);
    }

    private void openDownloaded(long id, String mime) {
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) return;
        try {
            // content:// URI from DownloadManager works under scoped storage (Android 10+),
            // unlike reading the file path directly.
            Uri uri = dm.getUriForDownloadedFile(id);
            if (uri == null) return;
            String type = dm.getMimeTypeForDownloadedFile(id);
            if (type == null || type.isEmpty()) type = mime;
            if (type == null || type.isEmpty()) type = "*/*";

            Intent open = new Intent(Intent.ACTION_VIEW);
            open.setDataAndType(uri, type);
            open.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(open);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_app_to_open, Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {
        }
    }

    private boolean isOpenable(String name, String mime) {
        String n = name == null ? "" : name.toLowerCase();
        if (n.endsWith(".pdf") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".gif") || n.endsWith(".webp") || n.endsWith(".mp4")
                || n.endsWith(".mp3") || n.endsWith(".txt")) return true;
        if (mime == null) return false;
        return mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/")
                || mime.equals("application/pdf");
    }

    /**
     * Picks the real file name for a download so it never ends up as ".bin":
     * 1) the site's own "name" query parameter (keeps Persian names),
     * 2) RFC 5987 filename*=UTF-8''..., 3) plain filename="...", 4) URLUtil fallback;
     * then makes sure the extension matches the MIME type.
     */
    private String resolveFileName(String url, String contentDisposition, String mimeType) {
        String name = null;
        try {
            Uri u = Uri.parse(url);
            if ("download_media".equals(u.getQueryParameter("action"))) {
                name = u.getQueryParameter("name");
                if (name != null && (name.isEmpty() || "file".equals(name))) name = null;
            }
        } catch (Exception ignored) { }
        if (name == null && contentDisposition != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("filename\\*\\s*=\\s*(?:UTF-8|utf-8)''([^;]+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(contentDisposition);
            if (m.find()) {
                try { name = java.net.URLDecoder.decode(m.group(1).trim().replace("+", "%2B"), "UTF-8"); }
                catch (Exception ignored) { }
            }
            if (name == null) {
                m = java.util.regex.Pattern
                        .compile("filename\\s*=\\s*\"?([^\";]+)\"?", java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(contentDisposition);
                if (m.find()) name = m.group(1).trim();
            }
        }
        if (name == null || name.isEmpty()) name = URLUtil.guessFileName(url, contentDisposition, mimeType);
        if (name == null || name.isEmpty()) name = "tash_file";
        name = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (name.length() > 150) name = name.substring(0, 150);

        // the server always puts the stored file's real extension in filename="..."
        if (contentDisposition != null) {
            java.util.regex.Matcher dm = java.util.regex.Pattern
                    .compile("filename\\s*=\\s*\"?[^\";]*\\.([A-Za-z0-9]{1,8})\"?", java.util.regex.Pattern.CASE_INSENSITIVE)
                    .matcher(contentDisposition);
            if (dm.find()) {
                String realExt = dm.group(1).toLowerCase(java.util.Locale.ROOT);
                int d0 = name.lastIndexOf('.');
                String e0 = d0 > 0 ? name.substring(d0 + 1).toLowerCase(java.util.Locale.ROOT) : "";
                boolean jpg = (e0.equals("jpg") || e0.equals("jpeg")) && (realExt.equals("jpg") || realExt.equals("jpeg"));
                if (!realExt.equals("bin") && !e0.equals(realExt) && !jpg) {
                    name = (e0.equals("bin") ? name.substring(0, d0) : name) + "." + realExt;
                }
            }
        }

        String cleanMime = mimeType == null ? "" : mimeType.split(";")[0].trim().toLowerCase(java.util.Locale.ROOT);
        String mimeExt = cleanMime.isEmpty() || "application/octet-stream".equals(cleanMime) ? null
                : android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(cleanMime);
        int dot = name.lastIndexOf('.');
        String curExt = dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT) : "";
        if (curExt.equals("bin") && mimeExt != null) {
            name = name.substring(0, dot) + "." + mimeExt;
        } else if (curExt.isEmpty() && mimeExt != null) {
            name = name + "." + mimeExt;
        }
        return name;
    }

    private void enqueueDownload(String url, String contentDisposition, String mimeType) {
        if (url == null || url.isEmpty()) return;
        if (!isOnline()) {
            showOffline();
            return;
        }
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show();
            return;
        }

        String fileName = resolveFileName(url, contentDisposition, mimeType);

        if (needsStoragePermission()) {
            pendingDownloadUrl = url;
            pendingDownloadMime = mimeType;
            pendingDownloadDisposition = contentDisposition;
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }

        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            if (mimeType != null && !mimeType.isEmpty()) request.setMimeType(mimeType);
            String cookies = CookieManager.getInstance().getCookie(url);
            if (cookies != null) request.addRequestHeader("Cookie", cookies);
            request.addRequestHeader("User-Agent", webView.getSettings().getUserAgentString());
            request.setDescription(getString(R.string.download_desc));
            request.setTitle(fileName);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) request.allowScanningByMediaScanner();
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);

            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                long id = dm.enqueue(request);
                if (isOpenable(fileName, mimeType)) downloadIds.put(id, mimeType);
                Toast.makeText(this, R.string.download_started, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private boolean needsStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return false;
        return ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    /**
     * @return true when the app handled the link itself, false to let WebView load it normally
     * (keeps redirects and the back history correct).
     */
    private boolean handleUrl(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (scheme.isEmpty() || "about".equals(scheme) || "javascript".equals(scheme)
                || "data".equals(scheme) || "blob".equals(scheme)) return false;

        if ("http".equals(scheme) || "https".equals(scheme)) {
            if (!isOnline()) {
                showOffline();
                return true;
            }
            String path = uri.getPath() != null ? uri.getPath().toLowerCase() : "";
            if (path.matches(".*\\.(jpg|jpeg|png|gif|webp|mp4|webm|mp3|wav|ogg|pdf|zip|rar|doc|docx|xls|xlsx|txt|apk)$")) {
                enqueueDownload(uri.toString(), null, null);
                return true;
            }
            return false;
        }

        // tel:, mailto:, sms:, intent:, tg:, bazaar:, myket: … used to be silently swallowed.
        openExternal(uri);
        return true;
    }

    private void openExternal(Uri uri) {
        try {
            Intent intent;
            if ("intent".equalsIgnoreCase(uri.getScheme())) {
                intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                intent.addCategory(Intent.CATEGORY_BROWSABLE);
                intent.setComponent(null);
                intent.setSelector(null);
                try {
                    startActivity(intent);
                } catch (ActivityNotFoundException e) {
                    String fallback = intent.getStringExtra("browser_fallback_url");
                    if (fallback != null && !fallback.isEmpty()) webView.loadUrl(fallback);
                    else Toast.makeText(this, R.string.no_app_to_open, Toast.LENGTH_SHORT).show();
                }
                return;
            }
            intent = new Intent(Intent.ACTION_VIEW, uri);
            startActivity(intent);
        } catch (ActivityNotFoundException | URISyntaxException e) {
            Toast.makeText(this, R.string.no_app_to_open, Toast.LENGTH_SHORT).show();
        }
    }

    // Microphone (voice messages, meetings) and camera (video meetings).
    private void handleWebPermission(PermissionRequest request) {
        java.util.List<String> wanted = new java.util.ArrayList<>();
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (String resource : request.getResources()) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                wanted.add(resource);
                if (!hasPermission(Manifest.permission.RECORD_AUDIO)) missing.add(Manifest.permission.RECORD_AUDIO);
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                wanted.add(resource);
                if (!hasPermission(Manifest.permission.CAMERA)) missing.add(Manifest.permission.CAMERA);
            }
        }
        if (wanted.isEmpty()) {
            request.deny();
            return;
        }
        if (missing.isEmpty()) {
            request.grant(wanted.toArray(new String[0]));
            return;
        }
        if (pendingWebPermissionRequest != null) pendingWebPermissionRequest.deny();
        pendingWebPermissionRequest = request;
        ActivityCompat.requestPermissions(this, missing.toArray(new String[0]), REQ_WEB_PERMISSIONS);
    }

    private boolean hasPermission(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasMicPermission() {
        return hasPermission(Manifest.permission.RECORD_AUDIO);
    }

    // Grant whatever the user allowed (e.g. microphone only if the camera was refused).
    private void finishWebPermission() {
        PermissionRequest request = pendingWebPermissionRequest;
        pendingWebPermissionRequest = null;
        if (request == null) return;
        java.util.List<String> ok = new java.util.ArrayList<>();
        boolean audioRefused = false;
        for (String resource : request.getResources()) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                if (hasPermission(Manifest.permission.RECORD_AUDIO)) ok.add(resource); else audioRefused = true;
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                if (hasPermission(Manifest.permission.CAMERA)) ok.add(resource);
            }
        }
        if (ok.isEmpty()) request.deny(); else request.grant(ok.toArray(new String[0]));
        if (audioRefused) Toast.makeText(this, R.string.mic_required, Toast.LENGTH_LONG).show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_WEB_PERMISSIONS && pendingWebPermissionRequest != null) {
            finishWebPermission();
        } else if (requestCode == REQ_STORAGE && pendingDownloadUrl != null) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                enqueueDownload(pendingDownloadUrl, pendingDownloadDisposition, pendingDownloadMime);
            } else {
                Toast.makeText(this, R.string.download_permission_denied, Toast.LENGTH_LONG).show();
            }
            pendingDownloadUrl = null;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) results = new Uri[]{data.getData()};
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) webView.saveState(outState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (customView == null) showSystemBars();
        if (webView != null) webView.onResume();
        if (isOnline() && offlineOverlay != null && offlineOverlay.getVisibility() == View.VISIBLE) {
            hideOffline();
            loadOrReload();
        }
    }

    @Override
    protected void onPause() {
        CookieManager.getInstance().flush();
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (downloadReceiver != null) {
            try { unregisterReceiver(downloadReceiver); } catch (Exception ignored) {}
        }
        if (billing != null) billing.disconnect();
        if (webView != null) {
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private class TashDownloadBridge {
        @android.webkit.JavascriptInterface
        public void download(String url, String suggestedName) {
            runOnUiThread(() -> {
                String disposition = null;
                if (suggestedName != null && !suggestedName.isEmpty()) {
                    String safe = suggestedName.replaceAll("[\"\\\\/\\r\\n]", "_");
                    disposition = "attachment; filename=\"" + safe + "\"";
                }
                enqueueDownload(url, disposition, null);
            });
        }
    }
}
