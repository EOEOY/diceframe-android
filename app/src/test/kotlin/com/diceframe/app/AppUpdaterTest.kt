package com.diceframe.app

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AppUpdaterTest {

    @Test
    fun parseReleaseManifestParsesFieldsAndNormalizesSha256() {
        val payload = """
            {
              "version_code": 5000819,
              "version_name": "5.0.8-android.19",
              "core_version": "5.0.8",
              "apk_url": "https://github.com/diceframe/diceframe-android/releases/download/v5.0.8-android.19/app.apk",
              "sha256": "  ABCDEF0123456789  ",
              "size_bytes": 104857600,
              "notes": "Synced release"
            }
        """.trimIndent()

        val info = AppUpdater.parseReleaseManifest(payload, repo = "diceframe/diceframe-android")
        assertEquals(5000819, info.versionCode)
        assertEquals("5.0.8-android.19", info.versionName)
        assertEquals("5.0.8", info.coreVersion)
        assertEquals("abcdef0123456789", info.sha256)
        assertEquals(104857600L, info.sizeBytes)
        assertEquals("https://github.com/diceframe/diceframe-android/releases", info.releasePageUrl)
    }

    @Test
    fun parseReleaseManifestRejectsMissingRequiredFields() {
        assertThrows(JSONException::class.java) {
            AppUpdater.parseReleaseManifest("""{"version_name": "5.0.8"}""", repo = "diceframe/diceframe-android")
        }
    }

    @Test
    fun buildMirrorCandidatesTriesDirectGithubFirstThenMirrors() {
        val raw = "https://github.com/diceframe/diceframe-android/releases/latest/download/android-manifest.json"
        val candidates = AppUpdater.buildMirrorCandidates(raw)
        assertEquals(3, candidates.size)
        assertEquals(raw, candidates[0])
        assertEquals("https://ghfast.top/$raw", candidates[1])
        assertEquals("https://gh-proxy.com/$raw", candidates[2])
    }

    @Test
    fun readConfiguredChannelReadsPreviewAndFallsBackToStable() {
        val dir = Files.createTempDirectory("df-updater-test").toFile()
        try {
            val cfg = File(dir, "config.json")
            assertEquals("stable", AppUpdater.readConfiguredChannel(cfg))

            cfg.writeText("""{"update_channel":"preview"}""", Charsets.UTF_8)
            assertEquals("preview", AppUpdater.readConfiguredChannel(cfg))

            cfg.writeText("""{"update_channel":"unknown"}""", Charsets.UTF_8)
            assertEquals("stable", AppUpdater.readConfiguredChannel(cfg))

            cfg.writeText("not-json", Charsets.UTF_8)
            assertEquals("stable", AppUpdater.readConfiguredChannel(cfg))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun extractPreviewManifestUrlSkipsDraftsAndHttpUrls() {
        val releasesJson = """
            [
              {
                "draft": true,
                "prerelease": true,
                "assets": [
                  {"name": "android-manifest.json", "browser_download_url": "https://github.com/diceframe/diceframe-android/releases/download/draft/android-manifest.json"}
                ]
              },
              {
                "draft": false,
                "prerelease": true,
                "assets": [
                  {"name": "android-manifest.json", "browser_download_url": "http://insecure.example/android-manifest.json"}
                ]
              },
              {
                "draft": false,
                "prerelease": true,
                "assets": [
                  {"name": "diceframe.apk", "browser_download_url": "https://github.com/diceframe/diceframe-android/releases/download/v5.1.0-rc.1-android.1/diceframe.apk"},
                  {"name": "android-manifest.json", "browser_download_url": "https://github.com/diceframe/diceframe-android/releases/download/v5.1.0-rc.1-android.1/android-manifest.json"}
                ]
              }
            ]
        """.trimIndent()

        assertEquals(
            "https://github.com/diceframe/diceframe-android/releases/download/v5.1.0-rc.1-android.1/android-manifest.json",
            AppUpdater.extractPreviewManifestUrl(releasesJson),
        )
        assertNull(AppUpdater.extractPreviewManifestUrl("[]"))
    }
}
