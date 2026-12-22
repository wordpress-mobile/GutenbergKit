package org.wordpress.gutenberg

import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.model.http.EditorHttpMethod
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Which HTTP client the view uses when it fetches its own dependencies. */
@RunWith(RobolectricTestRunner::class)
class GutenbergViewHttpClientTest {

    private val scope = CoroutineScope(SupervisorJob())

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `fetching dependencies goes through the host's HTTP client`() {
        val client = RecordingHTTPClient()

        GutenbergView(
            EditorConfiguration.builder("https://example.com", "https://example.com/wp-json/").build(),
            dependencies = null,
            coroutineScope = scope,
            context = RuntimeEnvironment.getApplication(),
            httpClient = client
        )
        // Starts the fetch, which then runs on a background thread.
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "the host's client must receive the dependency requests",
            client.firstRequest.await(10, TimeUnit.SECONDS)
        )
        assertTrue(client.urls.all { it.startsWith("https://example.com/") })
    }

    /** Records each request and fails it, so the fetch ends without a network. */
    private class RecordingHTTPClient : EditorHTTPClientProtocol {
        val urls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val firstRequest = CountDownLatch(1)

        override suspend fun perform(method: EditorHttpMethod, url: String): EditorHTTPClientResponse =
            record(url)

        override suspend fun download(url: String, destination: File): EditorHTTPClientDownloadResponse =
            record(url)

        private fun record(url: String): Nothing {
            urls.add(url)
            firstRequest.countDown()
            throw IOException("No network in tests")
        }
    }
}
