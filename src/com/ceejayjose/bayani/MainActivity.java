package com.ceejayjose.bayani;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;

/**
 * WebView host for the BAYANI game.
 *
 * The game is bundled in assets/index.html, including all artwork and audio.
 * The WebView itself stays offline; the native UpdateManager is the only
 * component that contacts GitHub, and only to check for app updates.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "BAYANI";
    private static final String ENTRY_URL = "file:///android_asset/index.html";

    private FrameLayout root;
    private WebView webView;
    private FullscreenChromeClient chromeClient;
    private UpdateManager updateManager;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private AlertDialog exitDialog;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attrs);
        }

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setLongClickable(false);
        webView.setHapticFeedbackEnabled(false);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setGeolocationEnabled(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setTextZoom(100);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.setSafeBrowsingEnabled(true);
        }

        updateManager = new UpdateManager(this);
        webView.setWebViewClient(new LocalOnlyWebViewClient());
        chromeClient = new FullscreenChromeClient();
        webView.setWebChromeClient(chromeClient);

        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        applyImmersiveMode();
        webView.loadUrl(ENTRY_URL);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    new OnBackInvokedCallback() {
                        @Override
                        public void onBackInvoked() {
                            handleBackRequest();
                        }
                    });
        }
    }

    /**
     * Lets the page use the HTML Fullscreen API (the game's fullscreen button
     * and HTML5 video) without ever leaving the WebView.
     */
    private final class FullscreenChromeClient extends WebChromeClient {
        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customViewCallback = callback;
            webView.setVisibility(View.GONE);
            root.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            applyImmersiveMode();
        }

        @Override
        public void onHideCustomView() {
            hideCustomView();
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage message) {
            if (message.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                Log.e(TAG, message.message() + " (line " + message.lineNumber() + ")");
            }
            return true;
        }
    }

    private void hideCustomView() {
        if (customView == null) {
            return;
        }
        root.removeView(customView);
        customView = null;
        webView.setVisibility(View.VISIBLE);
        webView.requestFocus();
        WebChromeClient.CustomViewCallback callback = customViewCallback;
        customViewCallback = null;
        if (callback != null) {
            callback.onCustomViewHidden();
        }
        applyImmersiveMode();
    }

    /**
     * The game is completely self-contained. Only its bundled files are
     * allowed; inline data:, blob: and about: resources are also permitted.
     */
    private final class LocalOnlyWebViewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (handleUpdateUri(request.getUrl())) {
                return true;
            }
            return !isAllowedUri(request.getUrl());
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            if (handleUpdateUri(Uri.parse(url))) {
                return true;
            }
            return !isAllowedUri(Uri.parse(url));
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (isAllowedUri(uri)) {
                return null;
            }
            byte[] body = "Blocked by BAYANI offline policy".getBytes(StandardCharsets.UTF_8);
            return new WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    403,
                    "Blocked",
                    Collections.<String, String>emptyMap(),
                    new ByteArrayInputStream(body));
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            if (ENTRY_URL.equals(url)) {
                injectUpdateSetting();
            }
        }
    }

    private boolean handleUpdateUri(Uri uri) {
        if (uri != null && "bayani".equals(uri.getScheme())
                && "check-update".equals(uri.getHost())) {
            if (updateManager != null) {
                updateManager.checkManually();
            }
            return true;
        }
        return false;
    }

    private static boolean isAllowedUri(Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme();
        if ("file".equals(scheme)) {
            String path = uri.getPath();
            return path != null
                    && path.startsWith("/android_asset/")
                    && !path.contains("..");
        }
        return "data".equals(scheme) || "blob".equals(scheme) || "about".equals(scheme);
    }

    /**
     * Adds a small native-backed "App Updates" card to the HTML settings
     * screen without changing the bundled game file on disk.
     */
    private void injectUpdateSetting() {
        if (webView == null) {
            return;
        }
        String version = currentVersionName();
        String description = JSONObject.quote(
                "Bersyon " + version + " - Awtomatikong update mula sa GitHub");
        String js = "(function(){"
                + "if(document.getElementById('btnAppUpdate'))return;"
                + "var col=document.querySelector('#settingsModal .settings-col');"
                + "if(!col)return;"
                + "var g=document.createElement('div');g.className='settings-group';"
                + "g.id='appUpdateGroup';"
                + "var title=document.createElement('div');"
                + "title.className='settings-group-title';title.textContent='App Updates';"
                + "g.appendChild(title);"
                + "var row=document.createElement('div');row.className='st-row';"
                + "row.style.cursor='default';"
                + "var lab=document.createElement('span');lab.className='st-label';"
                + "var name=document.createElement('span');name.className='st-name';"
                + "name.textContent='GitHub Auto-Update';"
                + "var desc=document.createElement('span');desc.className='st-desc';"
                + "desc.textContent=" + description + ";"
                + "lab.appendChild(name);lab.appendChild(desc);row.appendChild(lab);"
                + "var b=document.createElement('button');b.type='button';b.id='btnAppUpdate';"
                + "b.className='btn-brass';"
                + "b.style.cssText='padding:7px 14px;font-size:12px;min-width:118px;letter-spacing:0.6px;';"
                + "b.textContent='CHECK UPDATE';"
                + "b.addEventListener('click',function(ev){ev.preventDefault();"
                + "location.href='bayani://check-update';});"
                + "row.appendChild(b);g.appendChild(row);col.appendChild(g);"
                + "})()";
        webView.evaluateJavascript(js, null);
    }

    private String currentVersionName() {
        try {
            String version = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
            return version == null || version.isEmpty() ? "?" : version;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private void applyImmersiveMode() {
        Window window = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.resumeTimers();
        }
        applyImmersiveMode();
        if (updateManager != null) {
            updateManager.onResume();
        }
    }

    @Override
    protected void onPause() {
        if (updateManager != null) {
            updateManager.onPause();
        }
        if (webView != null) {
            webView.onPause();
            webView.pauseTimers();
        }
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyImmersiveMode();
    }

    /**
     * Back opens a native confirmation dialog instead of closing immediately.
     * If the confirmation is already visible, Back dismisses it (cancel).
     */
    private void handleBackRequest() {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (exitDialog != null && exitDialog.isShowing()) {
            exitDialog.dismiss();
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle("Lumabas sa BAYANI?");
        builder.setMessage("Sigurado ka bang gusto mong lumabas sa laro?");
        builder.setPositiveButton("LUMABAS", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                exitDialog = null;
                finishAndRemoveTask();
            }
        });
        builder.setNegativeButton("MANATILI", null);
        builder.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialog) {
                exitDialog = null;
            }
        });
        exitDialog = builder.create();
        exitDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (exitDialog == dialog) {
                    exitDialog = null;
                }
            }
        });
        exitDialog.show();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleBackRequest();
    }

    @Override
    protected void onDestroy() {
        if (exitDialog != null) {
            exitDialog.dismiss();
            exitDialog = null;
        }
        if (updateManager != null) {
            updateManager.shutdown();
            updateManager = null;
        }
        if (root != null && customView != null) {
            root.removeView(customView);
            customView = null;
            customViewCallback = null;
        }
        if (webView != null) {
            webView.stopLoading();
            if (root != null) {
                root.removeView(webView);
            }
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
