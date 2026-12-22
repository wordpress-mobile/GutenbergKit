package com.example.gutenbergkit

import android.util.Log
import kotlinx.coroutines.CancellationException
import rs.wordpress.api.kotlin.WpApiClient
import rs.wordpress.api.kotlin.WpRequestResult
import uniffi.wp_api.ApiUrlResolver

/**
 * Data class representing the capabilities discovered from a WordPress site. Defaults to none,
 * the conservative answer when discovery fails.
 */
data class SiteCapabilities(
    val supportsPlugins: Boolean = false,
    val supportsThemeStyles: Boolean = false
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
    ): SiteCapabilities = try {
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
                SiteCapabilities()
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Fetching the API root threw", e)
        SiteCapabilities()
    }
}
