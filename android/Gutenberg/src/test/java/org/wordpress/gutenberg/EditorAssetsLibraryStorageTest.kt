package org.wordpress.gutenberg

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.wordpress.gutenberg.model.EditorAssetBundle
import org.wordpress.gutenberg.model.LocalEditorAssetManifest
import org.wordpress.gutenberg.stores.EditorAssetsLibrary
import java.io.File
import java.util.Date
import java.util.UUID

/**
 * Tests of how [EditorAssetsLibrary] keeps bundles in storage: which is the latest, how they're
 * placed, and which ones `cleanup()` keeps.
 */
class EditorAssetsLibraryStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var storageRoot: File

    /** A manifest with one script and one stylesheet */
    private val assetManifestJSON = """
        {
            "scripts": "<script src=\"https://example.com/plugin.js\"></script>",
            "styles": "<link rel=\"stylesheet\" href=\"https://example.com/plugin.css\">",
            "allowed_block_types": []
        }
    """.trimIndent()

    @Before
    fun setUp() {
        storageRoot = tempFolder.newFolder("assets")
    }

    private fun makeLibrary(
        httpClient: EditorHTTPClientProtocol = EditorAssetsLibraryMockHTTPClient()
    ): EditorAssetsLibrary = EditorAssetsLibrary(
        configuration = EditorAssetsLibraryTest.testConfiguration,
        httpClient = httpClient,
        storageRoot = storageRoot,
        tempStorageRoot = tempFolder.newFolder()
    )

    /** A manifest with no assets, unique to [identifier] */
    private fun uniqueManifestJSON(identifier: String): String = """
        {
            "scripts": "",
            "styles": "",
            "allowed_block_types": ["$identifier"]
        }
    """.trimIndent()

    // MARK: - readAssetBundles Tests

    @Test
    fun `readAssetBundles orders bundles by when the site's manifest last matched them`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        val library = makeLibrary(mockClient)

        mockClient.getResponse = uniqueManifestJSON("earlier-${UUID.randomUUID()}").toByteArray()
        val earlier = library.buildBundle(library.fetchManifest())
        Thread.sleep(10)
        mockClient.getResponse = uniqueManifestJSON("later-${UUID.randomUUID()}").toByteArray()
        val later = library.buildBundle(library.fetchManifest())

        // The site goes back to the earlier manifest
        earlier.copy(lastCheckedDate = Date(later.downloadDate.time + 1000)).save()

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
    fun `readAssetBundles ignores a bundle without its editor representation`() = runBlocking {
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = assetManifestJSON.toByteArray()
        val library = makeLibrary(mockClient)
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
        val library = makeLibrary(mockClient)
        val manifest = library.fetchManifest()

        val leftover = File(storageRoot, manifest.checksum)
        File(leftover, "manifest.json").apply { parentFile!!.mkdirs() }.writeText("{}")

        val bundle = library.buildBundle(manifest)

        assertTrue(bundle.bundleRoot.name.startsWith("${manifest.checksum}-"))
        assertEquals(bundle.bundleRoot, library.existingBundle(manifest.checksum)?.bundleRoot)
        assertTrue(bundle.hasAssetData("https://example.com/plugin.js"))
        assertEquals("{}", File(leftover, "manifest.json").readText())
    }

    // MARK: - cleanup Tests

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
        val library = makeLibrary(mockClient)
        val built = library.buildBundle(library.fetchManifest())

        // The planted bundle is the latest, but the built one may be open in an editor
        planted[0].copy(lastCheckedDate = Date(built.downloadDate.time + 1000)).save()
        library.cleanup()

        assertEquals(2, library.readAssetBundles().size)
    }

    @Test
    fun `cleanup keeps the bundle the site's manifest last matched, even if another was downloaded later`() = runBlocking {
        val earlierManifest = uniqueManifestJSON("earlier-${UUID.randomUUID()}")
        val planted = plantBundles(earlierManifest, uniqueManifestJSON("later-${UUID.randomUUID()}"))
        val mockClient = EditorAssetsLibraryMockHTTPClient()
        mockClient.getResponse = earlierManifest.toByteArray()
        val library = makeLibrary(mockClient)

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
        val library = makeLibrary(mockClient)
        val fetchDate = Date(System.currentTimeMillis() - 60_000)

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

    @Test
    fun `cleanup removes a bundle that an interrupted delete left without its editor representation`() =
        assertCleanupRemovesDamagedBundle { File(it, "editor-representation.json").delete() }

    @Test
    fun `cleanup removes a bundle that an interrupted delete left without its manifest`() =
        assertCleanupRemovesDamagedBundle { File(it, "manifest.json").delete() }

    @Test
    fun `cleanup removes a bundle whose manifest can't be read`() =
        assertCleanupRemovesDamagedBundle { File(it, "manifest.json").writeText("{") }

    @Test
    fun `cleanup keeps files in the site's storage that aren't bundles`() = runBlocking {
        plantBundles(uniqueManifestJSON("planted-${UUID.randomUUID()}"))
        val file = File(storageRoot, "notes.txt").apply { writeText("kept") }
        val library = makeLibrary()

        library.cleanup()

        assertTrue(file.exists())
        assertEquals(1, library.readAssetBundles().size)
    }

    /**
     * Damages the earlier of two planted bundles with [damage], then checks that `cleanup()`
     * removes it and keeps the latest.
     */
    private fun assertCleanupRemovesDamagedBundle(damage: (File) -> Unit) = runBlocking {
        val planted = plantBundles(
            uniqueManifestJSON("damaged-${UUID.randomUUID()}"),
            uniqueManifestJSON("latest-${UUID.randomUUID()}")
        )
        damage(planted[0].bundleRoot)
        val library = makeLibrary()

        library.cleanup()

        assertFalse(planted[0].bundleRoot.exists())
        assertEquals(listOf(planted[1].bundleRoot), library.readAssetBundles().map { it.bundleRoot })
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
            configuration = EditorAssetsLibraryTest.testConfiguration,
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
}
