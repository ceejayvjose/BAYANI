package com.ceejayjose.bayani;

import java.io.File;
import java.net.URL;

/**
 * Desktop smoke test for the pure-Java GitHub release client.
 *
 * Run after publishing a release. It reads the real public release feed,
 * downloads the APK asset over HTTPS, and checks its size and SHA-256.
 */
public final class UpdaterFeedSmokeTest {
    public static void main(String[] args) throws Exception {
        assertAllowed("https://api.github.com/repos/ceejayvjose/BAYANI/releases/latest", true);
        assertAllowed("https://github.com/ceejayvjose/BAYANI/releases/download/v1.2/BAYANI.apk", true);
        assertAllowed("https://release-assets.githubusercontent.com/file", true);
        assertAllowed("http://github.com/ceejayvjose/BAYANI", false);
        assertAllowed("https://github.com.evil.example/BAYANI", false);
        assertAllowed("https://evil.example/BAYANI.apk", false);
        assertAllowed("https://github.com:8443/BAYANI", false);

        GitHubReleaseClient.UpdateInfo info = GitHubReleaseClient.fetchLatest();
        if (info == null) {
            System.out.println("NO_RELEASE");
            return;
        }
        System.out.println("release tag=" + info.tagName
                + " versionName=" + info.versionName
                + " versionCode=" + info.versionCode
                + " apkSize=" + info.apkSize);
        System.out.println("sha256=" + info.sha256);

        File download = File.createTempFile("bayani-release-test-", ".apk");
        try {
            GitHubReleaseClient.downloadToFile(info.apkUrl, download, null);
            String actualHash = GitHubReleaseClient.sha256(download);
            System.out.println("downloaded=" + download.length() + " sha256=" + actualHash);
            if (info.apkSize > 0 && download.length() != info.apkSize) {
                throw new AssertionError("Downloaded APK size does not match update.json");
            }
            if (!actualHash.equals(info.sha256)) {
                throw new AssertionError("Downloaded APK SHA-256 does not match update.json");
            }
            System.out.println("FEED_OK");
        } finally {
            if (!download.delete()) {
                download.deleteOnExit();
            }
        }
    }

    private static void assertAllowed(String value, boolean expected) throws Exception {
        boolean actual = GitHubReleaseClient.isAllowedUrl(new URL(value));
        if (actual != expected) {
            throw new AssertionError("URL policy mismatch for " + value + ": " + actual);
        }
    }
}
