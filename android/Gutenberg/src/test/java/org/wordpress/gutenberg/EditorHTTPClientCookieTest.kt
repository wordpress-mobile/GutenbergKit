package org.wordpress.gutenberg

import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wordpress.gutenberg.model.EditorAuthorizationScope
import org.wordpress.gutenberg.model.http.EditorHttpMethod
import java.io.File

/**
 * Covers cookie handling when a host supplies its own [OkHttpClient], whose cookie jar the editor
 * must neither read nor write.
 */
class EditorHTTPClientCookieTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var mockWebServer: MockWebServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        mockWebServer = MockWebServer()
        mockWebServer.start()
        baseUrl = mockWebServer.url("/").toString()
    }

    @After
    fun tearDown() {
        mockWebServer.shutdown()
    }

    @Test
    fun `perform sends no cookies from a custom OkHttpClient's cookie jar`() = runBlocking {
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val client = makeClient(InMemoryCookieJar(siteCookie()))
        client.perform(EditorHttpMethod.GET, "${baseUrl}test")

        val recordedRequest = mockWebServer.takeRequest()
        assertNull(recordedRequest.getHeader("Cookie"))
    }

    @Test
    fun `download sends no cookies from a custom OkHttpClient's cookie jar`() = runBlocking {
        mockWebServer.enqueue(MockResponse().setResponseCode(200).setBody("content"))

        val client = makeClient(InMemoryCookieJar(siteCookie()))
        client.download("${baseUrl}file.txt", File(tempFolder.root, "file.txt"))

        val recordedRequest = mockWebServer.takeRequest()
        assertNull(recordedRequest.getHeader("Cookie"))
    }

    @Test
    fun `perform stores no response cookies in a custom OkHttpClient's cookie jar`() = runBlocking {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("{}")
                .addHeader("Set-Cookie", "$COOKIE_NAME=$COOKIE_VALUE")
        )

        val cookieJar = InMemoryCookieJar()
        val client = makeClient(cookieJar)
        client.perform(EditorHttpMethod.GET, "${baseUrl}test")

        assertTrue(cookieJar.cookies.isEmpty())
    }

    @Test
    fun `download stores no response cookies in a custom OkHttpClient's cookie jar`() = runBlocking {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("content")
                .addHeader("Set-Cookie", "$COOKIE_NAME=$COOKIE_VALUE")
        )

        val cookieJar = InMemoryCookieJar()
        val client = makeClient(cookieJar)
        client.download("${baseUrl}file.txt", File(tempFolder.root, "file.txt"))

        assertTrue(cookieJar.cookies.isEmpty())
    }

    private fun makeClient(cookieJar: CookieJar) = EditorHTTPClient(
        authHeader = TEST_AUTH_HEADER,
        authorizationScope = EditorAuthorizationScope(siteURL = baseUrl, siteApiRoot = baseUrl),
        okHttpClient = OkHttpClient.Builder().cookieJar(cookieJar).build()
    )

    /** A login cookie for the site served by the mock web server. */
    private fun siteCookie() = Cookie.Builder()
        .name(COOKIE_NAME)
        .value(COOKIE_VALUE)
        .hostOnlyDomain(mockWebServer.hostName)
        .build()

    /** A cookie jar that sends every cookie it holds and keeps every cookie it receives. */
    private class InMemoryCookieJar(vararg initialCookies: Cookie) : CookieJar {
        val cookies = initialCookies.toMutableList()

        override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.toList()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            this.cookies += cookies
        }
    }

    companion object {
        private const val TEST_AUTH_HEADER = "Bearer test-token-12345"
        private const val COOKIE_NAME = "wordpress_logged_in"
        private const val COOKIE_VALUE = "abc123"
    }
}
