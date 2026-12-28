package com.ceejayjose.bayani;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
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
import android.widget.Button;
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
    private FrameLayout introLayer;
    private AspectTextureView introTextureView;
    private MediaPlayer introMediaPlayer;
    private Surface introSurface;
    private boolean introActive;
    private boolean activityResumed;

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
        startIntroVideo();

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
     * Plays the supplied sword-and-ash title video before the game is loaded.
     * The game WebView and its update check do not start until the video ends,
     * fails, or the user taps SKIP INTRO.
     */
    private void startIntroVideo() {
        introActive = true;

        introLayer = new FrameLayout(this);
        introLayer.setBackgroundColor(Color.BLACK);

        introTextureView = new AspectTextureView(this);
        introTextureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surfaceTexture, int width, int height) {
                prepareIntroPlayer(surfaceTexture);
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surfaceTexture, int width, int height) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surfaceTexture) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surfaceTexture) {
            }
        });
        FrameLayout.LayoutParams videoParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER);
        introLayer.addView(introTextureView, videoParams);

        Button skip = new Button(this);
        skip.setText("SKIP INTRO");
        skip.setAllCaps(false);
        skip.setTextColor(Color.WHITE);
        skip.setTextSize(14f);
        skip.setPadding(dp(18), dp(8), dp(18), dp(8));
        skip.setMinimumWidth(0);
        skip.setMinimumHeight(0);
        GradientDrawable skipBackground = new GradientDrawable();
        skipBackground.setColor(Color.argb(150, 0, 0, 0));
        skipBackground.setCornerRadius(dp(10));
        skipBackground.setStroke(dp(1), Color.argb(180, 201, 154, 73));
        skip.setBackground(skipBackground);
        skip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishIntroVideo();
            }
        });
        FrameLayout.LayoutParams skipParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.BOTTOM);
        int margin = dp(24);
        skipParams.setMargins(margin, margin, margin, margin);
        introLayer.addView(skip, skipParams);

        root.addView(introLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /**
     * Uses a TextureView instead of a SurfaceView/VideoView: a TextureView is
     * composited inside the normal view hierarchy, so the video, WebView and
     * SKIP INTRO button do not fight over separate surface layers.
     */
    private void prepareIntroPlayer(SurfaceTexture surfaceTexture) {
        if (!introActive || introMediaPlayer != null || isFinishing() || isDestroyed()) {
            return;
        }
        MediaPlayer player = null;
        try {
            player = MediaPlayer.create(this, R.raw.forged_blade_intro);
            if (player == null) {
                Log.e(TAG, "Could not create intro media player");
                finishIntroVideo();
                return;
            }
            introSurface = new Surface(surfaceTexture);
            player.setSurface(introSurface);
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    finishIntroVideo();
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    Log.e(TAG, "Intro video error: " + what + "/" + extra);
                    finishIntroVideo();
                    return true;
                }
            });
            player.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer mp, int width, int height) {
                    if (introTextureView != null) {
                        introTextureView.setVideoSize(width, height);
                    }
                }
            });
            introMediaPlayer = player;
            if (introTextureView != null) {
                introTextureView.setVideoSize(player.getVideoWidth(), player.getVideoHeight());
            }
            if (activityResumed) {
                player.start();
            }
        } catch (Exception e) {
            Log.e(TAG, "Intro video could not start", e);
            if (player != null) {
                try {
                    player.release();
                } catch (Exception ignored) {
                    // Nothing left to release.
                }
            }
            releaseIntroMedia();
            finishIntroVideo();
        }
    }

    private void releaseIntroMedia() {
        if (introMediaPlayer != null) {
            introMediaPlayer.setOnCompletionListener(null);
            introMediaPlayer.setOnErrorListener(null);
            introMediaPlayer.setOnVideoSizeChangedListener(null);
            try {
                if (introMediaPlayer.isPlaying()) {
                    introMediaPlayer.stop();
                }
            } catch (Exception ignored) {
                // The player may already be in an error or completed state.
            }
            try {
                introMediaPlayer.release();
            } catch (Exception ignored) {
                // Nothing left to release.
            }
            introMediaPlayer = null;
        }
        if (introSurface != null) {
            try {
                introSurface.release();
            } catch (Exception ignored) {
                // Surface already released.
            }
            introSurface = null;
        }
    }

    private void finishIntroVideo() {
        if (!introActive) {
            return;
        }
        introActive = false;
        releaseIntroMedia();
        if (introTextureView != null) {
            introTextureView.setSurfaceTextureListener(null);
            introTextureView = null;
        }
        if (introLayer != null && root != null) {
            root.removeView(introLayer);
        }
        introLayer = null;

        if (!isFinishing() && !isDestroyed()) {
            if (webView != null && webView.getUrl() == null) {
                webView.loadUrl(ENTRY_URL);
            }
            if (updateManager != null && activityResumed) {
                updateManager.onResume();
            }
            applyImmersiveMode();
        }
    }

    /**
     * TextureView that measures itself to the video's aspect ratio, matching
     * VideoView's fit-center behavior without using a separate SurfaceView.
     */
    private static final class AspectTextureView extends TextureView {
        private int videoWidth;
        private int videoHeight;

        AspectTextureView(Context context) {
            super(context);
        }

        void setVideoSize(int width, int height) {
            if (width > 0 && height > 0
                    && (width != videoWidth || height != videoHeight)) {
                videoWidth = width;
                videoHeight = height;
                requestLayout();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = getDefaultSize(videoWidth, widthMeasureSpec);
            int height = getDefaultSize(videoHeight, heightMeasureSpec);
            if (videoWidth > 0 && videoHeight > 0
                    && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY
                    && MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
                int maxWidth = MeasureSpec.getSize(widthMeasureSpec);
                int maxHeight = MeasureSpec.getSize(heightMeasureSpec);
                if ((long) videoWidth * maxHeight > (long) maxWidth * videoHeight) {
                    width = maxWidth;
                    height = (int) ((long) maxWidth * videoHeight / videoWidth);
                } else {
                    height = maxHeight;
                    width = (int) ((long) maxHeight * videoWidth / videoHeight);
                }
            }
            setMeasuredDimension(width, height);
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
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
     * Adds the native-backed CHECK UPDATE button to the HTML settings footer
     * without changing the bundled game file on disk.
     */
    private void injectUpdateSetting() {
        if (webView == null) {
            return;
        }
        String version = currentVersionName();
        String tooltip = JSONObject.quote(
                "Bersyon " + version + " - Awtomatikong update");
        String js = "(function(){"
                + "var st=document.getElementById('bayaniFooterStyle');"
                + "if(!st){st=document.createElement('style');st.id='bayaniFooterStyle';"
                + "st.textContent='.settings-close-btn{color:#ffffff !important;"
                + "text-shadow:0 1px 2px rgba(0,0,0,0.7) !important;}';"
                + "document.head.appendChild(st);}"
                + "if(document.getElementById('btnAppUpdate'))return;"
                + "var foot=document.querySelector('#settingsModal .settings-foot');"
                + "if(!foot)return;"
                + "var b=document.createElement('button');b.type='button';b.id='btnAppUpdate';"
                + "b.className='settings-close-btn';"
                + "b.textContent='CHECK UPDATE';"
                + "b.title=" + tooltip + ";"
                + "b.addEventListener('click',function(ev){ev.preventDefault();"
                + "location.href='bayani://check-update';});"
                + "foot.insertBefore(b,foot.firstChild);"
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
        activityResumed = true;
        if (webView != null) {
            webView.onResume();
            webView.resumeTimers();
        }
        applyImmersiveMode();
        if (introActive) {
            if (introMediaPlayer != null && !introMediaPlayer.isPlaying()) {
                try {
                    introMediaPlayer.start();
                } catch (Exception e) {
                    Log.e(TAG, "Intro video could not resume", e);
                    finishIntroVideo();
                }
            }
        } else if (updateManager != null) {
            updateManager.onResume();
        }
    }

    @Override
    protected void onPause() {
        activityResumed = false;
        if (introActive && introMediaPlayer != null) {
            try {
                if (introMediaPlayer.isPlaying()) {
                    introMediaPlayer.pause();
                }
            } catch (Exception e) {
                Log.w(TAG, "Could not pause intro video", e);
            }
        }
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
        introActive = false;
        releaseIntroMedia();
        if (introTextureView != null) {
            introTextureView.setSurfaceTextureListener(null);
            introTextureView = null;
        }
        if (introLayer != null && root != null) {
            root.removeView(introLayer);
        }
        introLayer = null;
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
