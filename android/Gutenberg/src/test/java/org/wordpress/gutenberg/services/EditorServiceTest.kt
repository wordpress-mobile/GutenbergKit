package org.wordpress.gutenberg.services

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wordpress.gutenberg.EditorHTTPClientDownloadResponse
import org.wordpress.gutenberg.EditorHTTPClientProtocol
import org.wordpress.gutenberg.EditorHTTPClientResponse
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.model.PostTypeDetails
import org.wordpress.gutenberg.model.http.EditorHTTPHeaders
import org.wordpress.gutenberg.model.http.EditorHttpMethod
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class EditorServiceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // Coroutine Scope for Tests
    val testScope = TestScope()

    private lateinit var storageRoot: File
    private lateinit var cacheRoot: File

    companion object {
        private const val TEST_SITE_URL = "https://example.com"
        private const val TEST_API_ROOT = "https://example.com/wp-json"

        val testConfiguration: EditorConfiguration = EditorConfiguration.builder(
            TEST_SITE_URL,
            TEST_API_ROOT,
            PostTypeDetails.post
        )
            .setPlugins(true)
            .setThemeStyles(true)
            .setAuthHeader("Bearer test-token")
            .build()
    }

    @Before
    fun setUp() {
        storageRoot = tempFolder.newFolder("storage")
        cacheRoot = tempFolder.newFolder("cache")
    }

    private fun makeService(
        configuration: EditorConfiguration = testConfiguration,
        httpClient: EditorHTTPClientProtocol = EditorServiceMockHTTPClient()
    ): EditorService {
        return EditorService.createForTesting(
            configuration = configuration,
            httpClient = httpClient,
            storageRoot = storageRoot,
            cacheRoot = cacheRoot,
            coroutineScope = testScope,
            tempStorageRoot = tempFolder.newFolder("temp-storage")
        )
    }

    // MARK: - fetchAssetBundleCount Tests

    @Test
    fun `fetchAssetBundleCount returns zero when no bundles exist`() {
        val service = makeService()
        assertEquals(0, service.fetchAssetBundleCount())
    }

    // MARK: - DependencyWeights Tests

    @Test
    fun `DependencyWeights have expected values`() {
        assertEquals(10.0, EditorService.DependencyWeights.EDITOR_SETTINGS.weight, 0.001)
        assertEquals(50.0, EditorService.DependencyWeights.ASSET_BUNDLE.weight, 0.001)
        assertEquals(10.0, EditorService.DependencyWeights.POST.weight, 0.001)
        assertEquals(10.0, EditorService.DependencyWeights.POST_TYPE.weight, 0.001)
        assertEquals(10.0, EditorService.DependencyWeights.ACTIVE_THEME.weight, 0.001)
        assertEquals(10.0, EditorService.DependencyWeights.SETTINGS_OPTIONS.weight, 0.001)
        assertEquals(10.0, EditorService.DependencyWeights.POST_TYPES.weight, 0.001)
    }

    @Test
    fun `DependencyWeights sum to expected total`() {
        val total = EditorService.DependencyWeights.entries.sumOf { it.weight }
        // Total should be 110 (10+50+10+10+10+10+10)
        assertEquals(110.0, total, 0.001)
    }

    @Test
    fun `DependencyWeights total companion property returns correct value`() {
        assertEquals(110.0, EditorService.DependencyWeights.total, 0.001)
    }

    // MARK: - cleanup and purge Tests

    @Test
    fun `cleanup does not throw when no bundles exist`() {
        val service = makeService()
        service.cleanup()
        service.cleanup() // Check that it can be called multiple times
    }

    @Test
    fun `purge completes without throwing for empty cache directory`() {
        val service = makeService()
        service.purge()
        service.purge() // Check that it can be called multiple times
    }

    // MARK: - prepare Tests with offline mode

    @Test
    fun `prepare returns empty dependencies when offline mode is enabled`() = runBlocking {
        val offlineConfiguration = testConfiguration.toBuilder()
            .setEnableOfflineMode(true)
            .build()

        val service = makeService(configuration = offlineConfiguration)
        val dependencies = service.prepare()

        assertNotNull(dependencies)
        assertEquals("undefined", dependencies.editorSettings.themeStyles)
    }

    // MARK: - preparePreloadList Tests (negative postID handling)

    @Test
    fun `prepare does not fetch post when postID is null`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        val configuration = testConfiguration.toBuilder()
            .setPostId(null)
            .build()

        val service = makeService(configuration = configuration, httpClient = mockClient)
        service.prepare()

        // Verify no request was made to any specific post endpoint
        val postRequests = mockClient.requestedURLs.filter { it.matches(Regex(".*/posts/\\d+.*")) }
        assertEquals(
            "Should not request any post for null post IDs",
            emptyList<String>(),
            postRequests
        )
    }

    @Test
    fun `prepare does not fetch post when postID is zero`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        val configuration = testConfiguration.toBuilder()
            .setPostId(0u)
            .build()

        val service = makeService(configuration = configuration, httpClient = mockClient)
        service.prepare()

        val postRequests = mockClient.requestedURLs.filter { it.matches(Regex(".*/posts/\\d+.*")) }
        assertEquals(
            "Should not request any post for a zero post ID",
            emptyList<String>(),
            postRequests
        )
    }

    @Test
    fun `prepare does not fetch post when postID is negative`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        val configuration = testConfiguration.toBuilder()
            .setPostId((-1L).toUInt())
            .build()

        val service = makeService(configuration = configuration, httpClient = mockClient)
        service.prepare()

        val postRequests = mockClient.requestedURLs.filter { it.matches(Regex(".*/posts/-?\\d+.*")) }
        assertEquals(
            "Should not request any post for a negative post ID",
            emptyList<String>(),
            postRequests
        )
    }

    @Test
    fun `prepare fetches post when postID is positive`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        val configuration = testConfiguration.toBuilder()
            .setPostId(123u)
            .build()

        val service = makeService(configuration = configuration, httpClient = mockClient)
        service.prepare()

        // Verify a request was made to /posts/123
        val postRequests = mockClient.requestedURLs.filter { it.contains("/posts/123") }
        assert(postRequests.isNotEmpty()) { "Should request /posts/123 for positive post IDs" }
    }

    // MARK: - Asset Bundle Retry Tests

    private val pluginManifestJson = """
        {
            "scripts": "<script src=\"https://example.com/plugin.js\"></script><script src=\"https://stats.example.com/w.js\"></script>",
            "styles": "<link rel=\"stylesheet\" href=\"https://example.com/plugin.css\">",
            "allowed_block_types": []
        }
    """.trimIndent()

    @Test
    fun `prepare retries assets that failed to download on an earlier prepare`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = pluginManifestJson
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")
        val service = makeService(httpClient = mockClient)

        val first = service.prepare()
        assertFalse(first.assetBundle.hasAssetData("https://example.com/plugin.js"))

        // The connection recovers
        mockClient.failingDownloadURLs = emptySet()
        val downloadsBefore = mockClient.downloadedURLs.size

        val second = service.prepare()

        assertTrue(second.assetBundle.hasAssetData("https://example.com/plugin.js"))
        assertTrue(second.assetBundle.hasAssetData("https://example.com/plugin.css"))
        // Assets already in the bundle aren't downloaded again
        assertEquals(
            listOf("https://example.com/plugin.js"),
            mockClient.downloadedURLs.drop(downloadsBefore)
        )
    }

    @Test
    fun `prepare retries assets that every download failed for`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = pluginManifestJson
        mockClient.failingDownloadURLs = setOf(
            "https://example.com/plugin.js",
            "https://stats.example.com/w.js",
            "https://example.com/plugin.css"
        )
        val service = makeService(httpClient = mockClient)

        service.prepare()

        mockClient.failingDownloadURLs = emptySet()
        val second = service.prepare()

        assertTrue(second.assetBundle.hasAssetData("https://example.com/plugin.js"))
        assertTrue(second.assetBundle.hasAssetData("https://stats.example.com/w.js"))
        assertTrue(second.assetBundle.hasAssetData("https://example.com/plugin.css"))
    }

    @Test
    fun `prepare keeps the bundle on disk when retrying a blocked asset fails again`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = pluginManifestJson
        mockClient.failingDownloadURLs = setOf("https://stats.example.com/w.js")
        val service = makeService(httpClient = mockClient)

        val first = service.prepare()
        val second = service.prepare()

        assertEquals(first.assetBundle.id, second.assetBundle.id)
        assertEquals(first.assetBundle.downloadDate, second.assetBundle.downloadDate)
        assertTrue(second.assetBundle.hasAssetData("https://example.com/plugin.js"))
        assertFalse(second.assetBundle.hasAssetData("https://stats.example.com/w.js"))
    }

    @Test
    fun `prepare uses the bundle on disk when the site can't be reached to retry missing assets`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = pluginManifestJson
        mockClient.failingDownloadURLs = setOf("https://stats.example.com/w.js")
        val service = makeService(httpClient = mockClient)

        val first = service.prepare()

        mockClient.failsManifestFetch = true
        val second = service.prepare()

        assertEquals(first.assetBundle.id, second.assetBundle.id)
        assertTrue(second.assetBundle.hasAssetData("https://example.com/plugin.js"))
    }

    @Test
    fun `prepare keeps earlier copies of unchanged assets when no asset of a new manifest downloads`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = pluginManifestJson
        mockClient.failingDownloadURLs = setOf("https://stats.example.com/w.js")
        val service = makeService(httpClient = mockClient)

        service.prepare()

        // A plugin update changes the manifest, and then the connection drops
        mockClient.manifestJson = pluginManifestJson.replace("plugin.css", "plugin.css?ver=2")
        mockClient.failingDownloadURLs = setOf(
            "https://example.com/plugin.js",
            "https://stats.example.com/w.js",
            "https://example.com/plugin.css?ver=2"
        )
        val second = service.prepare().assetBundle

        assertTrue(second.hasAssetData("https://example.com/plugin.js"))
        assertFalse(second.hasAssetData("https://stats.example.com/w.js"))
        assertFalse(second.hasAssetData("https://example.com/plugin.css?ver=2"))
    }

    @Test
    fun `prepare reuses the bundle on disk when an asset path is too long to store`() = runBlocking {
        // A directory name and a file name over the file system's 255-byte limit
        val longDirectoryUrl = "https://example.com/wp-content/plugins/${"a".repeat(300)}/block.js"
        val longFileUrl = "https://example.com/wp-content/plugins/other/${"b".repeat(300)}.js"
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = """
            {
                "scripts": "<script src=\"https://example.com/plugin.js\"></script><script src=\"$longDirectoryUrl\"></script><script src=\"$longFileUrl\"></script>",
                "styles": "",
                "allowed_block_types": []
            }
        """.trimIndent()
        val service = makeService(httpClient = mockClient)

        service.prepare()
        val manifestFetches = mockClient.requestedURLs.count { it.contains("editor-assets") }
        val second = service.prepare()

        assertTrue(second.assetBundle.hasAssetData("https://example.com/plugin.js"))
        // Neither asset reads as missing, so the bundle isn't retried
        assertEquals(manifestFetches, mockClient.requestedURLs.count { it.contains("editor-assets") })
        assertEquals(listOf("https://example.com/plugin.js"), mockClient.downloadedURLs.toList())
    }

    @Test
    fun `prepare retries only the blocked assets of a new manifest with more of them`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = pluginManifestJson
        mockClient.failingDownloadURLs = setOf("https://stats.example.com/w.js")
        val service = makeService(httpClient = mockClient)

        service.prepare()

        // A new plugin adds a tracker that's blocked too
        mockClient.manifestJson = pluginManifestJson.replace(
            "</script>\",",
            "</script><script src=\\\"https://tracker.example.com/t.js\\\"></script>\","
        )
        mockClient.failingDownloadURLs = setOf("https://stats.example.com/w.js", "https://tracker.example.com/t.js")
        val second = service.prepare().assetBundle
        val downloadsBefore = mockClient.downloadedURLs.size
        val third = service.prepare().assetBundle

        assertEquals(second.bundleRoot, third.bundleRoot)
        assertTrue(third.hasAssetData("https://example.com/plugin.js"))
        // The new manifest's bundle is kept, so the next prepare doesn't download it again
        assertEquals(
            setOf("https://stats.example.com/w.js", "https://tracker.example.com/t.js"),
            mockClient.downloadedURLs.drop(downloadsBefore).toSet()
        )
    }

    @Test
    fun `prepare treats a bundle the site's manifest went back to as the latest`() = runBlocking {
        val earlierManifest = """
            {
                "scripts": "<script src=\"https://example.com/plugin.js\"></script>",
                "styles": "<link rel=\"stylesheet\" href=\"https://example.com/plugin.css\">",
                "allowed_block_types": []
            }
        """.trimIndent()
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = earlierManifest
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.css")
        val service = makeService(httpClient = mockClient)
        val earlier = service.prepare().assetBundle

        // A plugin is turned on, and its tracker is blocked
        mockClient.manifestJson = pluginManifestJson
        mockClient.failingDownloadURLs = setOf("https://stats.example.com/w.js")
        service.prepare()

        // The plugin is turned off again, which repairs the earlier bundle
        mockClient.manifestJson = earlierManifest
        mockClient.failingDownloadURLs = emptySet()
        val repaired = service.prepare().assetBundle
        val manifestFetches = mockClient.requestedURLs.count { it.contains("editor-assets") }
        val reused = service.prepare().assetBundle

        assertEquals(earlier.id, repaired.id)
        assertEquals(repaired.bundleRoot, reused.bundleRoot)
        assertTrue(reused.hasAssetData("https://example.com/plugin.css"))
        // It's the latest bundle and complete, so the manifest isn't checked again
        assertEquals(manifestFetches, mockClient.requestedURLs.count { it.contains("editor-assets") })
    }

    @Test
    fun `prepare reuses a complete bundle without fetching the manifest`() = runBlocking {
        val mockClient = EditorServiceMockHTTPClient()
        mockClient.manifestJson = pluginManifestJson
        val service = makeService(httpClient = mockClient)

        service.prepare()
        val manifestFetches = mockClient.requestedURLs.count { it.contains("editor-assets") }

        service.prepare()

        assertEquals(manifestFetches, mockClient.requestedURLs.count { it.contains("editor-assets") })
    }
}

/**
 * Mock HTTP client for EditorService tests.
 */
class EditorServiceMockHTTPClient : EditorHTTPClientProtocol {

    var getCallCount = 0
        private set
    var downloadCallCount = 0
        private set
    var downloadedURLs = CopyOnWriteArrayList<String>()
        private set

    /// URLs requested via `perform()`. Use this to verify which endpoints were called.
    private val _requestedURLs = CopyOnWriteArrayList<String>()
    val requestedURLs: List<String> get() = _requestedURLs.toList()

    private val lock = Any()

    /** The editor-assets manifest to return, or `null` for one with no assets. */
    var manifestJson: String? = null

    /** URLs whose downloads fail, like a blocked or dropped connection. */
    var failingDownloadURLs: Set<String> = emptySet()

    /** Whether fetching the editor-assets manifest fails, like an unreachable site. */
    var failsManifestFetch = false

    // Default responses
    private val emptyManifestJson = """
        {
            "scripts": "",
            "styles": "",
            "allowed_block_types": []
        }
    """.trimIndent()

    private val emptyEditorSettingsJson = """
        {
            "styles": []
        }
    """.trimIndent()

    private val emptyPostTypeJson = """
        {
            "name": "Posts",
            "slug": "post"
        }
    """.trimIndent()

    private val emptyPostTypesJson = """
        {
            "post": {"name": "Posts", "slug": "post"},
            "page": {"name": "Pages", "slug": "page"}
        }
    """.trimIndent()

    private val emptyThemeJson = """
        [{"name": "Twenty Twenty-Four"}]
    """.trimIndent()

    private val emptySettingsJson = """
        {"title": "Test Site"}
    """.trimIndent()

    override suspend fun download(url: String, destination: File): EditorHTTPClientDownloadResponse {
        synchronized(lock) {
            downloadCallCount++
            downloadedURLs.add(url)
            _requestedURLs.add(url)
        }

        if (url in failingDownloadURLs) {
            throw java.net.ConnectException("Failed to connect to $url")
        }

        destination.parentFile?.mkdirs()
        destination.writeText("mock content")

        return EditorHTTPClientDownloadResponse(
            file = destination,
            statusCode = 200,
            headers = EditorHTTPHeaders()
        )
    }

    override suspend fun perform(method: EditorHttpMethod, url: String): EditorHTTPClientResponse {
        synchronized(lock) {
            if (method == EditorHttpMethod.GET) {
                getCallCount++
            }
            _requestedURLs.add(url)
        }

        if (failsManifestFetch && url.contains("editor-assets")) {
            throw java.net.UnknownHostException("Unable to resolve $url")
        }

        val responseData = when {
            url.contains("editor-assets") -> manifestJson ?: emptyManifestJson
            url.contains("wp-block-editor/v1/settings") -> emptyEditorSettingsJson
            url.contains("/wp/v2/types/") && url.contains("context=edit") -> emptyPostTypeJson
            url.contains("/wp/v2/types?context=view") -> emptyPostTypesJson
            url.contains("/wp/v2/themes") -> emptyThemeJson
            url.contains("/wp/v2/settings") -> emptySettingsJson
            url.contains("/wp/v2/posts/") -> """{"id": 1, "title": {"rendered": "Test"}}"""
            else -> "{}"
        }

        return EditorHTTPClientResponse(
            data = responseData.toByteArray(),
            statusCode = 200,
            headers = EditorHTTPHeaders()
        )
    }
}
