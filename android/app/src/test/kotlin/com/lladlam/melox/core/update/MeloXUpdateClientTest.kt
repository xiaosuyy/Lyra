package com.lladlam.melox.core.update

import com.lladlam.melox.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeloXUpdateClientTest {
    private val client = MeloXUpdateClient()

    @Test
    fun androidTagPrefixIsIgnored() {
        assertTrue(client.isNewer("android-v0.4.2-Dev", "0.4.1-Beta"))
    }

    @Test
    fun equalAndroidTagIsNotNewer() {
        assertFalse(client.isNewer("android-v0.4.2-Dev", "0.4.2-Dev"))
    }

    @Test
    fun regularVersionPrefixStillWorks() {
        assertTrue(client.isNewer("v0.5.0", "0.4.2-Dev"))
    }

    @Test
    fun supportedReleaseTagFormatsAreDetected() {
        listOf(
            "android-0.5.0-Beta",
            "0.5.0-Beta",
            "0.5.0",
            "android-0.5.0",
        ).forEach { latest ->
            assertTrue("Expected $latest to be detected as newer", client.isNewer(latest, "0.4.4-Beta"))
        }
    }

    @Test
    fun supportedFormatsCompareAsTheSameVersion() {
        // Same-core prerelease tags are not newer than the installed beta,
        // but the plain release supersedes its own prerelease (semver).
        listOf("android-0.4.4-Beta", "0.4.4-Beta").forEach { latest ->
            assertFalse("Expected $latest to match the installed version", client.isNewer(latest, "0.4.4-Beta"))
        }
        listOf("0.4.4", "android-0.4.4").forEach { latest ->
            assertTrue("Expected $latest to supersede the installed beta", client.isNewer(latest, "0.4.4-Beta"))
        }
    }

    @Test
    fun malformedVersionsAreNotTreatedAsUpdates() {
        assertFalse(client.isNewer("android-latest", "0.4.4-Beta"))
        assertFalse(client.isNewer("0.5", "0.4.4-Beta"))
        assertFalse(client.isNewer("0.5.0", "unknown"))
    }

    @Test
    fun releasesSelectHighestSupportedAndroidVersion() {
        val release = client.parseReleases(
            """[
                {"tag_name":"unrelated","draft":false,"html_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/unrelated"},
                {"tag_name":"android-0.5.0-Beta","name":"Beta","body":"notes","draft":false,"prerelease":true,"published_at":"2026-08-26T00:00:00Z","html_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/android-0.5.0-Beta","assets":[{"name":"MeloX.apk","browser_download_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/android-0.5.0-Beta/MeloX.apk"}]},
                {"tag_name":"0.4.9","draft":false,"published_at":"2026-08-27T00:00:00Z","html_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/0.4.9","assets":[]},
                {"tag_name":"android-9.0.0","draft":true,"html_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/android-9.0.0"}
            ]""".trimIndent(),
        )

        // Stable channel: the higher prerelease (and the draft) are
        // filtered out, so the highest stable release wins.
        requireNotNull(release)
        assertEquals("0.4.9", release.version)
        assertEquals(null, release.apkName)
    }

    @Test
    fun releasesAcceptEverySupportedTagShape() {
        // Stable tag shapes are accepted; prerelease shapes are filtered
        // by the stable channel even when they are the only release.
        listOf("android-0.5.0-Beta", "0.5.0-Beta").forEach { tag ->
            val release = client.parseReleases(
                """[{"tag_name":"$tag","draft":false,"html_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/$tag","assets":[]}]""",
            )
            assertEquals(null, release)
        }
        listOf("0.5.0", "android-0.5.0").forEach { tag ->
            val release = client.parseReleases(
                """[{"tag_name":"$tag","draft":false,"html_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/$tag","assets":[]}]""",
            )
            assertEquals(tag, release?.version)
        }
    }


    @Test
    fun securitySuffixIsParsedByBaseVersionAndCanBeDetected() {
        // The suffix is accepted by VERSION_PATTERN and stripped for comparison.
        assertTrue(client.isNewer("0.7.4-security", "0.7.3"))
        // A -security respin updates the plain build of the same version.
        assertTrue(client.isNewer("0.7.3-security", "0.7.3"))
        assertTrue(client.isNewer("0.7.4-security", "0.7.4"))
        // But it never loops on itself, and plain never replaces it back.
        assertFalse(client.isNewer("0.7.4-security", "0.7.4-security"))
        assertFalse(client.isNewer("0.7.4", "0.7.4-security"))
    }

    @Test
    fun releasesSelectTheSecurityTagAsARelease() {
        val release = client.parseReleases(
            """[{"tag_name":"0.7.4-security","draft":false,"html_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/0.7.4-security","assets":[{"name":"MeloX-Android-0.7.4-security.apk","browser_download_url":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/0.7.4-security/MeloX-Android-0.7.4-security.apk"}]}]""",
        )
        requireNotNull(release)
        assertEquals("0.7.4-security", release.version)
        assertEquals("MeloX-Android-0.7.4-security.apk", release.apkName)
        assertTrue(release.securityCritical)
    }

    @Test
    fun staticManifestReplacesRateLimitedGitHubApi() {
        val release = client.parseManifest(
            """{
                "version":"0.5.0",
                "name":"MeloX 0.5.0",
                "notes":"notes",
                "pageUrl":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/0.5.0",
                "apkUrl":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/download/0.5.0/MeloX.apk",
                "apkName":"MeloX.apk",
                "publishedAt":"2026-08-25T00:00:00Z"
            }""".trimIndent(),
        )

        assertEquals("0.5.0", release.version)
        assertEquals("MeloX.apk", release.apkName)
    }

    @Test
    fun digestParsingIsTolerantButFailClosed() {
        val hex = "a".repeat(64)
        assertEquals(hex, client.normalizeDigest("sha256:$hex"))
        assertEquals(hex, client.normalizeDigest("SHA-256=${hex.uppercase()}"))
        assertEquals(hex, client.normalizeDigest(" $hex "))
        assertEquals(null, client.normalizeDigest("sha512:$hex"))
        assertEquals(null, client.normalizeDigest("not-a-digest"))
    }

    @Test
    fun manifestPrereleaseIsFlaggedForStableChannelFilter() {
        val release = client.parseManifest(
            """{
                "version":"0.6.0-beta.1",
                "pageUrl":"https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/0.6.0-beta.1",
                "channel":"beta"
            }""".trimIndent(),
        )
        assertTrue(release.prerelease)
        assertTrue(client.isPrereleaseVersion("0.6.0-foo"))
        assertFalse(client.isPrereleaseVersion("0.6.0-security"))
        assertFalse(client.isPrereleaseVersion("android-0.6.0"))
    }
}
