package com.aplusstudyhouse.app.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdaterParseTest {
    @Test
    fun parsesReleaseWithNullBodyAndName() {
        val json =
            """
            {
              "tag_name": "v1.6.27",
              "name": null,
              "html_url": "https://github.com/JacyFleisie/aplus-study-house/releases/tag/v1.6.27",
              "body": null,
              "assets": [
                {
                  "name": "app-release.apk",
                  "browser_download_url": "https://example.com/app-release.apk",
                  "size": 10210297
                }
              ]
            }
            """.trimIndent()
        val release = AppUpdater.parseReleaseJson(json)
        assertEquals("v1.6.27", release.tag_name)
        assertNull(release.body)
        assertNull(release.name)
        assertEquals(1, release.assets.size)
        assertEquals("app-release.apk", release.assets.first().name)
    }
}
