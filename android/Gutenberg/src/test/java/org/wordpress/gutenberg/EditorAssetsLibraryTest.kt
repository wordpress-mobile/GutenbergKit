package org.wordpress.gutenberg

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wordpress.gutenberg.model.EditorAssetBundle
import org.wordpress.gutenberg.model.EditorCachePolicy
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.model.EditorProgress
import org.wordpress.gutenberg.model.LocalEditorAssetManifest
import org.wordpress.gutenberg.model.PostTypeDetails
import org.wordpress.gutenberg.model.TestResources
import org.wordpress.gutenberg.model.http.EditorHTTPHeaders
import org.wordpress.gutenberg.model.http.EditorHttpMethod
import org.wordpress.gutenberg.stores.EditorAssetsLibrary
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class EditorAssetsLibraryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var storageRoot: File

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
            .build()

        val minimalConfiguration: EditorConfiguration = EditorConfiguration.builder(
            TEST_SITE_URL,
            TEST_API_ROOT,
            PostTypeDetails.post
        )
            .setPlugins(false)
            .setThemeStyles(false)
            .build()
    }

    @Before
    fun setUp() {
        storageRoot = tempFolder.newFolder("assets")
    }

    private fun makeLibrary(
        configuration: EditorConfiguration = testConfiguration,
        httpClient: EditorHTTPClientProtocol = EditorAssetsLibraryMockHTTPClient(),
        cachePolicy: EditorCachePolicy = EditorCachePolicy.Always
    ): EditorAssetsLibrary {
        return EditorAssetsLibrary(
            configuration = configuration,
            httpClient = httpClient,
            cachePolicy = cachePolicy,
            storageRoot = storageRoot,
            tempStorageRoot = tempFolder.newFolder("temp-storage")
        )
    }

    /** A manifest with one script and one stylesheet */
    private val assetManifestJSON = """
        {
            "scripts": "<script src=\"https://example.com/plugin.js\"></script>",
            "styles": "<link rel=\"stylesheet\" href=\"https://example.com/plugin.css\">",
            "allowed_block_types": []
        }
    """.trimIndent()

    /** Helper to create a unique manifest JSON for each test */
    private fun uniqueManifestJSON(identifier: String): String {
        return """
            {
                "scripts": "",
                "styles": "",
                "allowed_block_types": ["$identifier"]
            }
        """.trimIndent()
    }

    // MARK: - hasBundle Tests

    @Test
    fun `hasBundle returns false for non-existent checksum`() {
        val library = makeLibrary()

        val result = library.hasBundle("nonexistent-checksum-12345")
        assertFalse(result)
    }

    // MARK: - existingBundle Tests

    @Test
    fun `existingBundle returns nil for non-existent checksum`() {
        val library = makeLibrary()

        val result = library.existingBundle("nonexistent-checksum-12345")
        assertNull(result)
    }

    // MARK: - fetchManifest Tests

    @Test
    fun `fetchManifest fetches and parses remote manifest`() = runBlocking {
        val manifestJSON = """
            {
                "scripts": "<script src=\"https://example.com/plugin.js\"></script>",
                "styles": "<link rel=\"stylesheet\" href=\"https://example.com/plugin.css\">",
                "allowed_block_types": ["core/paragraph", "core/heading"]
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        assertEquals(listOf("core/paragraph", "core/heading"), manifest.allowedBlockTypes)
        assertTrue(manifest.rawScripts.contains("plugin.js"))
        assertTrue(manifest.rawStyles.contains("plugin.css"))
    }

    @Test
    fun `fetchManifest with ignore cache policy always fetches new data`() = runBlocking {
        val manifestJSON = """
            {
                "scripts": "",
                "styles": "",
                "allowed_block_types": ["core/paragraph"]
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        library.fetchManifest()
        library.fetchManifest()

        assertEquals(2, mockClient.getCallCount)
    }

    @Test
    fun `fetchManifest with always cache policy returns cached manifest when bundle exists on disk`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-cached-manifest-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Always)

        // First, fetch the manifest and create a bundle on disk
        val originalManifest = library.fetchManifest()
        library.buildBundle(originalManifest)

        // Now fetch again - should return the on-disk manifest
        val cachedManifest = library.fetchManifest()

        // The checksums should match since it's the same manifest data
        assertEquals(cachedManifest.checksum, originalManifest.checksum)

        // Verify we made 2 HTTP calls (one for each fetchManifest)
        assertEquals(2, mockClient.getCallCount)
    }

    @Test
    fun `fetchManifest with always cache policy falls back to new manifest when no bundle exists`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-no-cache-fallback-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Always)

        // Fetch with always cache policy when no bundle exists on disk
        val manifest = library.fetchManifest()

        // Should still return a valid manifest (created from remote data)
        assertTrue(manifest.checksum.isNotEmpty())
        assertEquals(1, mockClient.getCallCount)
    }

    // MARK: - readAssetBundles Tests

    @Test
    fun `readAssetBundles returns empty list when no bundles directory exists`() {
        val library = makeLibrary()
        assertTrue(library.readAssetBundles().isEmpty())
    }

    @Test
    fun `readAssetBundles returns empty list when directory exists but has no bundles`() {
        val library = makeLibrary()

        // Create the storage root directory without any bundles
        storageRoot.mkdirs()

        val bundles = library.readAssetBundles()
        assertTrue(bundles.isEmpty())
    }

    @Test
    fun `readAssetBundles returns single bundle after buildBundle`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-single-bundle-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()
        val createdBundle = library.buildBundle(manifest)

        val bundles = library.readAssetBundles()

        assertEquals(1, bundles.size)
        assertEquals(bundles.first().id, createdBundle.id)
    }

    @Test
    fun `readAssetBundles returns multiple bundles sorted by download date`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        // Create first bundle
        val manifest1JSON = uniqueManifestJSON("test-multi-bundle-1-${UUID.randomUUID()}")
        mockClient.getResponse = manifest1JSON.toByteArray()

        val manifest1 = library.fetchManifest()
        val bundle1 = library.buildBundle(manifest1)

        // Small delay to ensure different download dates
        Thread.sleep(10)

        // Create second bundle
        val manifest2JSON = uniqueManifestJSON("test-multi-bundle-2-${UUID.randomUUID()}")
        mockClient.getResponse = manifest2JSON.toByteArray()

        val manifest2 = library.fetchManifest()
        val bundle2 = library.buildBundle(manifest2)

        val bundles = library.readAssetBundles()

        assertEquals(2, bundles.size)

        // Should be sorted newest to oldest (descending by downloadDate)
        assertEquals(bundles[0].id, bundle2.id)
        assertEquals(bundles[1].id, bundle1.id)
        assertTrue(bundles[0].downloadDate > bundles[1].downloadDate)
    }

    @Test
    fun `readAssetBundles orders bundles by when the site's manifest last matched them`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        val library = makeLibrary(httpClient = mockClient)

        mockClient.getResponse = uniqueManifestJSON("earlier-${UUID.randomUUID()}").toByteArray()
        val earlier = library.buildBundle(library.fetchManifest())
        Thread.sleep(10)
        mockClient.getResponse = uniqueManifestJSON("later-${UUID.randomUUID()}").toByteArray()
        val later = library.buildBundle(library.fetchManifest())

        // The site goes back to the earlier manifest
        earlier.copy(lastCheckedDate = java.util.Date(later.downloadDate.time + 1000)).save()

        assertEquals(listOf(earlier.id, later.id), library.readAssetBundles().map { it.id })
    }

    @Test
    fun `EditorAssetBundle reads a manifest stored without a last-checked date`() {
        val bundleRoot = tempFolder.newFolder("bundle")
        val stored = EditorAssetBundle(manifest = LocalEditorAssetManifest.empty, bundleRoot = bundleRoot)
        // As an earlier version wrote it
        File(bundleRoot, "manifest.json").writeText(
            stored.manifestData().also { assertFalse(it.contains("lastCheckedDate")) }
        )

        val bundle = EditorAssetBundle.fromFile(File(bundleRoot, "manifest.json"))

        assertNull(bundle.lastCheckedDate)
        assertEquals(stored.downloadDate, bundle.lastMatchedDate)
    }

    @Test
    fun `readAssetBundles ignores non-directory files in site root`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-ignores-files-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()
        library.buildBundle(manifest)

        // Add a non-directory file to the storage root
        val randomFile = File(storageRoot, "random-file.txt")
        randomFile.writeText("random content")

        val bundles = library.readAssetBundles()

        // Should only return the actual bundle, not the random file
        assertEquals(1, bundles.size)
    }

    @Test
    fun `readAssetBundles returns bundles with correct manifest data`() = runBlocking {
        val blockTypes = listOf("core/paragraph", "core/heading", "core/image")
        val manifestJSON = """
            {
                "scripts": "",
                "styles": "",
                "allowed_block_types": ["core/paragraph", "core/heading", "core/image"]
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()
        library.buildBundle(manifest)

        val bundles = library.readAssetBundles()

        assertEquals(1, bundles.size)

        val retrievedBundle = bundles[0]
        assertEquals(blockTypes, retrievedBundle.manifest.allowedBlockTypes)
    }

    @Test
    fun `readAssetBundles ignores a bundle without its editor representation`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        val library = makeLibrary(httpClient = mockClient)
        val bundle = library.buildBundle(library.fetchManifest())

        // As an earlier version's copy into storage could leave it
        File(bundle.bundleRoot, "editor-representation.json").delete()

        assertTrue(library.readAssetBundles().isEmpty())
        assertNull(library.existingBundle(bundle.id))
    }

    @Test
    fun `buildBundle places a bundle beside a directory already named for its manifest`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        val library = makeLibrary(httpClient = mockClient)
        val manifest = library.fetchManifest()

        val leftover = File(storageRoot, manifest.checksum)
        File(leftover, "manifest.json").apply { parentFile!!.mkdirs() }.writeText("{}")

        val bundle = library.buildBundle(manifest)

        assertTrue(bundle.bundleRoot.name.startsWith("${manifest.checksum}-"))
        assertEquals(bundle.bundleRoot, library.existingBundle(manifest.checksum)?.bundleRoot)
        assertTrue(bundle.hasAssetData("https://example.com/plugin.js"))
        assertEquals("{}", File(leftover, "manifest.json").readText())
    }

    // MARK: - buildBundle Tests

    @Test
    fun `buildBundle returns bundle for manifest with no assets`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-empty-bundle-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        val bundle = library.buildBundle(manifest)

        assertEquals(bundle.manifest.checksum, manifest.checksum)
        assertTrue(bundle.id.isNotEmpty())
        assertEquals(0, mockClient.downloadCallCount)
    }

    @Test
    fun `buildBundle downloads all script and style assets`() = runBlocking {
        val manifestJSON = """
            {
                "scripts": "<script src=\"https://example.com/script1.js\"></script><script src=\"https://example.com/script2.js\"></script>",
                "styles": "<link rel=\"stylesheet\" href=\"https://example.com/style.css\">",
                "allowed_block_types": ["core/paragraph"]
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        val progressTracker = ProgressTracker()

        library.buildBundle(manifest) { progress ->
            progressTracker.append(progress)
        }

        assertEquals(3, mockClient.downloadCallCount)

        // Should have downloaded 3 assets (2 scripts + 1 style)
        assertTrue(mockClient.downloadedURLs.contains("https://example.com/script1.js"))
        assertTrue(mockClient.downloadedURLs.contains("https://example.com/script2.js"))
        assertTrue(mockClient.downloadedURLs.contains("https://example.com/style.css"))

        // Progress should have been reported for each asset
        assertEquals(3, progressTracker.count)
    }

    @Test
    fun `buildBundle reports progress correctly`() = runBlocking {
        val manifestJSON = """
            {
                "scripts": "<script src=\"https://example.com/a.js\"></script><script src=\"https://example.com/b.js\"></script>",
                "styles": "",
                "allowed_block_types": []
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        val progressTracker = ProgressTracker()
        library.buildBundle(manifest) { progress ->
            progressTracker.append(progress)
        }

        // Should have 2 progress updates
        assertEquals(2, progressTracker.count)

        // All updates should have total == 2
        for (progress in progressTracker.updates) {
            assertEquals(2, progress.total)
        }

        // Final progress should be complete
        val lastProgress = progressTracker.updates.lastOrNull()
        assertNotNull(lastProgress)
        assertEquals(1.0, lastProgress!!.fractionCompleted, 0.0)
    }

    @Test
    fun `buildBundle succeeds when an asset download fails`() = runBlocking {
        val manifestJSON = """
            {
                "scripts": "<script src=\"https://example.com/plugin.js\"></script><script src=\"https://stats.example.com/w.js\"></script>",
                "styles": "<link rel=\"stylesheet\" href=\"https://example.com/plugin.css\">",
                "allowed_block_types": []
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf("https://stats.example.com/w.js")

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        val progressTracker = ProgressTracker()
        val bundle = library.buildBundle(manifest) { progress ->
            progressTracker.append(progress)
        }

        assertEquals(manifest.checksum, bundle.id)
        assertEquals(3, mockClient.downloadCallCount)
        assertTrue(bundle.hasAssetData("https://example.com/plugin.js"))
        assertTrue(bundle.hasAssetData("https://example.com/plugin.css"))
        // The mock writes a partial file before failing, which would be served in place of the
        // network response
        assertFalse(bundle.hasAssetData("https://stats.example.com/w.js"))

        // The failed asset still counts toward progress, so loading completes
        assertEquals(1.0, progressTracker.updates.last().fractionCompleted, 0.0)
    }

    @Test
    fun `buildBundle succeeds when every asset download fails`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf(
            "https://example.com/plugin.js",
            "https://example.com/plugin.css"
        )

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()
        val bundle = library.buildBundle(manifest)

        assertEquals(manifest.checksum, bundle.id)
        assertFalse(bundle.hasAssetData("https://example.com/plugin.js"))
        assertFalse(bundle.hasAssetData("https://example.com/plugin.css"))
        assertEquals(1, library.readAssetBundles().size)
        // The bundle reads as incomplete, so the next prepare retries its assets
        assertEquals(
            setOf("https://example.com/plugin.js", "https://example.com/plugin.css"),
            library.missingAssets(bundle).toSet()
        )
    }

    @Test
    fun `missingAssets is empty for a complete bundle`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val bundle = library.buildBundle(library.fetchManifest())

        assertTrue(library.missingAssets(bundle).isEmpty())
    }

    @Test
    fun `buildBundle downloads only the assets the bundle on disk lacks`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")

        val library = makeLibrary(httpClient = mockClient)
        val manifest = library.fetchManifest()
        library.buildBundle(manifest)

        mockClient.failingDownloadURLs = emptySet()
        val downloadsBefore = mockClient.downloadedURLs.size
        val bundle = library.buildBundle(manifest)

        assertEquals(listOf("https://example.com/plugin.js"), mockClient.downloadedURLs.drop(downloadsBefore))
        assertTrue(bundle.hasAssetData("https://example.com/plugin.js"))
        assertTrue(bundle.hasAssetData("https://example.com/plugin.css"))
        assertTrue(library.missingAssets(bundle).isEmpty())
    }

    @Test
    fun `buildBundle keeps an earlier copy of an asset that fails to download`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()

        // An `Ignore` build downloads every asset again, even with a complete bundle on disk
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)
        val manifest = library.fetchManifest()
        library.buildBundle(manifest)

        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")
        val bundle = library.buildBundle(manifest)

        assertTrue(bundle.hasAssetData("https://example.com/plugin.js"))
        assertTrue(bundle.hasAssetData("https://example.com/plugin.css"))
    }

    @Test
    fun `buildBundle returns the bundle on disk unchanged when every retry fails`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")

        val library = makeLibrary(httpClient = mockClient)
        val manifest = library.fetchManifest()
        val first = library.buildBundle(manifest)

        val second = library.buildBundle(manifest)

        assertEquals(first.downloadDate, second.downloadDate)
        assertEquals(first.bundleRoot, second.bundleRoot)
        assertTrue(second.hasAssetData("https://example.com/plugin.css"))
        assertFalse(second.hasAssetData("https://example.com/plugin.js"))
    }

    @Test
    fun `buildBundle retries missing assets in a new bundle, leaving the one on disk unchanged`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")

        val library = makeLibrary(httpClient = mockClient)
        val manifest = library.fetchManifest()
        val first = library.buildBundle(manifest)

        // Stands in for a file an editor is reading. Rewriting it would change its timestamp.
        val cachedStyle = first.assetDataPath("https://example.com/plugin.css")
        cachedStyle.setLastModified(1_000_000_000_000)

        mockClient.failingDownloadURLs = emptySet()
        val second = library.buildBundle(manifest)

        assertNotEquals(first.bundleRoot, second.bundleRoot)
        assertEquals(second.bundleRoot, library.readAssetBundles().first().bundleRoot)
        assertTrue(second.hasAssetData("https://example.com/plugin.js"))
        assertTrue(second.hasAssetData("https://example.com/plugin.css"))
        assertFalse(first.hasAssetData("https://example.com/plugin.js"))
        assertEquals(1_000_000_000_000, cachedStyle.lastModified())
    }

    @Test
    fun `buildBundle under Ignore returns the bundle on disk when every asset comes back the same`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)
        val manifest = library.fetchManifest()
        val first = library.buildBundle(manifest)

        val second = library.buildBundle(manifest)

        assertEquals(first.bundleRoot, second.bundleRoot)
        assertEquals(1, library.readAssetBundles().size)
    }

    @Test
    fun `downloadAssetBundle keeps the bundle on disk when no asset of a new manifest downloads`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")

        val library = makeLibrary(httpClient = mockClient)
        val first = library.downloadAssetBundle()

        // The site's manifest changes, and none of its assets can be downloaded
        mockClient.getResponse = assetManifestJSON.replace("plugin.css", "plugin.css?ver=2").toByteArray()
        mockClient.failingDownloadURLs = setOf(
            "https://example.com/plugin.js",
            "https://example.com/plugin.css?ver=2"
        )

        assertThrows(IOException::class.java) {
            runBlocking { library.downloadAssetBundle() }
        }

        library.cleanup()

        assertEquals(listOf(first.id), library.readAssetBundles().map { it.id })
        assertTrue(library.readAssetBundles().first().hasAssetData("https://example.com/plugin.css"))
    }

    @Test
    fun `downloadAssetBundle keeps the bundle on disk when a new manifest's bundle would be missing more assets`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")

        val library = makeLibrary(httpClient = mockClient)
        val first = library.downloadAssetBundle()

        // The site's manifest changes, and two of its three assets fail to download
        mockClient.getResponse = """
            {
                "scripts": "<script src=\"https://example.com/plugin.js\"></script><script src=\"https://example.com/extra.js?ver=2\"></script>",
                "styles": "<link rel=\"stylesheet\" href=\"https://example.com/plugin.css?ver=2\">",
                "allowed_block_types": []
            }
        """.trimIndent().toByteArray()
        mockClient.failingDownloadURLs = setOf(
            "https://example.com/plugin.js",
            "https://example.com/plugin.css?ver=2"
        )

        assertThrows(IOException::class.java) {
            runBlocking { library.downloadAssetBundle() }
        }

        assertEquals(listOf(first.id), library.readAssetBundles().map { it.id })
    }

    @Test
    fun `downloadAssetBundle saves a new manifest's bundle missing no more assets than the bundle on disk`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        mockClient.failingDownloadURLs = setOf("https://example.com/plugin.js")

        val library = makeLibrary(httpClient = mockClient)
        library.downloadAssetBundle()

        // The site's manifest changes, and the same blocked asset fails again
        mockClient.getResponse = assetManifestJSON.replace("plugin.css", "plugin.css?ver=2").toByteArray()

        val second = library.downloadAssetBundle()

        assertEquals(second.id, library.readAssetBundles().first().id)
        assertTrue(second.hasAssetData("https://example.com/plugin.css?ver=2"))
    }

    // MARK: - downloadAssetBundle Tests

    @Test
    fun `downloadAssetBundle fetches manifest and builds bundle`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-download-bundle-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient)

        val bundle = library.downloadAssetBundle()

        assertTrue(bundle.id.isNotEmpty())
        assertEquals(1, mockClient.getCallCount)  // One call for the manifest
    }

    @Test
    fun `downloadAssetBundle reports progress`() = runBlocking {
        val manifestJSON = """
            {
                "scripts": "<script src=\"https://example.com/script.js\"></script>",
                "styles": "",
                "allowed_block_types": []
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient)

        val progressTracker = ProgressTracker()
        library.downloadAssetBundle { progress ->
            progressTracker.append(progress)
        }

        assertEquals(1, progressTracker.count)
        assertEquals(1, progressTracker.updates.first().total)
    }

    // MARK: - fetchManifest with Real Manifest Data Tests

    @Test
    fun `fetchManifest parses real manifest test case with many block types`() = runBlocking {
        val manifestData = TestResources.loadResource("editor-asset-manifest-test-case-1.json")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestData.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        // Verify block types are parsed correctly
        assertTrue(manifest.allowedBlockTypes.contains("core/paragraph"))
        assertTrue(manifest.allowedBlockTypes.contains("core/heading"))
        assertTrue(manifest.allowedBlockTypes.contains("core/image"))
        assertTrue(manifest.allowedBlockTypes.contains("jetpack/ai-assistant"))
        assertTrue(manifest.allowedBlockTypes.size > 100)

        // Verify scripts are present
        assertTrue(manifest.rawScripts.contains("wp-polyfill"))
        assertTrue(manifest.rawScripts.contains("jquery"))
        assertTrue(manifest.rawScripts.contains("react"))
    }

    @Test
    fun `fetchManifest generates consistent checksum for same data`() = runBlocking {
        val manifestData = TestResources.loadResource("editor-asset-manifest-test-case-1.json")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestData.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest1 = library.fetchManifest()
        val manifest2 = library.fetchManifest()

        assertEquals(manifest1.checksum, manifest2.checksum)
        assertTrue(manifest1.checksum.isNotEmpty())
    }

    // MARK: - EditorAssetBundle Tests

    @Test
    fun `EditorAssetBundle can be created from manifest`() = runBlocking {
        val manifestData = TestResources.loadResource("editor-asset-manifest-test-case-1.json")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestData.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        val bundleRoot = tempFolder.newFolder("bundle")
        val bundle = EditorAssetBundle(manifest = manifest, bundleRoot = bundleRoot)

        assertEquals(bundle.id, manifest.checksum)
        assertEquals(bundle.manifest.allowedBlockTypes, manifest.allowedBlockTypes)
    }

    @Test
    fun `EditorAssetBundle downloadDate is set on creation`() {
        val beforeCreation = java.util.Date()

        val bundleRoot = tempFolder.newFolder("bundle")
        val bundle = EditorAssetBundle(manifest = LocalEditorAssetManifest.empty, bundleRoot = bundleRoot)

        val afterCreation = java.util.Date()

        assertTrue(bundle.downloadDate >= beforeCreation)
        assertTrue(bundle.downloadDate <= afterCreation)
    }

    @Test
    fun `Multiple bundles from same manifest have same ID`() = runBlocking {
        val manifestData = TestResources.loadResource("editor-asset-manifest-test-case-1.json")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestData.toByteArray()

        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        val manifest = library.fetchManifest()

        val bundleRoot1 = tempFolder.newFolder("bundle1")
        val bundleRoot2 = tempFolder.newFolder("bundle2")
        val bundle1 = EditorAssetBundle(manifest = manifest, bundleRoot = bundleRoot1)
        val bundle2 = EditorAssetBundle(manifest = manifest, bundleRoot = bundleRoot2)

        assertEquals(bundle1.id, bundle2.id)
    }

    // MARK: - CachePolicy Tests

    @Test
    fun `EditorCachePolicy always is default behavior`() = runBlocking {
        val manifestJSON = """
            {
                "scripts": "",
                "styles": "",
                "allowed_block_types": []
            }
        """.trimIndent()

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        val library = makeLibrary(httpClient = mockClient)

        // Call fetchManifest with default cache policy
        library.fetchManifest()

        // The HTTP client should have been called
        assertEquals(1, mockClient.getCallCount)
    }

    @Test
    fun `EditorCachePolicy maxAge uses cached manifest when within timeout`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-maxage-within-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        // Set maxAge to 1 hour (3600000 milliseconds)
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.MaxAge(3_600_000))

        // First fetch and create the bundle
        val originalManifest = library.fetchManifest()
        library.buildBundle(originalManifest)

        // Second fetch should use cached manifest since we're within the 1 hour timeout
        val cachedManifest = library.fetchManifest()

        assertEquals(cachedManifest.checksum, originalManifest.checksum)
        // Should have made 2 HTTP calls but second one used cached bundle
        assertEquals(2, mockClient.getCallCount)
    }

    @Test
    fun `EditorCachePolicy maxAge fetches new manifest when timeout expired`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-maxage-expired-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        // Set maxAge to 0 milliseconds (immediately expired)
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.MaxAge(0))

        // First fetch and create the bundle
        val originalManifest = library.fetchManifest()
        library.buildBundle(originalManifest)

        // Second fetch should NOT use cached manifest since maxAge(0) means immediately expired
        val newManifest = library.fetchManifest()

        // The checksums should still match (same data) but the cache was bypassed
        assertEquals(newManifest.checksum, originalManifest.checksum)
        assertEquals(2, mockClient.getCallCount)
    }

    @Test
    fun `EditorCachePolicy maxAge with short timeout expires after delay`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-maxage-delay-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        // Set maxAge to 50 milliseconds
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.MaxAge(50))

        // First fetch and create the bundle
        val originalManifest = library.fetchManifest()
        library.buildBundle(originalManifest)

        // Wait for the cache to expire
        Thread.sleep(100)

        // Third fetch should bypass cache since it's expired
        library.fetchManifest()

        // Both fetches should have made HTTP calls since cache expired
        assertEquals(2, mockClient.getCallCount)
    }

    @Test
    fun `EditorCachePolicy maxAge uses cache before expiry then fetches after`() = runBlocking {
        val manifestJSON = uniqueManifestJSON("test-maxage-transition-${UUID.randomUUID()}")

        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = manifestJSON.toByteArray()

        // Set maxAge to 100 milliseconds
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.MaxAge(100))

        // First fetch and create the bundle
        val originalManifest = library.fetchManifest()
        library.buildBundle(originalManifest)

        // Immediate second fetch should use cache (within 100ms)
        val cachedManifest = library.fetchManifest()
        assertEquals(cachedManifest.checksum, originalManifest.checksum)

        // Wait for cache to expire
        Thread.sleep(150)

        // Third fetch should create new manifest since cache expired
        val newManifest = library.fetchManifest()
        assertEquals(newManifest.checksum, originalManifest.checksum)

        // Should have made 3 HTTP calls total
        assertEquals(3, mockClient.getCallCount)
    }

    // MARK: - cleanup and purge Tests

    @Test
    fun `cleanup removes the bundles an earlier launch left behind, except the latest`() = runBlocking {
        val planted = plantBundles(
            uniqueManifestJSON("bundle-1-${UUID.randomUUID()}"),
            uniqueManifestJSON("bundle-2-${UUID.randomUUID()}"),
            uniqueManifestJSON("bundle-3-${UUID.randomUUID()}")
        )
        val library = makeLibrary()

        library.cleanup()

        assertEquals(listOf(planted[2].id), library.readAssetBundles().map { it.id })
    }

    @Test
    fun `cleanup keeps a bundle handed out since launch, and purge removes it anyway`() = runBlocking {
        val planted = plantBundles(
            uniqueManifestJSON("bundle-1-${UUID.randomUUID()}"),
            uniqueManifestJSON("bundle-2-${UUID.randomUUID()}")
        )
        val library = makeLibrary()
        assertNotNull(library.handOut(planted[0]))

        library.cleanup()
        assertEquals(setOf(planted[0].id, planted[1].id), library.readAssetBundles().map { it.id }.toSet())

        library.purge()
        assertTrue(library.readAssetBundles().isEmpty())
    }

    @Test
    fun `cleanup keeps a bundle built since launch`() = runBlocking {
        val planted = plantBundles(uniqueManifestJSON("planted-${UUID.randomUUID()}"))
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        val library = makeLibrary(httpClient = mockClient)
        val built = library.buildBundle(library.fetchManifest())

        // The planted bundle is the latest, but the built one may be open in an editor
        planted[0].copy(lastCheckedDate = java.util.Date(built.downloadDate.time + 1000)).save()
        library.cleanup()

        assertEquals(2, library.readAssetBundles().size)
    }

    @Test
    fun `cleanup keeps the bundle the site's manifest last matched, even if another was downloaded later`() = runBlocking {
        val earlierManifest = uniqueManifestJSON("earlier-${UUID.randomUUID()}")
        val planted = plantBundles(earlierManifest, uniqueManifestJSON("later-${UUID.randomUUID()}"))
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = earlierManifest.toByteArray()
        val library = makeLibrary(httpClient = mockClient)

        // The site goes back to the earlier manifest
        val bundle = library.downloadAssetBundle()
        library.cleanup()

        assertEquals(planted[0].bundleRoot, bundle.bundleRoot)
        assertEquals(listOf(planted[0].id), library.readAssetBundles().map { it.id })
    }

    @Test
    fun `buildBundle dates a new bundle by when its manifest was fetched`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        val library = makeLibrary(httpClient = mockClient)
        val fetchDate = java.util.Date(System.currentTimeMillis() - 60_000)

        val bundle = library.buildBundle(library.fetchManifest(), fetchedAt = fetchDate)

        assertEquals(fetchDate, bundle.lastCheckedDate)
        assertEquals(fetchDate, library.readAssetBundles().first().lastCheckedDate)
    }

    @Test
    fun `handOut returns null for a bundle no longer on disk`() = runBlocking {
        val planted = plantBundles(uniqueManifestJSON("gone-${UUID.randomUUID()}"))
        val library = makeLibrary()

        planted[0].bundleRoot.deleteRecursively()

        assertNull(library.handOut(planted[0]))
    }

    @Test
    fun `cleanup removes a move into storage that was interrupted`() = runBlocking {
        plantBundles(uniqueManifestJSON("planted-${UUID.randomUUID()}"))
        val staged = File(storageRoot, "${UUID.randomUUID()}.download").apply { mkdirs() }
        val library = makeLibrary()

        library.cleanup()

        assertFalse(staged.exists())
        assertEquals(1, library.readAssetBundles().size)
    }

    /**
     * Puts a bundle for each of [manifests] in [storageRoot], as an earlier launch would have left
     * them. The last manifest's bundle is the latest, and none has been handed out by this process,
     * so `cleanup()` is free to remove all but the latest.
     */
    private suspend fun plantBundles(vararg manifests: String): List<EditorAssetBundle> {
        val scratchRoot = tempFolder.newFolder()
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        val library = EditorAssetsLibrary(
            configuration = testConfiguration,
            httpClient = mockClient,
            storageRoot = scratchRoot,
            tempStorageRoot = tempFolder.newFolder()
        )
        storageRoot.mkdirs()

        return manifests.map { manifest ->
            mockClient.getResponse = manifest.toByteArray()
            val bundle = library.buildBundle(library.fetchManifest())
            val destination = File(storageRoot, bundle.bundleRoot.name)
            assertTrue(bundle.bundleRoot.renameTo(destination))
            // Distinct dates keep the order of `manifests`
            Thread.sleep(2)
            EditorAssetBundle.fromFile(File(destination, "manifest.json"))
        }
    }

    @Test
    fun `purge removes all bundles`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        val library = makeLibrary(httpClient = mockClient, cachePolicy = EditorCachePolicy.Ignore)

        // Create bundles
        mockClient.getResponse = uniqueManifestJSON("bundle-1-${UUID.randomUUID()}").toByteArray()
        library.buildBundle(library.fetchManifest())

        mockClient.getResponse = uniqueManifestJSON("bundle-2-${UUID.randomUUID()}").toByteArray()
        library.buildBundle(library.fetchManifest())

        assertEquals(2, library.readAssetBundles().size)

        library.purge()

        assertTrue(library.readAssetBundles().isEmpty())
    }
}

// MARK: - Progress Tracker for Tests

class ProgressTracker {
    private val _updates = CopyOnWriteArrayList<EditorProgress>()

    val updates: List<EditorProgress>
        get() = _updates.toList()

    val count: Int
        get() = _updates.size

    fun append(progress: EditorProgress) {
        _updates.add(progress)
    }
}

// MARK: - Mock HTTP Client for EditorAssetsLibrary Tests

class EditorAssetsLibraryMockHTTPClient : EditorHTTPClientProtocol {

    var getResponse: ByteArray = ByteArray(0)
    var getCallCount = 0
        private set
    var downloadCallCount = 0
        private set
    var downloadedURLs = CopyOnWriteArrayList<String>()
        private set

    /** URLs whose downloads write partial content and then fail, like a dropped connection. */
    var failingDownloadURLs: Set<String> = emptySet()

    private val lock = Any()

    override suspend fun download(url: String, destination: File): EditorHTTPClientDownloadResponse {
        synchronized(lock) {
            downloadCallCount++
            downloadedURLs.add(url)
        }

        // Ensure parent directories exist
        destination.parentFile?.mkdirs()

        if (url in failingDownloadURLs) {
            destination.writeText("partial")
            throw java.net.ConnectException("Failed to connect to $url")
        }

        // Write mock content to the destination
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
        }

        return EditorHTTPClientResponse(
            data = getResponse,
            statusCode = 200,
            headers = EditorHTTPHeaders()
        )
    }
}
