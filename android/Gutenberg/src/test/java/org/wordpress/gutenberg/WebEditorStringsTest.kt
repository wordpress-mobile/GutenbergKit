package org.wordpress.gutenberg

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class WebEditorStringsTest {
    // The web editor reads these by key, so a translation under any other key
    // would never render.
    @Test
    fun `resolves every string the web editor reads`() {
        val strings = WebEditorStrings.resolve(RuntimeEnvironment.getApplication())

        assertEquals(
            setOf(
                "offlineIndicator",
                "offlineAnnouncement",
                "loadErrorTitle",
                "loadErrorMessage",
                "loadErrorDetails",
                "pluginsLoadFailed",
                "videoPressSettingsUnsupported",
            ),
            strings.keys
        )
        assertEquals("Working Offline", strings["offlineIndicator"])
    }
}
