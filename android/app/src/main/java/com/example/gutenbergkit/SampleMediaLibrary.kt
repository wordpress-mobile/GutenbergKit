package com.example.gutenbergkit

import org.json.JSONArray
import org.json.JSONObject
import org.wordpress.gutenberg.GutenbergView
import org.wordpress.gutenberg.MediaType

/**
 * Stands in for a host app's site media library by returning sample media, so
 * blocks' "Media Library" buttons can be tested without a real picker.
 *
 * The sample IDs sit far above typical test sites' attachment IDs, so blocks
 * that look up an attachment by ID likely find nothing instead of another
 * file's data. Very large sites can still have attachments with these IDs.
 */
object SampleMediaLibrary {
    /**
     * Returns sample media for the request's first allowed type, as the JSON array
     * [GutenbergView.setMediaUploadAttachment] expects: two items when it allows
     * multiple selection, otherwise one, or null when there's no sample of that type.
     */
    fun mediaJson(config: GutenbergView.OpenMediaLibraryConfig): String? {
        val samples = samples(config.allowedTypes.firstOrNull() ?: MediaType.ANY)
        if (samples.isEmpty()) return null
        val media = if (config.multiple) samples else samples.take(1)
        return JSONArray(media).toString()
    }

    /** Explains what inserting the samples into a post on a site means. */
    fun siteWarning(siteName: String): String =
        "These are sample files hosted elsewhere, not media from $siteName. Saving the post stores " +
            "links to them, and the Featured Image block can't use them."

    private fun samples(type: MediaType): List<JSONObject> = when (type) {
        MediaType.IMAGE, MediaType.MEDIA -> listOf(
            sample(9_000_001, "https://cldup.com/cXyG__fTLN.jpg", "image", caption = "Mountain",
                alt = "A snow-capped mountain top in a cloudy sky with red-leafed trees in the foreground"),
            sample(9_000_002, "https://cldup.com/cXyG__fTLN.jpg", "image", caption = "Mountain again"),
        )
        MediaType.VIDEO -> listOf(
            sample(9_000_003, "https://i.cloudup.com/YtZFJbuQCE.mov", "video", caption = "Cloudup"),
            sample(9_000_004, "https://i.cloudup.com/YtZFJbuQCE.mov", "video", caption = "Cloudup again"),
        )
        MediaType.AUDIO -> listOf(
            sample(9_000_005, "https://cldup.com/59IrU0WJtq.mp3", "audio", caption = "Summer presto",
                title = "Summer presto"),
            sample(9_000_006, "https://cldup.com/59IrU0WJtq.mp3", "audio", caption = "Summer presto again",
                title = "Summer presto again"),
        )
        // The library reports file types it doesn't know, such as subtitles, as `OTHER`, so no sample matches.
        MediaType.OTHER -> emptyList()
        MediaType.ANY -> listOf(
            sample(9_000_007, "https://wordpress.org/latest.zip", "zip", caption = "WordPress latest version",
                title = "WordPress.zip"),
            sample(9_000_008, "https://wordpress.org/latest.zip", "zip", caption = "WordPress latest version again",
                title = "WordPress-copy.zip"),
        )
    }

    private fun sample(
        id: Int,
        url: String,
        type: String,
        caption: String = "",
        title: String = "",
        alt: String = "",
    ) = JSONObject()
        .put("id", id)
        .put("url", url)
        .put("type", type)
        .put("caption", caption)
        .put("title", title)
        .put("alt", alt)
}
