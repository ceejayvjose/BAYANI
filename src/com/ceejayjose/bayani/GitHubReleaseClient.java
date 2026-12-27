package com.ceejayjose.bayani;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * Reads the latest stable release from the public BAYANI GitHub repository.
 *
 * This class only depends on Java and org.json so the release-feed logic can
 * also be exercised on the desktop JVM.
 */
final class GitHubReleaseClient {
    static final String OWNER = "ceejayvjose";
    static final String REPO = "BAYANI";
    static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest";
    static final String METADATA_ASSET = "update.json";
    static final String APK_ASSET = "BAYANI.apk";

    private static final String USER_AGENT = "BAYANI-Android-Updater";
    private static final int MAX_REDIRECTS = 6;
    private static final int MAX_RELEASE_BYTES = 512 * 1024;
    private static final int MAX_METADATA_BYTES = 64 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;

    interface ProgressListener {
        void onProgress(long bytesRead, long totalBytes);
    }

    static final class UpdateInfo {
        int versionCode;
        String versionName;
        String notes;
        String apkUrl;
        String sha256;
        long apkSize;
        String tagName;
    }

    private GitHubReleaseClient() {
    }

    /**
     * @return the latest stable release, or {@code null} when the repository
     *         has no published releases yet.
     */
    static UpdateInfo fetchLatest() throws IOException {
        byte[] releaseBytes = getBytes(
                LATEST_RELEASE_URL, "application/vnd.github+json", MAX_RELEASE_BYTES);
        if (releaseBytes == null) {
            return null;
        }
        try {
            JSONObject release = new JSONObject(new String(releaseBytes, StandardCharsets.UTF_8));
            JSONArray assets = release.optJSONArray("assets");
            String metadataUrl = null;
            String apkUrl = null;
            long apkSize = 0L;

            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) {
                        continue;
                    }
                    String name = asset.optString("name", "");
                    if (METADATA_ASSET.equals(name)) {
                        metadataUrl = asset.optString("browser_download_url", "");
                    } else if (APK_ASSET.equals(name)) {
                        apkUrl = asset.optString("browser_download_url", "");
                        apkSize = asset.optLong("size", 0L);
                    }
                }
            }

            if (isBlank(metadataUrl) || isBlank(apkUrl)) {
                throw new IOException("Release assets are incomplete");
            }

            byte[] metadataBytes = getBytes(
                    metadataUrl, "application/octet-stream", MAX_METADATA_BYTES);
            if (metadataBytes == null) {
                throw new IOException("Update metadata was not found");
            }
            JSONObject metadata = new JSONObject(new String(metadataBytes, StandardCharsets.UTF_8));

            UpdateInfo info = new UpdateInfo();
            info.versionCode = metadata.getInt("versionCode");
            info.versionName = metadata.getString("versionName").trim();
            info.notes = metadata.optString("notes", "").trim();
            info.sha256 = metadata.getString("sha256").trim().toLowerCase(Locale.US);
            info.apkUrl = apkUrl;
            info.apkSize = apkSize;
            info.tagName = release.optString("tag_name", "");

            if (info.versionCode <= 0
                    || info.versionName.isEmpty()
                    || !info.sha256.matches("[0-9a-f]{64}")
                    || !isAllowedUrl(new URL(info.apkUrl))) {
                throw new IOException("Update metadata is invalid");
            }
            long declaredSize = metadata.optLong("sizeBytes", apkSize);
            if (apkSize > 0 && declaredSize > 0 && declaredSize != apkSize) {
                throw new IOException("Update size does not match the release asset");
            }
            return info;
        } catch (JSONException e) {
            throw new IOException("Invalid GitHub release JSON", e);
        }
    }

    /**
     * GET a GitHub URL and follow only HTTPS redirects that stay on GitHub.
     * A 404 response is returned as {@code null}.
     */
    static byte[] getBytes(String urlString, String accept, int maxBytes) throws IOException {
        HttpURLConnection connection = open(urlString, accept);
        if (connection == null) {
            return null;
        }
        try {
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[16 * 1024];
                int read;
                int total = 0;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        throw new IOException("GitHub response was too large");
                    }
                    out.write(buffer, 0, read);
                }
                return out.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }

    static void downloadToFile(String urlString, File target, ProgressListener listener)
            throws IOException {
        HttpURLConnection connection = open(urlString, "application/octet-stream");
        if (connection == null) {
            throw new IOException("Update APK was not found");
        }
        int reportedLength = connection.getContentLength();
        long total = reportedLength > 0 ? reportedLength : -1L;
        try {
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                long done = 0L;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    done += read;
                    if (listener != null) {
                        listener.onProgress(done, total);
                    }
                }
                out.flush();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(String urlString, String accept) throws IOException {
        URL current = new URL(urlString);
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (!isAllowedUrl(current)) {
                throw new IOException("Blocked non-GitHub update URL");
            }
            HttpURLConnection connection = (HttpURLConnection) current.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            connection.setRequestProperty("Accept", accept);

            int status;
            try {
                status = connection.getResponseCode();
            } catch (IOException e) {
                connection.disconnect();
                throw e;
            }

            if (status == 301 || status == 302 || status == 303
                    || status == 307 || status == 308) {
                String location = connection.getHeaderField("Location");
                connection.disconnect();
                if (location == null || location.isEmpty()) {
                    throw new IOException("GitHub redirect had no destination");
                }
                current = new URL(current, location);
                continue;
            }
            if (status == 404) {
                connection.disconnect();
                return null;
            }
            if (status != 200) {
                connection.disconnect();
                throw new IOException("GitHub returned HTTP " + status);
            }
            return connection;
        }
        throw new IOException("Too many redirects while contacting GitHub");
    }

    static boolean isAllowedUrl(URL url) {
        if (url == null || !"https".equalsIgnoreCase(url.getProtocol())) {
            return false;
        }
        int port = url.getPort();
        if (port != -1 && port != 443) {
            return false;
        }
        String host = url.getHost();
        if (host == null) {
            return false;
        }
        host = host.toLowerCase(Locale.US);
        return "api.github.com".equals(host)
                || "github.com".equals(host)
                || host.endsWith(".github.com")
                || host.endsWith(".githubusercontent.com");
    }

    static String sha256(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return toHex(digest.digest());
    }

    private static String toHex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            hex.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        return hex.toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
