import Foundation
import GutenbergKit

/// Stands in for a host app's site media library by returning sample media, so
/// blocks' "Media Library" buttons can be tested without a real picker.
///
/// The sample IDs sit far above typical test sites' attachment IDs, so blocks
/// that look up an attachment by ID likely find nothing instead of another
/// file's data. Very large sites can still have attachments with these IDs.
enum SampleMediaLibrary {
    /// Returns sample media for the request's first allowed type: two items when
    /// it allows multiple selection, otherwise one, or none when there's no
    /// sample of that type.
    static func media(for config: OpenMediaLibraryAction) -> [MediaInfo] {
        let samples = samples(for: config.allowedTypes?.first ?? .any)
        return config.multiple ? samples : Array(samples.prefix(1))
    }

    /// Encodes the media as the JSON array `EditorViewController.setMediaUploadAttachment` expects.
    static func json(for media: [MediaInfo]) -> String? {
        guard let data = try? JSONEncoder().encode(media) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    /// Explains what inserting the samples into a post on a site means.
    static func siteWarning(siteName: String) -> String {
        "These are sample files hosted elsewhere, not media from \(siteName). Saving the post stores links to them, and the Featured Image block can't use them."
    }

    private static func samples(for type: OpenMediaLibraryAction.MediaType) -> [MediaInfo] {
        switch type {
        case .image:
            return [
                MediaInfo(id: 9_000_001, url: "https://cldup.com/cXyG__fTLN.jpg", type: "image", caption: "Mountain", alt: "A snow-capped mountain top in a cloudy sky with red-leafed trees in the foreground"),
                MediaInfo(id: 9_000_002, url: "https://cldup.com/cXyG__fTLN.jpg", type: "image", caption: "Mountain again"),
            ]
        case .video:
            return [
                MediaInfo(id: 9_000_003, url: "https://i.cloudup.com/YtZFJbuQCE.mov", type: "video", caption: "Cloudup"),
                MediaInfo(id: 9_000_004, url: "https://i.cloudup.com/YtZFJbuQCE.mov", type: "video", caption: "Cloudup again"),
            ]
        case .audio:
            return [
                MediaInfo(id: 9_000_005, url: "https://cldup.com/59IrU0WJtq.mp3", type: "audio", caption: "Summer presto", title: "Summer presto"),
                MediaInfo(id: 9_000_006, url: "https://cldup.com/59IrU0WJtq.mp3", type: "audio", caption: "Summer presto again", title: "Summer presto again"),
            ]
        case .other:
            // `other` can stand for a specific file type, such as subtitles, that no sample matches.
            return []
        case .any:
            return [
                MediaInfo(id: 9_000_007, url: "https://wordpress.org/latest.zip", type: "zip", caption: "WordPress latest version", title: "WordPress.zip"),
                MediaInfo(id: 9_000_008, url: "https://wordpress.org/latest.zip", type: "zip", caption: "WordPress latest version again", title: "WordPress-copy.zip"),
            ]
        }
    }
}
