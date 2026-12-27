package com.ceejayjose.bayani;

import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Checks the public GitHub Releases feed, downloads a newer signed APK,
 * verifies it, and hands it to Android's package installer.
 *
 * Android does not allow a normal sideloaded app to replace itself silently:
 * the user confirms the update in the system installer, and may first need to
 * allow "Install unknown apps" for BAYANI.
 */
final class UpdateManager {
    private static final String TAG = "BAYANI-UPDATER";
    private static final String PREFS = "bayani_updater";
    private static final String KEY_LAST_CHECK = "last_check_ms";
    private static final String KEY_DISMISSED_CODE = "dismissed_version_code";
    private static final long CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final long AUTO_CHECK_DELAY_MS = 1800L;
    private static final String APK_MIME = ApkContentProvider.APK_MIME_TYPE;

    private final MainActivity activity;
    private final SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private boolean checkInFlight;
    private boolean downloadInFlight;
    private boolean resumed;
    private volatile boolean destroyed;
    private boolean waitingForInstallPermission;
    private GitHubReleaseClient.UpdateInfo pendingPermissionUpdate;
    private GitHubReleaseClient.UpdateInfo readyToInstall;
    private AlertDialog messageDialog;
    private AlertDialog updateDialog;
    private ProgressDialog progressDialog;

    private final Runnable autoCheckRunnable = new Runnable() {
        @Override
        public void run() {
            maybeAutoCheck();
        }
    };

    UpdateManager(MainActivity activity) {
        this.activity = activity;
        this.prefs = activity.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    void onResume() {
        if (destroyed) {
            return;
        }
        resumed = true;

        if (waitingForInstallPermission) {
            waitingForInstallPermission = false;
            GitHubReleaseClient.UpdateInfo info = pendingPermissionUpdate;
            pendingPermissionUpdate = null;
            if (info != null) {
                if (canInstallPackages()) {
                    downloadAndInstall(info);
                } else {
                    toast("Hindi pa pinapayagan ang BAYANI na mag-install ng update.");
                }
            }
        }

        if (readyToInstall != null) {
            GitHubReleaseClient.UpdateInfo info = readyToInstall;
            readyToInstall = null;
            if (canInstallPackages()) {
                launchInstaller();
            } else {
                pendingPermissionUpdate = info;
                waitingForInstallPermission = true;
                if (!openInstallPermissionSettings()) {
                    waitingForInstallPermission = false;
                    pendingPermissionUpdate = null;
                    showMessage("Hindi mabuksan ang setting",
                            "Buksan ang Settings > Apps > Special app access > Install unknown apps > BAYANI, pahintulutan ito, at pindutin muli ang CHECK UPDATE.");
                }
            }
        }

        mainHandler.removeCallbacks(autoCheckRunnable);
        mainHandler.postDelayed(autoCheckRunnable, AUTO_CHECK_DELAY_MS);
    }

    void onPause() {
        resumed = false;
        mainHandler.removeCallbacks(autoCheckRunnable);
    }

    void shutdown() {
        destroyed = true;
        resumed = false;
        mainHandler.removeCallbacks(autoCheckRunnable);
        executor.shutdownNow();
        dismissMessageDialog();
        dismissUpdateDialog();
        dismissProgressDialog();
    }

    /** Called by the BAYANI "CHECK UPDATE" button in the game's Settings. */
    void checkManually() {
        if (destroyed) {
            return;
        }
        if (downloadInFlight) {
            toast("Nagda-download pa ang update.");
            return;
        }
        if (checkInFlight) {
            toast("Hinihintay pa ang sagot...");
            return;
        }
        if ((updateDialog != null && updateDialog.isShowing())
                || (progressDialog != null && progressDialog.isShowing())) {
            return;
        }
        dismissMessageDialog();
        toast("Chine-check ang bagong bersyon...");
        checkForUpdate(true);
    }

    private void maybeAutoCheck() {
        if (destroyed || !resumed || checkInFlight || downloadInFlight
                || readyToInstall != null || waitingForInstallPermission) {
            return;
        }
        if ((updateDialog != null && updateDialog.isShowing())
                || (progressDialog != null && progressDialog.isShowing())) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = prefs.getLong(KEY_LAST_CHECK, 0L);
        if (last > 0L && now >= last && now - last < CHECK_INTERVAL_MS) {
            return;
        }
        checkForUpdate(false);
    }

    private void checkForUpdate(final boolean manual) {
        if (destroyed || checkInFlight) {
            return;
        }
        checkInFlight = true;
        prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                GitHubReleaseClient.UpdateInfo found = null;
                IOException failure = null;
                try {
                    found = GitHubReleaseClient.fetchLatest();
                } catch (IOException e) {
                    failure = e;
                    Log.w(TAG, "Update check failed: " + e.getMessage());
                }
                final GitHubReleaseClient.UpdateInfo info = found;
                final IOException error = failure;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        onCheckFinished(manual, info, error);
                    }
                });
            }
        });
    }

    private void onCheckFinished(boolean manual, GitHubReleaseClient.UpdateInfo info,
                                 IOException failure) {
        checkInFlight = false;
        if (destroyed) {
            return;
        }
        long installedCode = installedVersionCode();
        if (info != null && info.versionCode > installedCode) {
            if (!manual && prefs.getInt(KEY_DISMISSED_CODE, 0) == info.versionCode) {
                return;
            }
            showUpdateDialog(info);
            return;
        }
        if (!manual) {
            return;
        }
        if (failure != null) {
            showMessage("Hindi ma-check ang update",
                    "Siguraduhing may internet connection ang phone at subukan muli.");
        } else if (info == null) {
            showMessage("Wala pang update",
                    "Wala pang bagong release na available.");
        } else {
            showMessage("Nasa pinakabagong bersyon ka na",
                    "BAYANI " + installedVersionName()
                            + " ang naka-install. Wala pang mas bagong release.");
        }
    }

    private void showUpdateDialog(final GitHubReleaseClient.UpdateInfo info) {
        if (destroyed) {
            return;
        }
        dismissMessageDialog();
        StringBuilder message = new StringBuilder();
        message.append("May bagong bersyon ang BAYANI.\n\n");
        message.append("Naka-install: ").append(installedVersionName()).append("\n");
        message.append("Bagong bersyon: ").append(info.versionName).append("\n\n");
        if (!info.notes.isEmpty()) {
            message.append(info.notes).append("\n\n");
        }
        message.append("I-download at i-install ngayon?");

        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle("May bagong BAYANI!");
        builder.setMessage(message.toString());
        builder.setPositiveButton("I-UPDATE", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                requestUpdateInstall(info);
            }
        });
        builder.setNegativeButton("MAMAYA", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                rememberDismissed(info.versionCode);
            }
        });
        builder.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override
            public void onCancel(DialogInterface dialog) {
                rememberDismissed(info.versionCode);
            }
        });
        final AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface ignored) {
                if (updateDialog == dialog) {
                    updateDialog = null;
                }
            }
        });
        updateDialog = dialog;
        dialog.show();
    }

    private void rememberDismissed(int versionCode) {
        prefs.edit().putInt(KEY_DISMISSED_CODE, versionCode).apply();
    }

    private void requestUpdateInstall(GitHubReleaseClient.UpdateInfo info) {
        if (destroyed) {
            return;
        }
        if (!canInstallPackages()) {
            pendingPermissionUpdate = info;
            waitingForInstallPermission = true;
            if (!openInstallPermissionSettings()) {
                waitingForInstallPermission = false;
                pendingPermissionUpdate = null;
                showMessage("Hindi mabuksan ang setting",
                        "Buksan ang Settings > Apps > Special app access > Install unknown apps > BAYANI, pahintulutan ito, at pindutin muli ang CHECK UPDATE.");
            }
            return;
        }
        downloadAndInstall(info);
    }

    private boolean canInstallPackages() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || activity.getPackageManager().canRequestPackageInstalls();
    }

    private boolean openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return false;
        }
        Intent intent = new Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.getPackageName()));
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Cannot open install permission settings: " + e.getMessage());
            return false;
        }
    }

    private void downloadAndInstall(final GitHubReleaseClient.UpdateInfo info) {
        if (destroyed || downloadInFlight) {
            return;
        }
        downloadInFlight = true;
        final File apk = ApkContentProvider.getUpdateFile(activity);
        final File dir = apk.getParentFile();
        if (dir == null || (!dir.exists() && !dir.mkdirs())) {
            downloadInFlight = false;
            showMessage("Hindi magawa ang update folder",
                    "Hindi mabuo ang folder para sa update. Subukan muli.");
            return;
        }
        final File part = new File(dir, apk.getName() + ".part");
        if (part.exists()) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
        showDownloadProgress(info);

        final GitHubReleaseClient.ProgressListener listener =
                new GitHubReleaseClient.ProgressListener() {
                    private long lastPost;

                    @Override
                    public void onProgress(final long bytesRead, final long totalBytes) {
                        long now = SystemClock.elapsedRealtime();
                        if (bytesRead == totalBytes || now - lastPost >= 150L) {
                            lastPost = now;
                            mainHandler.post(new Runnable() {
                                @Override
                                public void run() {
                                    updateDownloadProgress(info, bytesRead, totalBytes);
                                }
                            });
                        }
                    }
                };

        executor.execute(new Runnable() {
            @Override
            public void run() {
                IOException failure = null;
                try {
                    GitHubReleaseClient.downloadToFile(info.apkUrl, part, listener);
                    if (info.apkSize > 0L && part.length() != info.apkSize) {
                        throw new IOException("Hindi tugma ang laki ng download");
                    }
                    String hash = GitHubReleaseClient.sha256(part);
                    if (!info.sha256.equalsIgnoreCase(hash)) {
                        Log.w(TAG, "Update APK checksum mismatch");
                        throw new IOException("Hindi ma-verify ang update");
                    }
                    if (!isDownloadedApkValid(part, info)) {
                        Log.w(TAG, "Update APK validation failed");
                        throw new IOException("Hindi ma-verify ang update");
                    }
                    if (apk.exists() && !apk.delete()) {
                        throw new IOException("Hindi ma-replace ang lumang update file");
                    }
                    if (!part.renameTo(apk)) {
                        throw new IOException("Hindi maitabi ang update APK");
                    }
                } catch (IOException e) {
                    failure = e;
                    if (part.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                    }
                    Log.w(TAG, "Update download failed: " + e.getMessage());
                }
                final IOException error = failure;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        onDownloadFinished(info, error);
                    }
                });
            }
        });
    }

    private void onDownloadFinished(GitHubReleaseClient.UpdateInfo info, IOException error) {
        downloadInFlight = false;
        dismissProgressDialog();
        if (destroyed) {
            return;
        }
        if (error != null) {
            Log.w(TAG, "Update failed: " + error.getMessage());
            showMessage("Hindi natapos ang update",
                    "Hindi na-download o na-verify ang update. "
                            + "Subukan muli kapag may stable na internet.");
            return;
        }
        if (!resumed) {
            readyToInstall = info;
            return;
        }
        if (!canInstallPackages()) {
            pendingPermissionUpdate = info;
            waitingForInstallPermission = true;
            if (!openInstallPermissionSettings()) {
                waitingForInstallPermission = false;
                pendingPermissionUpdate = null;
                showMessage("Hindi mabuksan ang setting",
                        "Pahintulutan ang BAYANI na mag-install ng update sa Settings, pagkatapos ay pindutin muli ang CHECK UPDATE.");
            }
            return;
        }
        launchInstaller();
    }

    private void launchInstaller() {
        File apk = ApkContentProvider.getUpdateFile(activity);
        if (!apk.isFile()) {
            showMessage("Wala ang update file",
                    "Pindutin muli ang CHECK UPDATE para i-download itong update.");
            return;
        }
        Uri uri = ApkContentProvider.getUpdateUri(activity);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(uri, APK_MIME);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri("BAYANI update", uri));
        try {
            activity.startActivity(intent);
            toast("Kumpirmahin ang Update sa system installer.");
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "No package installer available: " + e.getMessage());
            showMessage("Hindi mabuksan ang installer",
                    "Walang system package installer na mahanap para sa update.");
        }
    }

    private void showDownloadProgress(GitHubReleaseClient.UpdateInfo info) {
        if (destroyed) {
            return;
        }
        dismissProgressDialog();
        progressDialog = new ProgressDialog(activity);
        progressDialog.setTitle("Ina-update ang BAYANI");
        progressDialog.setMessage("Nagda-download ng bersyon " + info.versionName + "...");
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progressDialog.setMax(100);
        progressDialog.setProgress(0);
        progressDialog.setIndeterminate(false);
        progressDialog.setCancelable(false);
        progressDialog.setCanceledOnTouchOutside(false);
        progressDialog.show();
    }

    private void updateDownloadProgress(GitHubReleaseClient.UpdateInfo info,
                                        long bytesRead, long totalBytes) {
        if (destroyed || progressDialog == null) {
            return;
        }
        if (totalBytes > 0L) {
            int percent = (int) Math.min(100L, Math.max(0L, bytesRead * 100L / totalBytes));
            progressDialog.setProgress(percent);
            progressDialog.setMessage(
                    "Nagda-download ng BAYANI " + info.versionName + "... " + percent + "%");
        } else {
            progressDialog.setMessage("Nagda-download ng BAYANI " + info.versionName
                    + "... " + (bytesRead / (1024L * 1024L)) + " MB");
        }
    }

    private boolean isDownloadedApkValid(File apkFile, GitHubReleaseClient.UpdateInfo info) {
        PackageManager pm = activity.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES
                : PackageManager.GET_SIGNATURES;
        PackageInfo archive = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
        if (archive == null) {
            Log.w(TAG, "Update APK is unreadable");
            return false;
        }
        if (!activity.getPackageName().equals(archive.packageName)) {
            Log.w(TAG, "Update APK package name mismatch");
            return false;
        }
        long archiveCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? archive.getLongVersionCode()
                : archive.versionCode;
        if (archiveCode != info.versionCode) {
            Log.w(TAG, "Update APK version does not match metadata");
            return false;
        }
        try {
            PackageInfo current = pm.getPackageInfo(activity.getPackageName(), flags);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (current.signingInfo == null || archive.signingInfo == null
                        || !sameSignature(current.signingInfo.getApkContentsSigners(),
                                archive.signingInfo.getApkContentsSigners())) {
                    Log.w(TAG, "Update APK signer does not match the installed app");
                    return false;
                }
            } else if (!sameSignature(current.signatures, archive.signatures)) {
                Log.w(TAG, "Update APK signer does not match the installed app");
                return false;
            }
        } catch (PackageManager.NameNotFoundException e) {
            Log.w(TAG, "Cannot read installed package information");
            return false;
        }
        return true;
    }

    private static boolean sameSignature(Signature[] first, Signature[] second) {
        return first != null && second != null
                && first.length == 1 && second.length == 1
                && Arrays.equals(first[0].toByteArray(), second[0].toByteArray());
    }

    private long installedVersionCode() {
        try {
            PackageInfo info = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? info.getLongVersionCode()
                    : info.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return 0L;
        }
    }

    private String installedVersionName() {
        try {
            String version = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0).versionName;
            return version == null || version.isEmpty() ? "?" : version;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private void showMessage(String title, String message) {
        if (destroyed) {
            return;
        }
        dismissMessageDialog();
        messageDialog = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", null)
                .create();
        messageDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            @Override
            public void onDismiss(DialogInterface dialog) {
                if (messageDialog == dialog) {
                    messageDialog = null;
                }
            }
        });
        messageDialog.show();
    }

    private void dismissMessageDialog() {
        if (messageDialog != null) {
            messageDialog.dismiss();
            messageDialog = null;
        }
    }

    private void dismissUpdateDialog() {
        if (updateDialog != null) {
            updateDialog.dismiss();
            updateDialog = null;
        }
    }

    private void dismissProgressDialog() {
        if (progressDialog != null) {
            progressDialog.dismiss();
            progressDialog = null;
        }
    }

    private void toast(String text) {
        if (!destroyed) {
            Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
        }
    }
}
