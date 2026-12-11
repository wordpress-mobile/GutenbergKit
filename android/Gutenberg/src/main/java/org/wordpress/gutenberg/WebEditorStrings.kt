package org.wordpress.gutenberg

import android.content.Context

/**
 * The strings the web editor renders, keyed as it reads them from
 * [org.wordpress.gutenberg.model.GBKitGlobal.hostTranslations].
 *
 * Declared as resources like the rest of the library's strings, so host apps
 * that merge those into their own translate the web editor too. Like the other
 * native strings, they follow the app's language rather than
 * [org.wordpress.gutenberg.model.EditorConfiguration.locale], which selects
 * Gutenberg's translations.
 */
internal object WebEditorStrings {
    private val resources = mapOf(
        "offlineIndicator" to R.string.gbk_web_offline_indicator,
        "offlineAnnouncement" to R.string.gbk_web_offline_announcement,
        "loadErrorTitle" to R.string.gbk_web_load_error_title,
        "loadErrorMessage" to R.string.gbk_web_load_error_message,
        "loadErrorDetails" to R.string.gbk_web_load_error_details,
        "pluginsLoadFailed" to R.string.gbk_web_plugins_load_failed,
        "videoPressSettingsUnsupported" to R.string.gbk_web_video_press_settings_unsupported,
    )

    /** Resolves every string in the locale of [context]. */
    fun resolve(context: Context): Map<String, String> =
        resources.mapValues { (_, id) -> context.getString(id) }
}
