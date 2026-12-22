package org.wordpress.gutenberg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorHTTPClientErrorTest {

    companion object {
        private const val ERROR_URL = "https://example.com/wp-json/wp/v2/settings"
    }

    @Test
    fun `WPErrorResponse message includes code and message but not the URL`() {
        val wpError = WPError(code = "rest_forbidden", message = "Access denied")
        val error = EditorHTTPClientError.WPErrorResponse(wpError, url = ERROR_URL)

        assertEquals("rest_forbidden: Access denied", error.message)
    }

    @Test
    fun `DownloadFailed message includes status code but not the URL`() {
        val error = EditorHTTPClientError.DownloadFailed(statusCode = 404, url = ERROR_URL)

        assertEquals("Download failed with status code: 404", error.message)
    }

    @Test
    fun `Unknown error message includes status code but not the URL`() {
        val error = EditorHTTPClientError.Unknown(
            responseData = "error".toByteArray(),
            statusCode = 500,
            url = ERROR_URL
        )

        assertEquals("Unknown error with status code: 500", error.message)
    }

    @Test
    fun `Unknown error equals compares data content`() {
        val data = "error data".toByteArray()
        val error1 = EditorHTTPClientError.Unknown(data.copyOf(), 500, ERROR_URL)
        val error2 = EditorHTTPClientError.Unknown(data.copyOf(), 500, ERROR_URL)

        assertEquals(error1, error2)
        assertEquals(error1.hashCode(), error2.hashCode())
    }

    @Test
    fun `Unknown error string gives the body's size rather than its bytes`() {
        val error = EditorHTTPClientError.Unknown("error".toByteArray(), 500, ERROR_URL)

        assertEquals("Unknown(statusCode=500, url=$ERROR_URL, responseData=5 bytes)", error.toString())
    }

    @Test
    fun `Unknown error equals compares URL`() {
        val data = "error data".toByteArray()
        val error1 = EditorHTTPClientError.Unknown(data.copyOf(), 500, ERROR_URL)
        val error2 = EditorHTTPClientError.Unknown(data.copyOf(), 500, "${ERROR_URL}?other")

        assertTrue(error1 != error2)
    }

    @Test
    fun `WPErrorResponse message format is correct`() {
        val wpError = WPError(code = "test_code", message = "Test message")
        val error = EditorHTTPClientError.WPErrorResponse(wpError, url = ERROR_URL)

        assertEquals("test_code: Test message", error.message)
    }
}
