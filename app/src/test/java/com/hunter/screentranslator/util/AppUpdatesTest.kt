package com.hunter.screentranslator.util

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class AppUpdatesTest {
    @Test fun comparesPreviewsWithoutChangingReleaseChannel() {
        assertTrue(AppUpdates.newer("v3.3.1", "3.3.0-preview.5"))
        assertTrue(AppUpdates.newer("v3.3.0", "3.3.0-RC20"))
        assertFalse(AppUpdates.newer("v3.2.9", "3.3.0-preview.5"))
        assertTrue(AppUpdates.newer("v3.3.0-beta.10", "3.3.0-beta.9"))
        assertFalse(AppUpdates.newer("v3.3.0-rc.1", "3.3.0"))
    }

    @Test fun comparesNumericVersions() {
        assertTrue(AppUpdates.newer("v2.10.0", "2.9.11"))
        assertTrue(AppUpdates.newer("v2.2.10", "2.2.9"))
        assertFalse(AppUpdates.newer("v2.2.5", "2.2.5"))
        assertFalse(AppUpdates.newer("v2.1.9", "2.2.0"))
    }

    private val response = """{"tag_name":"v2.3.0","draft":false,"prerelease":false,
        "body":"## 新功能\n**检查更新**\n\n---\n构建信息","assets":[
        {"name":"screen-translator-v2.3.0.apk","state":"uploaded","size":42,
        "browser_download_url":"https://example.com/other.apk"}]}"""

    @Test fun usesOnlyProjectDownloads() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(response))
            val release = AppUpdates.check(server.url("/latest").toString())
            assertTrue(release.hasApk)
            assertEquals("新功能\n检查更新", release.notes)
            assertEquals("https://github.com/qiyexey/screen-translator/releases/download/v2.3.0/screen-translator-v2.3.0.apk", release.apk)
            assertNull(server.takeRequest().getHeader("Authorization"))
        }
    }

    @Test fun excludesDraftsPreviewsMalformedTagsAndErrors() {
        MockWebServer().use { server ->
            val endpoint = server.url("/latest").toString()
            for (bad in listOf(response.replaceFirst("false", "true"), response.replace("false,", "true,").replace("\"draft\":true", "\"draft\":false"),
                response.replace("v2.3.0", "v2.3.0-beta"), "not json")) {
                server.enqueue(MockResponse().setBody(bad))
                assertTrue(runCatching { AppUpdates.check(endpoint) }.isFailure)
            }
            server.enqueue(MockResponse().setResponseCode(403))
            assertTrue(runCatching { AppUpdates.check(endpoint) }.isFailure)
            server.enqueue(MockResponse().setBody(response.replace("uploaded", "starter")))
            assertFalse(AppUpdates.check(endpoint).hasApk)
        }
    }
}
