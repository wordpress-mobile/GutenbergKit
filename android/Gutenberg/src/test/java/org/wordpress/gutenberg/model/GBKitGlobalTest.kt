package org.wordpress.gutenberg.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.wordpress.gutenberg.model.http.EditorHTTPHeaders
import org.wordpress.gutenberg.model.http.EditorURLResponse

class GBKitGlobalTest {

    companion object {
        private const val TEST_SITE_URL = "https://example.com"
        private const val TEST_API_ROOT = "https://example.com/wp-json"
    }

    // MARK: - Test Helpers

    private fun makeDependencies(): EditorDependencies {
        return EditorDependencies(
            editorSettings = EditorSettings.undefined,
            assetBundle = EditorAssetBundle.empty,
            preloadList = makePreloadList()
        )
    }

    private fun makePreloadList(): EditorPreloadList {
        return EditorPreloadList(
            postType = PostTypeDetails.post,
            postTypeData = EditorURLResponse(data = "{}", responseHeaders = EditorHTTPHeaders()),
            postTypesData = EditorURLResponse(data = "{}", responseHeaders = EditorHTTPHeaders()),
            activeThemeData = EditorURLResponse(data = "{}", responseHeaders = EditorHTTPHeaders()),
            settingsOptionsData = EditorURLResponse(data = "{}", responseHeaders = EditorHTTPHeaders())
        )
    }

    @Suppress("LongParameterList")
    private fun makeConfiguration(
        postId: UInt? = null,
        title: String? = null,
        content: String? = null,
        siteURL: String = TEST_SITE_URL,
        postType: PostTypeDetails = PostTypeDetails.post,
        postStatus: String = "draft",
        shouldUsePlugins: Boolean = true,
        shouldUseThemeStyles: Boolean = true,
        hideTitle: Boolean = false,
        locale: String? = "en",
        authHeader: String = "Bearer test-token",
        siteApiNamespace: Array<String> = arrayOf(),
        namespaceExcludedPaths: Array<String> = arrayOf(),
        enableNetworkLogging: Boolean = false,
        enableNativeBlockInserter: Boolean = false
    ): EditorConfiguration {
        return EditorConfiguration.builder(siteURL, TEST_API_ROOT, postType)
            .setPostId(postId)
            .setTitle(title ?: "")
            .setContent(content ?: "")
            .setPostStatus(postStatus)
            .setPlugins(shouldUsePlugins)
            .setThemeStyles(shouldUseThemeStyles)
            .setHideTitle(hideTitle)
            .setLocaleTag(locale)
            .setAuthHeader(authHeader)
            .setSiteApiNamespace(siteApiNamespace)
            .setNamespaceExcludedPaths(namespaceExcludedPaths)
            .setEnableNetworkLogging(enableNetworkLogging)
            .setEnableNativeBlockInserter(enableNativeBlockInserter)
            .build()
    }

    // MARK: - Initialization

    @Test
    fun `initializes with configuration and dependencies`() {
        val configuration = makeConfiguration()
        val dependencies = makeDependencies()
        val global = GBKitGlobal.fromConfiguration(configuration, dependencies)
        assertEquals(TEST_SITE_URL, global.siteURL)
    }

    // MARK: - Property Mapping

    @Test
    fun `maps siteURL from configuration`() {
        val siteURL = "https://my-wordpress-site.com"
        val configuration = makeConfiguration(siteURL = siteURL)
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals(siteURL, global.siteURL)
    }

    @Test
    fun `maps siteApiRoot from configuration`() {
        val configuration = makeConfiguration()
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals(TEST_API_ROOT, global.siteApiRoot)
    }

    @Test
    fun `maps themeStyles from configuration`() {
        val withThemeStyles = makeConfiguration(shouldUseThemeStyles = true)
        val withoutThemeStyles = makeConfiguration(shouldUseThemeStyles = false)

        val globalWith = GBKitGlobal.fromConfiguration(withThemeStyles, makeDependencies())
        val globalWithout = GBKitGlobal.fromConfiguration(withoutThemeStyles, makeDependencies())

        assertTrue(globalWith.themeStyles)
        assertFalse(globalWithout.themeStyles)
    }

    @Test
    fun `maps plugins from configuration`() {
        val withPlugins = makeConfiguration(shouldUsePlugins = true)
        val withoutPlugins = makeConfiguration(shouldUsePlugins = false)

        val globalWith = GBKitGlobal.fromConfiguration(withPlugins, makeDependencies())
        val globalWithout = GBKitGlobal.fromConfiguration(withoutPlugins, makeDependencies())

        assertTrue(globalWith.plugins)
        assertFalse(globalWithout.plugins)
    }

    @Test
    fun `maps enableNativeBlockInserter from configuration`() {
        val withFlag = makeConfiguration(enableNativeBlockInserter = true)
        val withoutFlag = makeConfiguration(enableNativeBlockInserter = false)

        val globalWith = GBKitGlobal.fromConfiguration(withFlag, makeDependencies())
        val globalWithout = GBKitGlobal.fromConfiguration(withoutFlag, makeDependencies())

        assertTrue(globalWith.enableNativeBlockInserter)
        assertFalse(globalWithout.enableNativeBlockInserter)
    }

    @Test
    fun `maps hideTitle from configuration`() {
        val withHideTitle = makeConfiguration(hideTitle = true)
        val withoutHideTitle = makeConfiguration(hideTitle = false)

        val globalWith = GBKitGlobal.fromConfiguration(withHideTitle, makeDependencies())
        val globalWithout = GBKitGlobal.fromConfiguration(withoutHideTitle, makeDependencies())

        assertTrue(globalWith.hideTitle)
        assertFalse(globalWithout.hideTitle)
    }

    @Test
    fun `maps enableNetworkLogging from configuration`() {
        val withLogging = makeConfiguration(enableNetworkLogging = true)
        val withoutLogging = makeConfiguration(enableNetworkLogging = false)

        val globalWith = GBKitGlobal.fromConfiguration(withLogging, makeDependencies())
        val globalWithout = GBKitGlobal.fromConfiguration(withoutLogging, makeDependencies())

        assertTrue(globalWith.enableNetworkLogging)
        assertFalse(globalWithout.enableNetworkLogging)
    }

    @Test
    fun `maps locale from configuration`() {
        val configuration = makeConfiguration(locale = "fr_FR")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("fr_FR", global.locale)
    }

    @Test
    fun `defaults locale to en when configuration locale is null`() {
        val configuration = makeConfiguration(locale = null)
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("en", global.locale)
    }

    @Test
    fun `maps authHeader from configuration`() {
        val configuration = makeConfiguration(authHeader = "Bearer my-token")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("Bearer my-token", global.authHeader)
    }

    @Test
    fun `maps authHeaderDomains from configuration, for the editor's own requests`() {
        val configuration = makeConfiguration().toBuilder()
            .setAuthHeaderDomains(setOf("*.wp.com", "*.files.wordpress.com"))
            .build()

        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        assertEquals(listOf("*.wp.com", "*.files.wordpress.com"), global.authHeaderDomains)
        assertTrue(global.toJsonString().contains(""""authHeaderDomains":["*.wp.com","*.files.wordpress.com"]"""))
    }

    @Test
    fun `gives the page the host's translations of its strings`() {
        val global = GBKitGlobal.fromConfiguration(
            makeConfiguration(),
            makeDependencies(),
            hostTranslations = mapOf("offlineIndicator" to "Offline arbeiten")
        )

        assertTrue(global.toJsonString().contains(""""hostTranslations":{"offlineIndicator":"Offline arbeiten"}"""))
    }

    @Test
    fun `maps postStatus from configuration`() {
        val configuration = makeConfiguration(postStatus = "publish")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("publish", global.post.status)
    }

    @Test
    fun `maps siteApiNamespace from configuration`() {
        val configuration = makeConfiguration(siteApiNamespace = arrayOf("sites/123", "wp/v2"))
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals(listOf("sites/123", "wp/v2"), global.siteApiNamespace)
    }

    @Test
    fun `maps namespaceExcludedPaths from configuration`() {
        val configuration = makeConfiguration(namespaceExcludedPaths = arrayOf("/oembed", "/batch"))
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals(listOf("/oembed", "/batch"), global.namespaceExcludedPaths)
    }

    @Test
    fun `maps postID to post id`() {
        val withPostID = makeConfiguration(postId = 42u)
        val withoutPostID = makeConfiguration(postId = null)

        val globalWith = GBKitGlobal.fromConfiguration(withPostID, makeDependencies())
        val globalWithout = GBKitGlobal.fromConfiguration(withoutPostID, makeDependencies())

        assertEquals(42, globalWith.post.id)
        assertEquals(-1, globalWithout.post.id)
    }

    @Test
    fun `populates restBase and restNamespace for post type`() {
        val configuration = makeConfiguration(postType = PostTypeDetails.post)
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("posts", global.post.restBase)
        assertEquals("wp/v2", global.post.restNamespace)
    }

    @Test
    fun `populates restBase for page post type`() {
        val configuration = makeConfiguration(postType = PostTypeDetails.page)
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("pages", global.post.restBase)
        assertEquals("wp/v2", global.post.restNamespace)
    }

    @Test
    fun `forwards custom PostTypeDetails restBase into the payload`() {
        val configuration = makeConfiguration(
            postType = PostTypeDetails(postType = "product", restBase = "products")
        )
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("products", global.post.restBase)
    }

    @Test
    fun `maps zero postID to negative one`() {
        val configuration = makeConfiguration(postId = 0u)
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals(-1, global.post.id)
    }

    @Test
    fun `maps negative postID converted to UInt to negative one`() {
        val configuration = makeConfiguration(postId = (-5L).toUInt())
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals(-1, global.post.id)
    }

    @Test
    fun `maps title with percent encoding`() {
        val configuration = makeConfiguration(title = "Hello World")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertEquals("Hello%20World", global.post.title)
    }

    @Test
    fun `maps content with percent encoding`() {
        val configuration = makeConfiguration(
            content = "<!-- wp:paragraph --><p>Test</p><!-- /wp:paragraph -->"
        )
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())
        assertTrue(global.post.content.contains("%"))
        assertFalse(global.post.content.contains("<"))
    }

    // MARK: - toJsonString()

    @Test
    fun `toJsonString produces valid JSON`() {
        val configuration = makeConfiguration()
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()
        val decoded = Json.parseToJsonElement(jsonString)

        assertTrue(decoded.toString().isNotEmpty())
    }

    @Test
    fun `toJsonString includes all required fields`() {
        val configuration = makeConfiguration(postId = 123u, title = "Test", content = "Content")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()

        assertTrue(jsonString.contains("siteURL"))
        assertTrue(jsonString.contains("siteApiRoot"))
        assertTrue(jsonString.contains("themeStyles"))
        assertTrue(jsonString.contains("plugins"))
        assertTrue(jsonString.contains("post"))
        assertTrue(jsonString.contains("locale"))
        assertTrue(jsonString.contains("logLevel"))
    }

    @Test
    fun `toJsonString round-trips through serialization`() {
        val configuration = makeConfiguration(
            postId = 99u,
            title = "Round Trip",
            content = "Test content",
            hideTitle = true,
            enableNetworkLogging = true,
            enableNativeBlockInserter = true
        )
        val original = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = original.toJsonString()
        val decoded = Json.decodeFromString<GBKitGlobal>(jsonString)

        assertEquals(original.siteURL, decoded.siteURL)
        assertEquals(original.post.id, decoded.post.id)
        assertEquals(original.post.title, decoded.post.title)
        assertEquals(original.themeStyles, decoded.themeStyles)
        assertEquals(original.plugins, decoded.plugins)
        assertEquals(original.hideTitle, decoded.hideTitle)
        assertEquals(original.enableNetworkLogging, decoded.enableNetworkLogging)
        assertEquals(original.enableNativeBlockInserter, decoded.enableNativeBlockInserter)
    }

    // MARK: - Special Characters

    @Test
    fun `handles unicode in title`() {
        val configuration = makeConfiguration(title = "日本語タイトル")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()
        assertTrue(jsonString.isNotEmpty())

        val decoded = Json.decodeFromString<GBKitGlobal>(jsonString)
        assertEquals(global.post.title, decoded.post.title)
    }

    @Test
    fun `handles emoji in content`() {
        val configuration = makeConfiguration(content = "Hello 👋 World 🌍")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()
        assertTrue(jsonString.isNotEmpty())

        val decoded = Json.decodeFromString<GBKitGlobal>(jsonString)
        assertEquals(global.post.content, decoded.post.content)
    }

    @Test
    fun `handles special HTML characters in content`() {
        val configuration = makeConfiguration(content = "<script>alert('xss')</script>")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()
        // Should be percent-encoded, not raw HTML
        assertFalse(jsonString.contains("<script>"))
    }

    // MARK: - Edge Cases

    @Test
    fun `handles empty title and content`() {
        val configuration = makeConfiguration(title = "", content = "")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()
        assertTrue(jsonString.isNotEmpty())

        val decoded = Json.decodeFromString<GBKitGlobal>(jsonString)
        assertEquals("", decoded.post.title)
        assertEquals("", decoded.post.content)
    }

    @Test
    fun `handles very long content`() {
        val longContent = "Lorem ipsum dolor sit amet. ".repeat(1000)
        val configuration = makeConfiguration(content = longContent)
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()
        assertTrue(jsonString.isNotEmpty())

        val decoded = Json.decodeFromString<GBKitGlobal>(jsonString)
        assertTrue(decoded.post.content.isNotEmpty())
    }

    @Test
    fun `produces valid JavaScript object`() {
        val configuration = makeConfiguration(title = "Test", content = "Hello")
        val global = GBKitGlobal.fromConfiguration(configuration, makeDependencies())

        val jsonString = global.toJsonString()
        // Verify it can be parsed as JSON (which is valid JS)
        val parsed = Json.parseToJsonElement(jsonString)
        assertTrue(parsed.toString().isNotEmpty())
    }
}
