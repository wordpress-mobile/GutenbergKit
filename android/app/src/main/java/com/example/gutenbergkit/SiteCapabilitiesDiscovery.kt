package com.example.gutenbergkit

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rs.wordpress.api.kotlin.WpApiClient
import rs.wordpress.api.kotlin.WpRequestResult
import uniffi.wp_api.ApiUrlResolver

/**
 * Data class representing the capabilities discovered from a WordPress site.
 */
data class SiteCapabilities(
    val supportsPlugins: Boolean,
    val supportsThemeStyles: Boolean
)

/**
 * Discovers WordPress site capabilities from the routes the site's REST API advertises.
 */
class SiteCapabilitiesDiscovery {

    companion object {
        private const val TAG = "SiteCapabilitiesDiscovery"
    }

    /**
     * Fetches the site's route index through [client] and checks it for the routes the editor uses.
     *
     * The client and [apiUrlResolver] must be the ones the editor's requests go through. A
     * namespaced site's route index lists its routes under the identifier the index was requested
     * with (e.g. `/wpcom/v2/sites/{siteId}/editor-assets`), so the check has to use the same one.
     */
    suspend fun discoverCapabilities(
        client: WpApiClient,
        apiUrlResolver: ApiUrlResolver,
    ): SiteCapabilities = withContext(Dispatchers.IO) {
        try {
            when (val result = client.request { it.apiRoot().get() }) {
                is WpRequestResult.Success -> {
                    val apiDetails = result.response.data
                    val supportsPlugins = apiDetails.hasRouteForEndpoint(
                        apiUrlResolver,
                        "/wpcom/v2",
                        "editor-assets"
                    )
                    val supportsThemeStyles = apiDetails.hasRouteForEndpoint(
                        apiUrlResolver,
                        "/wp-block-editor/v1",
                        "settings"
                    )

                    Log.d(TAG, "Discovered capabilities - Plugins: $supportsPlugins, Theme Styles: $supportsThemeStyles")

                    SiteCapabilities(
                        supportsPlugins = supportsPlugins,
                        supportsThemeStyles = supportsThemeStyles
                    )
                }
                else -> {
                    Log.w(TAG, "Fetching the API root failed: $result")
                    getDefaultCapabilities()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Fetching the API root threw", e)
            getDefaultCapabilities()
        }
    }

    /**
     * Returns default capabilities when discovery fails.
     * Conservative defaults: no plugins, no theme styles.
     */
    fun getDefaultCapabilities(): SiteCapabilities {
        return SiteCapabilities(
            supportsPlugins = false,
            supportsThemeStyles = false
        )
    }
}
