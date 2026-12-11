import Foundation

/// Enum representing all localizable strings in the editor.
public enum EditorLocalizableString {
    // MARK: - Block Inserter
    case showMore
    case showLess
    case search
    case insertBlock

    // MARK: - Media
    case failedToInsertMedia
    case someMediaFailedToInsert
    case failedToLoadSelectedMedia
    case someSelectedMediaFailedToLoad(Int)
    case failedToProcessCapturedMedia

    // MARK: - Common
    case ok

    // MARK: - Patterns
    case patterns
    case noPatternsFound
    case insertPattern
    case patternsCategoryUncategorized
    case patternsCategoryAll
    case patternsCount(Int)

    // MARK: - Editor Loading
    case loadingEditor
    case editorError

    // MARK: - Editor Crash

    case editorCrashedTitle

    /// Deliberately makes no claim about whether the user's work was saved.
    /// Whether anything was persisted depends entirely on the host: some mirror
    /// the editor's content continuously, others read it only when the user
    /// saves, and the editor cannot tell which. A host that does mirror content
    /// should override this key to reassure the user; the default cannot.
    case editorCrashedDescription

    case editorCrashedReload

    // MARK: - Web Editor

    // Rendered by the web editor, which receives them through `GBKitGlobal`.
    case offlineIndicator
    case offlineAnnouncement
    case loadErrorTitle
    case loadErrorMessage
    case loadErrorDetails
    case pluginsLoadFailed
    case videoPressSettingsUnsupported
}

/// Provides localized strings for the editor.
///
/// Usage:
/// ```swift
/// let text = EditorLocalization[.showMore]
/// ```
public final class EditorLocalization {
    /// Translates the editor's strings.
    ///
    /// By default, strings are looked up in the host app's bundle under keys such
    /// as `editor.blockInserter.showMore`, falling back to English. A host that
    /// extracts the editor's `NSLocalizedString` calls into its own strings files
    /// translates the editor without assigning this.
    ///
    /// Assign it only to translate through another mechanism. Return `nil` for
    /// keys the host does not translate; those fall back to the default lookup.
    ///
    /// ```swift
    /// EditorLocalization.localize = { key in
    ///     switch key {
    ///     case .showMore: hostTranslations.showMore
    ///     // ...keys the host translates.
    ///     @unknown default: nil
    ///     }
    /// }
    /// ```
    ///
    /// Declining rather than switching exhaustively keeps the host compiling
    /// when the editor adds a string: the new key falls back to the default
    /// lookup instead of breaking the build. `@unknown default` rather than a plain `default`
    /// so a host that covers every case today still compiles without a
    /// "default will never be executed" warning.
    ///
    /// Main-actor isolated because it holds a non-`Sendable` closure. Hosts
    /// assign it during editor setup, which already runs on the main actor.
    @MainActor
    public static var localize: (EditorLocalizableString) -> String? = { key in
        defaultString(for: key)
    }

    /// Has no effect. A key ``localize`` declines now falls back to the host
    /// app's bundle, which may translate it, so declining no longer means the
    /// translation is missing.
    @available(*, deprecated, message: "Missing translations are no longer reported.")
    public nonisolated(unsafe) static var reportsMissingTranslations = true

    /// The editor's strings, translated by `bundle` when it carries them and
    /// otherwise in English.
    ///
    /// Each call stays a literal `NSLocalizedString` so `genstrings` can extract it.
    static func defaultString(
        for key: EditorLocalizableString,
        in bundle: Bundle = .main
    ) -> String {
        switch key {
        case .showMore:
            NSLocalizedString(
                "editor.blockInserter.showMore",
                bundle: bundle,
                value: "Show More",
                comment: "Button title to expand and show more blocks"
            )
        case .showLess:
            NSLocalizedString(
                "editor.blockInserter.showLess",
                bundle: bundle,
                value: "Show Less",
                comment: "Button title to collapse and show fewer blocks"
            )
        case .search:
            NSLocalizedString(
                "editor.blockInserter.search",
                bundle: bundle,
                value: "Search",
                comment: "Placeholder text for block search field"
            )
        case .insertBlock:
            NSLocalizedString(
                "editor.blockInserter.insertBlock",
                bundle: bundle,
                value: "Insert Block",
                comment: "Context menu action to insert a block"
            )
        case .failedToInsertMedia:
            NSLocalizedString(
                "editor.media.failedToInsert",
                bundle: bundle,
                value: "Failed to insert media",
                comment: "Error message when media insertion fails"
            )
        case .someMediaFailedToInsert:
            NSLocalizedString(
                "editor.media.someFailedToInsert",
                bundle: bundle,
                value: "Some media could not be inserted",
                comment: "Error message when some, but not all, of the media picked in the block inserter fails to insert"
            )
        case .failedToLoadSelectedMedia:
            NSLocalizedString(
                "editor.media.failedToLoadSelected",
                bundle: bundle,
                value: "The selected media could not be loaded. It may not be fully downloaded to this device.",
                comment: "Error message when media picked in the block inserter cannot be loaded, e.g. an iCloud photo"
            )
        case .someSelectedMediaFailedToLoad(let count):
            // Two forms can't express languages with more plural rules; see
            // https://github.com/wordpress-mobile/GutenbergKit/issues/984.
            if count == 1 {
                NSLocalizedString(
                    "editor.media.someSelectedFailedToLoad.singular",
                    bundle: bundle,
                    value: "1 item could not be loaded and was skipped. It may not be fully downloaded to this device.",
                    comment: "Error message when one of several media items picked in the block inserter cannot be loaded, e.g. an iCloud photo"
                )
            } else {
                formatCount(
                    NSLocalizedString(
                        "editor.media.someSelectedFailedToLoad.plural",
                        bundle: bundle,
                        value: "%1$d items could not be loaded and were skipped. They may not be fully downloaded to this device.",
                        comment: "Error message when some of the media items picked in the block inserter cannot be loaded, e.g. iCloud photos. %1$d is a placeholder for the number of items."
                    ),
                    fallback: "%1$d items could not be loaded and were skipped. They may not be fully downloaded to this device.",
                    count: count
                )
            }
        case .failedToProcessCapturedMedia:
            NSLocalizedString(
                "editor.media.failedToProcessCaptured",
                bundle: bundle,
                value: "The captured media could not be processed.",
                comment: "Error message when a photo or video taken with the camera from the block inserter cannot be processed"
            )
        case .ok:
            NSLocalizedString(
                "editor.common.ok",
                bundle: bundle,
                value: "OK",
                comment: "Button title to dismiss an alert in the editor"
            )
        case .patterns:
            NSLocalizedString(
                "editor.patterns.title",
                bundle: bundle,
                value: "Patterns",
                comment: "Navigation title for patterns view"
            )
        case .noPatternsFound:
            NSLocalizedString(
                "editor.patterns.noPatternsFound",
                bundle: bundle,
                value: "No Patterns Found",
                comment: "Title shown when no patterns match the search"
            )
        case .insertPattern:
            NSLocalizedString(
                "editor.patterns.insertPattern",
                bundle: bundle,
                value: "Insert Pattern",
                comment: "Context menu action to insert a pattern"
            )
        case .patternsCategoryUncategorized:
            NSLocalizedString(
                "editor.patterns.uncategorized",
                bundle: bundle,
                value: "Uncategorized",
                comment: "Category name for patterns without a category"
            )
        case .patternsCategoryAll:
            NSLocalizedString(
                "editor.patterns.all",
                bundle: bundle,
                value: "All",
                comment: "Category name for section showing all patterns"
            )
        case .patternsCount(let count):
            // Two forms can't express languages with more plural rules; see
            // https://github.com/wordpress-mobile/GutenbergKit/issues/984.
            if count == 1 {
                NSLocalizedString(
                    "editor.patterns.count.singular",
                    bundle: bundle,
                    value: "1 pattern",
                    comment: "Singular label displaying the number of patterns in a category"
                )
            } else {
                formatCount(
                    NSLocalizedString(
                        "editor.patterns.count.plural",
                        bundle: bundle,
                        value: "%1$d patterns",
                        comment: "Plural label displaying the number of patterns in a category. %1$d is a placeholder for the number of patterns."
                    ),
                    fallback: "%1$d patterns",
                    count: count
                )
            }
        case .loadingEditor:
            NSLocalizedString(
                "editor.loading.title",
                bundle: bundle,
                value: "Loading Editor",
                comment: "Text shown while the editor is loading"
            )
        case .editorError:
            NSLocalizedString(
                "editor.error.title",
                bundle: bundle,
                value: "Editor Error",
                comment: "Title shown when the editor encounters an error"
            )
        case .editorCrashedTitle:
            NSLocalizedString(
                "editor.crashed.title",
                bundle: bundle,
                value: "The editor stopped working",
                comment: "Title shown over the editor after it crashes"
            )
        case .editorCrashedDescription:
            NSLocalizedString(
                "editor.crashed.description",
                bundle: bundle,
                value: "Reload the editor to continue editing.",
                comment: "Message shown over the editor after it crashes, above a button to reload it"
            )
        case .editorCrashedReload:
            NSLocalizedString(
                "editor.crashed.reload",
                bundle: bundle,
                value: "Reload Editor",
                comment: "Button title to reload the editor after it crashes"
            )
        case .offlineIndicator:
            NSLocalizedString(
                "editor.web.offlineIndicator",
                bundle: bundle,
                value: "Working Offline",
                comment: "Banner shown above the editor while the device is offline"
            )
        case .offlineAnnouncement:
            NSLocalizedString(
                "editor.web.offlineAnnouncement",
                bundle: bundle,
                value: "Network connection lost, working offline",
                comment: "Screen reader announcement when the device goes offline and editing continues"
            )
        case .loadErrorTitle:
            NSLocalizedString(
                "editor.web.loadErrorTitle",
                bundle: bundle,
                value: "Editor load error",
                comment: "Heading shown in place of the editor when it fails to load"
            )
        case .loadErrorMessage:
            NSLocalizedString(
                "editor.web.loadErrorMessage",
                bundle: bundle,
                value: "Sorry, loading the editor failed. Please try again.",
                comment: "Message shown in place of the editor when it fails to load"
            )
        case .loadErrorDetails:
            NSLocalizedString(
                "editor.web.loadErrorDetails",
                bundle: bundle,
                value: "Tap to view error details",
                comment: "Label of a disclosure that reveals technical details after the editor fails to load"
            )
        case .pluginsLoadFailed:
            NSLocalizedString(
                "editor.web.pluginsLoadFailed",
                bundle: bundle,
                value: "Loading plugins failed, using default editor configuration.",
                comment: "Notice shown when the site's editor plugins fail to load and the editor continues without them"
            )
        case .videoPressSettingsUnsupported:
            NSLocalizedString(
                "editor.web.videoPressSettingsUnsupported",
                bundle: bundle,
                value: "Editing VideoPress settings is not yet supported in the app. To make changes, edit the post on the web.",
                comment: "Notice shown in a VideoPress block's settings, which the app cannot edit"
            )
        }
    }

    /// Formats `count` into a translated format, or into the English `fallback`
    /// when the translation has a placeholder that doesn't read one integer.
    ///
    /// Translations come from the host's strings files, and `String(format:)`
    /// crashes when a placeholder such as `%@` reads the integer as an object.
    private static func formatCount(_ format: String, fallback: String, count: Int) -> String {
        String(format: readsOneInteger(format) ? format : fallback, count)
    }

    /// Whether every placeholder in `format` reads the same single integer
    /// argument. Allows only the forms translators use for counts, rather than
    /// parsing the full format grammar.
    private static func readsOneInteger(_ format: String) -> Bool {
        var positional = 0
        var unpositioned = 0
        var rest = format[...]
        while let percent = rest.firstIndex(of: "%") {
            rest = rest[rest.index(after: percent)...]
            if rest.hasPrefix("%") {
                rest = rest.dropFirst()
            } else if let specifier = ["1$ld", "1$d"].first(where: { rest.hasPrefix($0) }) {
                positional += 1
                rest = rest.dropFirst(specifier.count)
            } else if let specifier = ["ld", "d"].first(where: { rest.hasPrefix($0) }) {
                unpositioned += 1
                rest = rest.dropFirst(specifier.count)
            } else {
                return false
            }
        }
        // A second unpositioned placeholder reads a missing argument, and mixing
        // the two styles is undefined.
        return unpositioned == 0 || (unpositioned == 1 && positional == 0)
    }

    /// The strings the web editor renders, keyed as it reads them from
    /// `GBKitGlobal.hostTranslations`.
    ///
    /// Translated like every other string, so a host's ``localize`` override
    /// and its strings files both apply to the web editor too. Like the other
    /// native strings, they follow the app's language rather than
    /// `EditorConfiguration.locale`, which selects Gutenberg's translations.
    @MainActor
    static func webStrings() -> [String: String] {
        [
            "offlineIndicator": self[.offlineIndicator],
            "offlineAnnouncement": self[.offlineAnnouncement],
            "loadErrorTitle": self[.loadErrorTitle],
            "loadErrorMessage": self[.loadErrorMessage],
            "loadErrorDetails": self[.loadErrorDetails],
            "pluginsLoadFailed": self[.pluginsLoadFailed],
            "videoPressSettingsUnsupported": self[.videoPressSettingsUnsupported],
        ]
    }

    /// Convenience subscript for accessing localized strings.
    ///
    /// Falls back to the default lookup when the host declines a key.
    @MainActor
    public static subscript(key: EditorLocalizableString) -> String {
        localize(key) ?? defaultString(for: key)
    }
}
