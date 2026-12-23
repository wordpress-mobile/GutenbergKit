package com.example.gutenbergkit

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.wordpress.gutenberg.model.EditorCachePolicy
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.model.EditorDependencies
import org.wordpress.gutenberg.model.PostTypeDetails
import org.wordpress.gutenberg.services.EditorService
import rs.wordpress.api.kotlin.WpApiClient
import rs.wordpress.api.kotlin.WpRequestResult
import uniffi.wp_api.ApiUrlResolver
import uniffi.wp_api.PostType as WpPostType

data class SitePreparationUiState(
    val enableNativeInserter: Boolean = true,
    val enableInserterMediaStrip: Boolean = false,
    val enableNativeMediaUpload: Boolean = true,
    /** Applied only when the site supports theme styles, per [EditorConfiguration.themeStyles]. */
    val enableThemeStyles: Boolean = true,
    /** Applied only when the site supports block assets, per [EditorConfiguration.plugins]. */
    val enableThirdPartyBlocks: Boolean = true,
    val enableNetworkLogging: Boolean = false,
    /** All viewable post types fetched from the site, or empty while loading. */
    val postTypes: List<PostTypeOption> = emptyList(),
    /** The post type currently selected in the picker. Null until [postTypes] loads. */
    val selectedPostType: PostTypeOption? = null,
    val cacheBundleCount: Int? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    val editorConfiguration: EditorConfiguration? = null,
    val editorDependencies: EditorDependencies? = null,
    val loadingProgress: Float? = null
)

/** A post type offered in the picker, with the names shown for it. */
data class PostTypeOption(val details: PostTypeDetails, val label: String, val pluralLabel: String) {
    companion object {
        /** Falls back to the slug and REST base when the site's labels are missing or blank. */
        fun from(details: PostTypeDetails, label: String? = null, pluralLabel: String? = null) = PostTypeOption(
            details = details,
            label = label?.ifBlank { null } ?: details.postType.replaceFirstChar { it.uppercase() },
            pluralLabel = pluralLabel?.ifBlank { null } ?: details.restBase.replaceFirstChar { it.uppercase() }
        )
    }
}

class SitePreparationViewModel(
    application: Application,
    private val configurationItem: ConfigurationItem
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(SitePreparationUiState())
    val uiState: StateFlow<SitePreparationUiState> = _uiState.asStateFlow()

    private val siteCapabilitiesDiscovery = SiteCapabilitiesDiscovery()

    fun startLoading() {
        viewModelScope.launch {
            try {
                val configuration = when (configurationItem) {
                    is ConfigurationItem.BundledEditor -> createBundledConfiguration()
                    is ConfigurationItem.LocalWordPress -> {
                        val credentials = LocalWordPressCredentials.load()
                            ?: throw IllegalStateException(
                                "Local WordPress not configured.\n\nRun 'make wp-env-start' from the project root, then rebuild the app."
                            )
                        try {
                            loadConfiguration(
                                ConfigurationItem.ConfiguredEditor
                                    .fromAccount(credentials.toAccount())
                                    .copy(name = "Local WordPress")
                            )
                        } catch (e: java.net.ConnectException) {
                            throw IllegalStateException(
                                "Could not connect to Local WordPress at ${credentials.siteUrl}.\n\nThe wp-env server may not be running. Start it with 'make wp-env-start'."
                            )
                        }
                    }
                    is ConfigurationItem.ConfiguredEditor -> loadConfiguration(configurationItem)
                }
                _uiState.update { it.copy(editorConfiguration = configuration) }
                countAssetBundles(createEditorService(configuration))
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: "Unknown error") }
            }
        }
    }

    fun setEnableNativeInserter(enabled: Boolean) {
        _uiState.update { it.copy(enableNativeInserter = enabled) }
    }

    fun setEnableInserterMediaStrip(enabled: Boolean) {
        _uiState.update { it.copy(enableInserterMediaStrip = enabled) }
    }

    fun setEnableNativeMediaUpload(enabled: Boolean) {
        _uiState.update { it.copy(enableNativeMediaUpload = enabled) }
    }

    fun setEnableThemeStyles(enabled: Boolean) {
        // Discard dependencies prepared under the previous setting.
        _uiState.update { it.copy(enableThemeStyles = enabled, editorDependencies = null) }
    }

    fun setEnableThirdPartyBlocks(enabled: Boolean) {
        // Discard dependencies prepared under the previous setting.
        _uiState.update { it.copy(enableThirdPartyBlocks = enabled, editorDependencies = null) }
    }

    fun setEnableNetworkLogging(enabled: Boolean) {
        _uiState.update { it.copy(enableNetworkLogging = enabled) }
    }

    fun setPostType(postType: PostTypeOption) {
        // Discard dependencies prepared for the previous post type.
        _uiState.update { it.copy(selectedPostType = postType, editorDependencies = null) }
    }

    /**
     * Constructs the [EditorService] off the main thread. The constructor
     * touches `context.filesDir` / `context.cacheDir`, allocates a
     * synchronous SSL context, and reads the asset bundles directory.
     */
    private suspend fun createEditorService(
        configuration: EditorConfiguration,
        cachePolicy: EditorCachePolicy = EditorCachePolicy.Always
    ): EditorService = withContext(Dispatchers.IO) {
        EditorService.create(
            context = getApplication(),
            configuration = configuration,
            cachePolicy = cachePolicy,
            coroutineScope = viewModelScope
        )
    }

    fun prepareEditor() {
        val configuration = buildConfiguration() ?: return
        viewModelScope.launch {
            val cacheIntervalSeconds = 86_400L // Cache for one day
            val editorService = createEditorService(
                configuration,
                EditorCachePolicy.MaxAge(cacheIntervalSeconds)
            )
            prepareEditor(editorService)
        }
    }

    fun prepareEditorFromScratch() {
        val configuration = buildConfiguration() ?: return
        viewModelScope.launch {
            val editorService = createEditorService(configuration, EditorCachePolicy.Ignore)
            prepareEditor(editorService)
        }
    }

    private fun prepareEditor(editorService: EditorService) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }

            try {
                // prepare() runs its periodic cleanup, which reads the disk, on
                // the caller's thread.
                val dependencies = withContext(Dispatchers.IO) {
                    editorService.prepare { progress ->
                        _uiState.update { it.copy(loadingProgress = progress.fractionCompleted.toFloat()) }
                    }
                }

                _uiState.update {
                    it.copy(
                        editorDependencies = dependencies,
                        isLoading = false,
                        loadingProgress = null
                    )
                }

                countAssetBundles(editorService)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        error = e.message ?: "Unknown error",
                        isLoading = false,
                        loadingProgress = null
                    )
                }
            }
        }
    }

    fun resetEditorCaches() {
        val configuration = _uiState.value.editorConfiguration ?: return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }

            try {
                _uiState.update { it.copy(editorDependencies = null) }

                val editorService = createEditorService(configuration)
                withContext(Dispatchers.IO) { editorService.purge() }

                countAssetBundles(editorService)

                _uiState.update { it.copy(isLoading = false) }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        error = e.message ?: "Unknown error",
                        isLoading = false
                    )
                }
            }
        }
    }

    private fun countAssetBundles(editorService: EditorService) {
        viewModelScope.launch {
            try {
                val count = withContext(Dispatchers.IO) { editorService.fetchAssetBundleCount() }

                _uiState.update { it.copy(cacheBundleCount = count) }
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: "Unknown error") }
            }
        }
    }

    private fun createBundledConfiguration(): EditorConfiguration {
        // Bundled offline editor: only the standard `post` type is meaningful.
        val post = PostTypeOption.from(PostTypeDetails.post)
        _uiState.update {
            it.copy(
                postTypes = listOf(post),
                selectedPostType = post
            )
        }
        return EditorConfiguration.builder(
            siteURL = "https://example.com",
            siteApiRoot = "https://example.com",
            postType = PostTypeDetails.post
        )
            .setPlugins(false)
            .setSiteApiNamespace(arrayOf())
            .setNamespaceExcludedPaths(arrayOf())
            .setAuthHeader("")
            .setCookies(emptyMap())
            .setEnableOfflineMode(true)
            .setLocale(DemoAppLocale.current(getApplication()))
            .build()
    }

    private suspend fun loadConfiguration(config: ConfigurationItem.ConfiguredEditor): EditorConfiguration {
        val siteApi = createSiteApi(config)
        val capabilities = siteApi?.let {
            siteCapabilitiesDiscovery.discoverCapabilities(it.client, it.apiUrlResolver)
        } ?: SiteCapabilities()

        // For WP.com sites, the stored siteApiRoot is namespace-specific
        // (e.g. https://public-api.wordpress.com/wp/v2/sites/1562023).
        // The editor needs the base REST API root and a siteApiNamespace
        // so the JS middleware can insert the site ID into request paths.
        val wpComSiteId = extractWpComSiteId(config.siteApiRoot)
        val siteApiRoot = if (wpComSiteId != null) {
            "https://public-api.wordpress.com/"
        } else {
            config.siteApiRoot
        }
        val siteApiNamespace = if (wpComSiteId != null) {
            arrayOf("sites/$wpComSiteId/")
        } else {
            arrayOf()
        }
        // A WordPress.com token is good across WordPress.com, which serves a site's assets from
        // wp.com and its files from files.wordpress.com. An application password is good for
        // the one site.
        val authHeaderDomains = if (wpComSiteId != null) {
            setOf("*.wp.com", "*.files.wordpress.com")
        } else {
            emptySet()
        }

        // Fetch the site's post types. Default the picker to `post` when it's
        // available (the typical case); otherwise pick the first type in the
        // list. Falls back to `PostTypeDetails.post` if the call fails so the
        // editor can still launch with a sensible default.
        val postTypes = siteApi?.let { loadPostTypes(it.client) } ?: listOf(PostTypeOption.from(PostTypeDetails.post))
        val defaultPostType = postTypes.firstOrNull { it.details.postType == "post" } ?: postTypes.first()
        _uiState.update {
            it.copy(
                postTypes = postTypes,
                selectedPostType = defaultPostType
            )
        }

        return EditorConfiguration.builder(
            siteURL = config.siteUrl,
            siteApiRoot = siteApiRoot,
            postType = defaultPostType.details
        )
            .setPlugins(capabilities.supportsPlugins)
            .setThemeStyles(capabilities.supportsThemeStyles)
            .setSiteApiNamespace(siteApiNamespace)
            .setNamespaceExcludedPaths(
                arrayOf(
                    "/wpcom/v2/following/recommendations",
                    "/wpcom/v2/following/mine"
                )
            )
            .setAuthHeader(config.authHeader)
            .setAuthHeaderDomains(authHeaderDomains)
            .setTitle("")
            .setContent("")
            .setHideTitle(false)
            .setCookies(emptyMap())
            .setEnableNetworkLogging(true)
            .setEnableAssetCaching(capabilities.supportsPlugins)
            .setLocale(DemoAppLocale.current(getApplication()))
            .build()
    }

    /**
     * Builds the API client for the site's account, along with its resolver, which route checks
     * need too. Returns `null` if the account can't be found.
     */
    private suspend fun createSiteApi(config: ConfigurationItem.ConfiguredEditor): SiteApi? {
        val app = getApplication<GutenbergKitApplication>()
        val account = app.findAccount(config.accountId) ?: return null
        val apiUrlResolver = app.createApiUrlResolver(account)
        return SiteApi(app.createApiClient(account, apiUrlResolver), apiUrlResolver)
    }

    private class SiteApi(val client: WpApiClient, val apiUrlResolver: ApiUrlResolver)

    /**
     * Fetches the site's post types from the WordPress REST API and returns the
     * subset relevant to the editor picker, each with its singular and plural labels.
     *
     * Mirrors the iOS [SitePreparationView.loadPostTypes] filter:
     * - always include the standard `post` and `page` types
     * - include custom types only when they are `viewable` and have UI visibility
     * - exclude all internal types (`Attachment`, `WpBlock`, etc.)
     *
     * Returns `null` if the post types could not be fetched (e.g. a network
     * error). Callers fall back to a sensible default.
     */
    private suspend fun loadPostTypes(client: WpApiClient): List<PostTypeOption>? {
        val result = client.request { builder ->
            builder.postTypes().listWithEditContext()
        }
        if (result !is WpRequestResult.Success) return null

        return result.response.data.postTypes
            .filter { (type, details) ->
                when (type) {
                    is WpPostType.Post, is WpPostType.Page -> true
                    is WpPostType.Custom -> details.viewable && details.visibility.showUi
                    else -> false
                }
            }
            .map { (_, details) ->
                PostTypeOption.from(
                    details = PostTypeDetails(
                        postType = details.slug,
                        restBase = details.restBase,
                        restNamespace = details.restNamespace
                    ),
                    label = details.labels.singularName,
                    pluralLabel = details.labels.name
                )
            }
            .sortedWith(
                compareBy<PostTypeOption, String>(String.CASE_INSENSITIVE_ORDER) { it.label }
                    .thenBy { it.details.postType }
            )
    }

    /**
     * Extracts the WP.com site ID from a namespace-specific API root URL.
     * Returns null if the URL is not a WP.com API root.
     *
     * Example: "https://public-api.wordpress.com/wp/v2/sites/1562023" -> "1562023"
     */
    private fun extractWpComSiteId(siteApiRoot: String): String? {
        val regex = Regex("""public-api\.wordpress\.com/.+/sites/(\d+)""")
        return regex.find(siteApiRoot)?.groupValues?.get(1)
    }

    fun buildConfiguration(): EditorConfiguration? {
        val baseConfig = _uiState.value.editorConfiguration ?: return null
        val selectedPostType = _uiState.value.selectedPostType ?: return null

        return baseConfig.toBuilder()
            .setEnableNetworkLogging(_uiState.value.enableNetworkLogging)
            .setEnableNativeBlockInserter(_uiState.value.enableNativeInserter)
            .setEnableInserterMediaStrip(_uiState.value.enableInserterMediaStrip)
            .setThemeStyles(baseConfig.themeStyles && _uiState.value.enableThemeStyles)
            .setPlugins(baseConfig.plugins && _uiState.value.enableThirdPartyBlocks)
            .setPostType(selectedPostType.details)
            .build()
    }
}

class SitePreparationViewModelFactory(
    private val application: Application,
    private val configurationItem: ConfigurationItem
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(SitePreparationViewModel::class.java)) {
            return SitePreparationViewModel(application, configurationItem) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
