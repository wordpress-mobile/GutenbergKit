package org.wordpress.gutenberg.stores

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.wordpress.gutenberg.EditorHTTPClient
import org.wordpress.gutenberg.EditorHTTPClientProtocol
import org.wordpress.gutenberg.appendingRestPath
import org.wordpress.gutenberg.model.EditorAssetBundle
import org.wordpress.gutenberg.model.EditorCachePolicy
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.model.EditorProgress
import org.wordpress.gutenberg.model.EditorProgressCallback
import org.wordpress.gutenberg.model.LocalEditorAssetManifest
import org.wordpress.gutenberg.model.RemoteEditorAssetManifest
import org.wordpress.gutenberg.model.http.EditorHttpMethod
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.Date
import java.util.UUID

/**
 * The Editor Asset Library is a site-specific repository of remote assets that can be downloaded
 * to the local device to support plugins and theme styles.
 */
class EditorAssetsLibrary(
    private val configuration: EditorConfiguration,
    private val httpClient: EditorHTTPClientProtocol,
    private val cachePolicy: EditorCachePolicy = EditorCachePolicy.Always,
    private val storageRoot: File,
    private val tempStorageRoot: File
) {
    private val mutex = Mutex()

    companion object {
        private const val TAG = "EditorAssetsLibrary"
        private const val MANIFEST_FILENAME = "manifest.json"
        private const val EDITOR_REPRESENTATION_FILENAME = "editor-representation.json"
        private val SUPPORTED_EXTENSIONS = listOf(".js", ".css", ".js.map")

        // The longest file or directory name ext4 and f2fs allow
        private const val MAX_NAME_BYTES = 255

        /**
         * Guards every change to storage, and [handedOut]. Every service creates its own library,
         * so this is shared across all of them.
         */
        private val storageLock = Any()

        /**
         * The directory of every bundle this process has handed to a caller. An editor, or
         * dependencies a host is holding, may still be reading one, so `cleanup()` keeps them.
         */
        private val handedOut = mutableSetOf<String>()

        private fun storageKey(bundleRoot: File): String = bundleRoot.absoluteFile.normalize().path
    }

    init {
        if (!storageRoot.exists()) {
            storageRoot.mkdirs()
        }
    }

    // MARK: - Manifest Handling

    /**
     * Retrieve the manifest for a given site configuration.
     *
     * Applications should periodically check for a new editor manifest. This can be very expensive,
     * so this method defaults to returning an existing one on-disk based on the library's cache policy.
     */
    suspend fun fetchManifest(): LocalEditorAssetManifest =
        withContext(Dispatchers.IO) {
            if (!configuration.plugins) {
                return@withContext LocalEditorAssetManifest.empty
            }

            val url = editorAssetsUrl(configuration)
            val response = httpClient.perform(EditorHttpMethod.GET, url)
            val remoteManifest = RemoteEditorAssetManifest.fromData(response.stringData)

            val existingBundle = existingBundle(remoteManifest.checksum)
            if (existingBundle != null && cachePolicy.allowsResponseWith(existingBundle.lastMatchedDate)) {
                return@withContext existingBundle.manifest
            }

            LocalEditorAssetManifest.fromRemoteManifest(remoteManifest)
        }

    // MARK: - Bundle Handling

    /**
     * The downloaded asset bundles for a given `EditorConfiguration`, latest first: ordered by when
     * the site's manifest last matched each one.
     */
    fun readAssetBundles(): List<EditorAssetBundle> = readAssetBundles { true }

    /**
     * The bundles in directories whose names pass [isIncluded], latest first. Filtering by name
     * first avoids decoding every bundle's manifest.
     */
    private fun readAssetBundles(isIncluded: (String) -> Boolean): List<EditorAssetBundle> {
        if (!storageRoot.exists()) {
            storageRoot.mkdirs()
        }

        return storageRoot.listFiles()
            ?.filter { it.isDirectory }
            ?.filter { !it.name.endsWith(".download") } // Don't include bundles being downloaded
            ?.filter { isIncluded(it.name) }
            ?.filter { isCompleteBundle(it) }
            ?.mapNotNull { dir ->
                try {
                    EditorAssetBundle.fromFile(File(dir, MANIFEST_FILENAME))
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to load bundle from ${dir.name}", e)
                    null
                }
            }
            // Not by download date: a site can go back to an earlier manifest, whose bundle was
            // downloaded before the one that replaced it
            ?.sortedByDescending { it.lastMatchedDate }
            ?: emptyList()
    }

    /**
     * Whether [dir] holds a whole bundle. Bundles are moved into storage complete, but one copied
     * in by an earlier version can be missing its editor representation.
     */
    private fun isCompleteBundle(dir: File): Boolean =
        File(dir, MANIFEST_FILENAME).exists() && File(dir, EDITOR_REPRESENTATION_FILENAME).exists()

    /**
     * Fetches the latest manifest from the server and downloads all of its resources, caching them on-disk.
     *
     * @param progress An optional callback that receives progress updates as assets are downloaded.
     * @return The downloaded `EditorAssetBundle` containing all cached assets.
     * @throws Exception if the manifest cannot be fetched. Assets that fail to download are left
     *         out of the bundle, as described in [buildBundle].
     */
    suspend fun downloadAssetBundle(
        progress: EditorProgressCallback? = null
    ): EditorAssetBundle {
        val fetchDate = Date()
        val manifest = fetchManifest()
        return buildBundle(manifest, fetchedAt = fetchDate, progress = progress)
    }

    /**
     * Checks whether a complete bundle with the given manifest checksum exists on disk.
     */
    fun hasBundle(checksum: String): Boolean = existingBundle(checksum) != null

    /**
     * Retrieves an existing bundle from disk if one exists for the given manifest checksum.
     *
     * A manifest can have more than one bundle on disk. This returns the newest.
     */
    fun existingBundle(checksum: String): EditorAssetBundle? =
        // A bundle's directory is its manifest's checksum, optionally followed by `-<UUID>`
        readAssetBundles { it == checksum || it.startsWith("$checksum-") }
            .firstOrNull { it.id == checksum }

    // MARK: - Individual Asset Handling

    /**
     * Downloads all of the assets for a given manifest and assembles them into a bundle.
     *
     * Assets are downloaded concurrently and stored in a temporary directory. Once all downloads
     * finish, the bundle is moved to its final location. A failed download leaves that asset out.
     *
     * When a bundle for the same manifest is already on disk with every asset, it's returned. If
     * it's missing assets, only those are downloaded, except under [EditorCachePolicy.Ignore],
     * which downloads every asset. A bundle on disk is never changed, because an editor may be
     * reading it: if anything new downloads, a new bundle with that bundle's assets and the new
     * ones goes beside it. Otherwise the bundle on disk is returned.
     *
     * The bundle returned is marked as matching the site's manifest at [fetchedAt], when the
     * manifest was fetched, which makes it the latest bundle.
     *
     * An asset that fails to download is copied from the latest bundle on disk whose manifest
     * links the same URL. Without one, the asset is left out, and the bundle reads as missing it.
     */
    suspend fun buildBundle(
        manifest: LocalEditorAssetManifest,
        fetchedAt: Date = Date(),
        progress: EditorProgressCallback? = null
    ): EditorAssetBundle = withContext(Dispatchers.IO) {
        // Don't bother building a bundle from an empty manifest
        if (manifest == LocalEditorAssetManifest.empty) {
            progress?.invoke(EditorProgress(completed = 100, total = 100))
            return@withContext EditorAssetBundle.empty
        }

        // Another library can publish a bundle for this manifest, or `cleanup()` remove this
        // one, while this one works. Then what was found here is out of date, so look again.
        var bundle: EditorAssetBundle? = null
        while (bundle == null) {
            bundle = reuseOrBuildBundle(manifest, fetchedAt, progress)
        }
        bundle
    }

    /**
     * Returns the bundle on disk for [manifest] if it has every asset, and otherwise builds one.
     *
     * Returns `null` if another library published a bundle for the manifest, or `cleanup()`
     * removed the one found, in the meantime. The caller then looks again.
     */
    private suspend fun reuseOrBuildBundle(
        manifest: LocalEditorAssetManifest,
        fetchedAt: Date,
        progress: EditorProgressCallback?
    ): EditorAssetBundle? {
        val existingBundle = existingBundle(manifest.checksum)
        val assets = downloadableAssets(manifest)
        val keepsExistingAssets = existingBundle != null && cachePolicy != EditorCachePolicy.Ignore
        val pending = if (keepsExistingAssets) missingAssets(existingBundle!!, assets) else assets

        if (existingBundle != null && pending.isEmpty()) {
            progress?.invoke(EditorProgress(completed = 1, total = 1))
            return markLatest(existingBundle, fetchedAt)
        }

        val tempDirectory = File(tempStorageRoot, UUID.randomUUID().toString())
        tempDirectory.mkdirs()

        val bundle = EditorAssetBundle(
            manifest = manifest,
            bundleRoot = tempDirectory
        )

        val downloaded = downloadAssets(pending, into = bundle, total = assets.size, progress)

        // For an asset that failed to download, an earlier copy from disk is better than none
        val carried = carryForward(pending - downloaded.toSet(), into = bundle)

        if (existingBundle != null) {
            // Checked before copying anything, so a retry that fails again costs no disk work
            val isUnchanged = if (keepsExistingAssets) {
                downloaded.isEmpty() && carried.isEmpty()
            } else {
                hasSameAssets(bundle, existingBundle)
            }

            if (isUnchanged) {
                bundle.bundleRoot.deleteRecursively()
                return markLatest(existingBundle, fetchedAt)
            }

            if (keepsExistingAssets) {
                copyAssets(from = existingBundle, into = bundle, assets)
            }
        }

        // Write the manifest
        bundle.save()

        // Build and store the editor representation
        val editorRepresentation = manifest.buildEditorRepresentation(
            urlScheme = "https",
            shouldUsePlugins = configuration.plugins,
            shouldUseThemeStyles = configuration.themeStyles
        )
        bundle.setEditorRepresentation(editorRepresentation)

        val placed = place(bundle, matchedAt = fetchedAt, replacing = existingBundle)
        if (placed == null) {
            bundle.bundleRoot.deleteRecursively()
        }
        return placed
    }

    /**
     * Records that the site's manifest matched [bundle] at [matchDate], and marks the bundle as
     * handed out. This makes it the site's latest bundle, unless another manifest has been seen
     * since.
     *
     * Returns `null` if the bundle is gone, or is no longer its manifest's latest bundle on disk:
     * another library has published a newer one, and marking this one would put it back in front.
     */
    private fun markLatest(bundle: EditorAssetBundle, matchDate: Date): EditorAssetBundle? =
        synchronized(storageLock) {
            val recorded = existingBundle(bundle.id)
            if (recorded == null || storageKey(recorded.bundleRoot) != storageKey(bundle.bundleRoot)) {
                return@synchronized null
            }

            handedOut.add(storageKey(recorded.bundleRoot))

            // Keep a later match date if another library has already recorded one
            val latestBundle = recorded.copy(
                lastCheckedDate = maxOf(recorded.lastMatchedDate, matchDate)
            )

            try {
                rewriteManifest(latestBundle)
            } catch (e: IOException) {
                // The bundle is still complete and correct, so return it anyway. It just won't
                // sort as the latest on disk.
                Log.w(TAG, "Failed to mark asset bundle ${bundle.id} as the latest", e)
            }

            latestBundle
        }

    /**
     * Overwrites [bundle]'s `manifest.json` in storage in one step, so a reader never sees it half
     * written. Call it with [storageLock] held, after checking the bundle is still there.
     */
    private fun rewriteManifest(bundle: EditorAssetBundle) {
        val manifestFile = File(bundle.bundleRoot, MANIFEST_FILENAME)
        val staged = File(bundle.bundleRoot, "$MANIFEST_FILENAME.${UUID.randomUUID()}")

        try {
            staged.writeText(bundle.manifestData())
            if (!staged.renameTo(manifestFile)) {
                throw IOException("Failed to replace ${manifestFile.path}")
            }
        } finally {
            staged.delete()
        }
    }

    /**
     * The assets [bundle] should have but doesn't: for a finished bundle, the ones that failed to
     * download. A bundle with missing assets is worth rebuilding to retry them.
     */
    fun missingAssets(bundle: EditorAssetBundle): List<String> =
        missingAssets(bundle, downloadableAssets(bundle.manifest))

    /**
     * The assets in [manifest] that belong in its bundle.
     */
    private fun downloadableAssets(manifest: LocalEditorAssetManifest): List<String> =
        manifest.assetUrls.filter { isSupportedAsset(it) }

    private fun missingAssets(bundle: EditorAssetBundle, assets: List<String>): List<String> =
        // An asset whose path can't be stored in the bundle can never be downloaded into it
        assets.filter { url -> assetFile(bundle, url)?.exists() == false }

    /**
     * Downloads [assets] concurrently into [into], returning the ones that downloaded.
     *
     * A failed download leaves that asset out rather than failing the bundle: content blockers
     * commonly block analytics scripts, and the WebView requests any asset missing from the
     * bundle from the network. Progress counts the [total] assets, of which the ones not in
     * [assets] are already complete.
     */
    private suspend fun downloadAssets(
        assets: List<String>,
        into: EditorAssetBundle,
        total: Int,
        progress: EditorProgressCallback?
    ): List<String> = coroutineScope {
        var completed = total - assets.size

        assets.map { assetUrl ->
            async {
                val succeeded = try {
                    fetchAsset(assetUrl, into)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to download asset: $assetUrl", e)
                    false
                }
                mutex.withLock {
                    completed++
                    progress?.invoke(EditorProgress(completed = completed, total = total))
                }
                assetUrl.takeIf { succeeded }
            }
        }.awaitAll().filterNotNull()
    }

    /**
     * Downloads a single asset and copies it into the temporary bundle directory.
     */
    private suspend fun fetchAsset(url: String, bundle: EditorAssetBundle): File =
        withContext(Dispatchers.IO) {
            val destinationPath = bundle.assetDataPath(url)
            val destinationParent = destinationPath.parentFile

            // Ensure the destination directory exists
            destinationParent?.mkdirs()

            // Download to destination
            val response = try {
                httpClient.download(url, destinationPath)
            } catch (e: Exception) {
                // The bundle serves any file at this path, so remove a partial download.
                destinationPath.delete()
                throw e
            }
            Log.d(TAG, "Downloaded asset: ${URL(url).path.substringAfterLast('/')}")

            response.file
        }

    /**
     * Copies each of [assets] that [from] has and [into], a bundle being built, lacks. Returns
     * the assets it copied.
     */
    private fun copyAssets(
        from: EditorAssetBundle,
        into: EditorAssetBundle,
        assets: List<String>
    ): Set<String> = assets.filterTo(mutableSetOf()) { url -> copyAsset(url, from, into) }

    /**
     * Copies the asset at [url] from [from] into [into], if [from] has it and [into] doesn't.
     * Returns whether it copied it.
     */
    private fun copyAsset(url: String, from: EditorAssetBundle, into: EditorAssetBundle): Boolean {
        val source = assetFile(from, url)?.takeIf { it.exists() } ?: return false
        val destination = assetFile(into, url)?.takeIf { !it.exists() } ?: return false

        return try {
            destination.parentFile?.mkdirs()
            source.copyTo(destination)
            true
        } catch (e: IOException) {
            // Most likely `cleanup()` removed the source bundle. Remove any partial copy, so the
            // asset reads as missing.
            Log.w(TAG, "Failed to copy asset: $url", e)
            destination.delete()
            false
        }
    }

    /**
     * Copies each of [assets], which failed to download into [into], from the latest bundle on
     * disk that has it under the same URL. Returns the assets it copied.
     *
     * That isn't always the site's latest bundle: a site can go back to an earlier manifest, whose
     * assets only that manifest's bundle has. The URL must appear in the bundle's manifest, not just
     * its path on disk: a bundle stores `plugin.js?ver=1` and `plugin.js?ver=2` at the same path.
     */
    private fun carryForward(assets: List<String>, into: EditorAssetBundle): Set<String> {
        if (assets.isEmpty()) {
            return emptySet()
        }

        val sources = readAssetBundles()
        val carried = mutableSetOf<String>()

        for (url in assets) {
            val source = sources.firstOrNull { bundle ->
                url in bundle.manifest.assetUrls && assetFile(bundle, url)?.exists() == true
            } ?: continue

            carried += copyAssets(from = source, into = into, listOf(url))
        }

        return carried
    }

    /**
     * Whether [draft] and [other], a bundle of the same manifest, have the same assets: each
     * asset is either missing from both or identical in both.
     */
    private fun hasSameAssets(draft: EditorAssetBundle, other: EditorAssetBundle): Boolean =
        downloadableAssets(draft.manifest).all { url ->
            val draftFile = assetFile(draft, url)
            val otherFile = assetFile(other, url)

            when {
                draftFile == null || otherFile == null -> true
                !draftFile.exists() -> !otherFile.exists()
                else -> otherFile.exists() && draftFile.readBytes().contentEquals(otherFile.readBytes())
            }
        }

    /**
     * Where [bundle] stores the asset at [url], or `null` for a path it can't store.
     */
    private fun assetFile(bundle: EditorAssetBundle, url: String): File? =
        try {
            bundle.assetDataPath(url)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Unexpected asset path: $url", e)
            null
        } catch (e: IOException) {
            // A path the file system rejects, such as a name over its length limit
            Log.w(TAG, "Unexpected asset path: $url", e)
            null
        }

    /**
     * Checks if the given URL is eligible to be downloaded into the local bundle.
     *
     * Only HTTP/HTTPS URLs with `.js`, `.css`, or `.js.map` extensions, and with no path segment
     * longer than the file system allows, are supported.
     */
    private fun isSupportedAsset(url: String): Boolean {
        val parsedUrl = try {
            URL(url)
        } catch (e: Exception) {
            Log.w(TAG, "Unexpected asset link: $url")
            return false
        }

        val scheme = parsedUrl.protocol
        if (scheme != "http" && scheme != "https") {
            Log.w(TAG, "Unexpected asset link: $url")
            return false
        }

        val filename = parsedUrl.path.substringAfterLast('/')
        if (!SUPPORTED_EXTENSIONS.any { filename.endsWith(it) }) {
            Log.w(TAG, "Unsupported asset URL: $url")
            return false
        }

        // The file system can't store such a name, so the asset could never be cached and would
        // read as missing forever. The WebView loads it from the network instead.
        if (parsedUrl.path.split('/').any { it.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES }) {
            Log.w(TAG, "Asset path too long to cache: $url")
            return false
        }

        return true
    }

    // MARK: - Helpers

    private fun editorAssetsUrl(configuration: EditorConfiguration): String {
        val namespace = configuration.siteApiNamespace.firstOrNull()

        return configuration.siteApiRoot.appendingRestPath(
            if (namespace != null) {
                "/wpcom/v2/${namespace}editor-assets?exclude=core,gutenberg"
            } else {
                "/wpcom/v2/editor-assets?exclude=core,gutenberg"
            }
        )
    }

    /**
     * Cleans up outdated library entries for this site.
     *
     * This method removes all asset bundles except the latest one, freeing disk space while
     * ensuring the editor can still load quickly with cached assets. It also keeps any bundle
     * handed out since the app launched: an open editor, or dependencies the host is still
     * holding, may be reading it. A cleanup after the next launch removes those.
     */
    fun cleanup(): Unit = synchronized(storageLock) {
        val kept = readAssetBundles().take(1).map { storageKey(it.bundleRoot) }.toSet() + handedOut

        // Bundles are moved into storage whole while holding the lock, so any other directory
        // was left by a move or a delete that was interrupted: a staged `.download` copy, or a
        // bundle missing files that `readAssetBundles()` skips. None is in use, so it goes too.
        val directories = storageRoot.listFiles { file -> file.isDirectory }.orEmpty()
        for (directory in directories.filter { storageKey(it) !in kept }) {
            if (!directory.deleteRecursively()) {
                Log.w(TAG, "Failed to remove asset bundle directory: ${directory.name}")
            }
        }
    }

    /**
     * Erases all library entries for this site.
     *
     * This method removes all asset bundles, requiring assets to be re-downloaded
     * before the editor can be used again. Use sparingly.
     */
    fun purge(): Unit = synchronized(storageLock) {
        if (storageRoot.exists()) {
            storageRoot.deleteRecursively()
            storageRoot.mkdirs()
        }
    }

    /**
     * Records that [bundle] is being handed to a caller, so that `cleanup()` keeps it. Returns
     * `null` if it's no longer on disk.
     */
    fun handOut(bundle: EditorAssetBundle): EditorAssetBundle? = synchronized(storageLock) {
        if (isCompleteBundle(bundle.bundleRoot)) {
            handedOut.add(storageKey(bundle.bundleRoot))
            bundle
        } else {
            null
        }
    }

    // MARK: - File Path Helpers

    /**
     * Puts a finished [bundle] from its temporary directory into storage, so a reader sees either
     * no bundle or the whole of it.
     *
     * The directory is the manifest's checksum, or `<checksum>-<UUID>` if that's taken: a bundle
     * on disk is never overwritten, because an editor may be reading it. The bundle is dated
     * [matchedAt] and marked as handed out in the same step, so `cleanup()` can't remove it first.
     *
     * [replacing] is the manifest's bundle on disk as the build found it, if any. Returns `null`,
     * leaving [bundle] in place, if another library has published a bundle for the manifest since:
     * this build didn't account for it.
     */
    private fun place(
        bundle: EditorAssetBundle,
        matchedAt: Date,
        replacing: EditorAssetBundle?
    ): EditorAssetBundle? = synchronized(storageLock) {
        require(bundle.id.isNotEmpty()) { "Bundle must have a valid ID" }

        val recorded = existingBundle(bundle.id)
        if (recorded != null && storageKey(recorded.bundleRoot) != replacing?.let { storageKey(it.bundleRoot) }) {
            return@synchronized null
        }

        // The new bundle replaces the one on disk, so it must sort ahead of it, even if another
        // library recorded a later match on that one than this build's fetch
        val matchDate = recorded?.let { maxOf(matchedAt, Date(it.lastMatchedDate.time + 1)) } ?: matchedAt
        bundle.copy(lastCheckedDate = matchDate).save()

        storageRoot.mkdirs()

        var destination = File(storageRoot, bundle.id)
        if (destination.exists()) {
            destination = File(storageRoot, "${bundle.id}-${UUID.randomUUID()}")
        }

        // Copied beside its destination, then renamed, so the final step is atomic. Renaming the
        // temporary directory itself would carry over its cache directory's group, so storage
        // stats would count the bundle as cache.
        val staged = File(storageRoot, "${UUID.randomUUID()}.download")
        try {
            bundle.bundleRoot.copyRecursively(staged)
            if (!staged.renameTo(destination)) {
                throw IOException("Failed to move asset bundle ${bundle.id} into storage")
            }
        } finally {
            staged.deleteRecursively()
            bundle.bundleRoot.deleteRecursively()
        }

        handedOut.add(storageKey(destination))
        EditorAssetBundle.fromFile(File(destination, MANIFEST_FILENAME))
    }
}
