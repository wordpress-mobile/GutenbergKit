package com.example.gutenbergkit

import org.json.JSONArray
import org.json.JSONObject
import org.wordpress.gutenberg.GutenbergView
import org.wordpress.gutenberg.MediaType

/**
 * Stands in for a host app's site media library by returning sample media, so
 * blocks' "Media Library" buttons can be tested without a real picker.
 */
object SampleMediaLibrary {
    /**
     * Returns sample media for the request's first allowed type, as the JSON array
     * [GutenbergView.setMediaUploadAttachment] expects: two items when it allows
     * multiple selection, otherwise one.
     */
    fun mediaJson(config: GutenbergView.OpenMediaLibraryConfig): String {
        val samples = samples(config.allowedTypes.firstOrNull() ?: MediaType.ANY)
        val media = if (config.multiple) samples else samples.take(1)
        return JSONArray(media).toString()
    }

    private fun samples(type: MediaType): List<JSONObject> = when (type) {
        MediaType.IMAGE, MediaType.MEDIA -> listOf(
            sample(1, "https://cldup.com/cXyG__fTLN.jpg", "image", caption = "Mountain",
                alt = "A snow-capped mountain top in a cloudy sky with red-leafed trees in the foreground"),
            sample(2, "https://cldup.com/cXyG__fTLN.jpg", "image", caption = "Mountain again"),
        )
        MediaType.VIDEO -> listOf(
            sample(3, "https://i.cloudup.com/YtZFJbuQCE.mov", "video", caption = "Cloudup"),
            sample(4, "https://i.cloudup.com/YtZFJbuQCE.mov", "video", caption = "Cloudup again"),
        )
        MediaType.AUDIO -> listOf(
            sample(5, "https://cldup.com/59IrU0WJtq.mp3", "audio", caption = "Summer presto", title = "Summer presto"),
            sample(6, "https://cldup.com/59IrU0WJtq.mp3", "audio", caption = "Summer presto again",
                title = "Summer presto again"),
        )
        MediaType.ANY, MediaType.OTHER -> listOf(
            sample(7, "https://wordpress.org/latest.zip", "zip", caption = "WordPress latest version",
                title = "WordPress.zip"),
            sample(8, "https://wordpress.org/latest.zip", "zip", caption = "WordPress latest version again",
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
