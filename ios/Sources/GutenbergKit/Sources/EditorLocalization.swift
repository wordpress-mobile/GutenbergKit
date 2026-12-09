import Foundation
import OSLog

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
    /// keys the host does not translate; the editor renders its own string for
    /// those and reports the gap. See ``reportsMissingTranslations``.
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
    /// when the editor adds a string: the new key renders untranslated instead
    /// of breaking the build. `@unknown default` rather than a plain `default`
    /// so a host that covers every case today still compiles without a
    /// "default will never be executed" warning.
    ///
    /// Main-actor isolated because it holds a non-`Sendable` closure. Hosts
    /// assign it during editor setup, which already runs on the main actor.
    @MainActor
    public static var localize: (EditorLocalizableString) -> String? = { key in
        defaultString(for: key)
    }

    /// Whether falling back to a default string is reported to the system log.
    ///
    /// Enabled by default so a host that misses a translation finds out without
    /// having to opt in. Set to `false` in apps that render the editor's own
    /// strings deliberately, where every fallback is expected and the reports
    /// are noise.
    ///
    /// Set this once during app setup, before presenting an editor. It is
    /// deliberately unsynchronized, so toggling it while an editor is on screen
    /// may cost a stray report or drop one.
    public nonisolated(unsafe) static var reportsMissingTranslations = true

    /// Keys already reported, so each is logged once. Guarded rather than
    /// `nonisolated(unsafe)` because `Set` is not safe to mutate concurrently.
    private static let reportedKeys = OSAllocatedUnfairLock<Set<String>>(
        initialState: []
    )

    /// The editor's strings, translated by `bundle` when it carries them and
    /// otherwise in English.
    ///
    /// Looked up in the host app's bundle by default, the way Android library
    /// resources are overridden by the app's own: a host that extracts these
    /// calls into its strings files translates the editor without assigning
    /// ``localize``. Each call stays a literal `NSLocalizedString` so `genstrings`
    /// can extract it.
    ///
    /// - Parameter bundle: Where to look for translations. Changing the default
    ///   to `.module` would make the editor use translations it ships itself.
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
            if count == 1 {
                NSLocalizedString(
                    "editor.media.someSelectedFailedToLoad.singular",
                    bundle: bundle,
                    value: "1 item could not be loaded and was skipped. It may not be fully downloaded to this device.",
                    comment: "Error message when one of several media items picked in the block inserter cannot be loaded, e.g. an iCloud photo"
                )
            } else {
                String(
                    format: NSLocalizedString(
                        "editor.media.someSelectedFailedToLoad.plural",
                        bundle: bundle,
                        value: "%1$d items could not be loaded and were skipped. They may not be fully downloaded to this device.",
                        comment: "Error message when some of the media items picked in the block inserter cannot be loaded, e.g. iCloud photos. %1$d is a placeholder for the number of items."
                    ),
                    count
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
            if count == 1 {
                NSLocalizedString(
                    "editor.patterns.count.singular",
                    bundle: bundle,
                    value: "1 pattern",
                    comment: "Singular label displaying the number of patterns in a category"
                )
            } else {
                String(
                    format: NSLocalizedString(
                        "editor.patterns.count.plural",
                        bundle: bundle,
                        value: "%1$d patterns",
                        comment: "Plural label displaying the number of patterns in a category. %1$d is a placeholder for the number of patterns."
                    ),
                    count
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
        }
    }

    /// Reports a missing translation the first time each key falls back.
    ///
    /// Every call site sits inside a SwiftUI `body`, which re-evaluates on each
    /// render pass, so logging unconditionally would write an entry per row per
    /// frame while a list scrolls. Reporting once per key tells the integrator
    /// the same thing without the volume.
    private static func reportMissingTranslation(
        for key: EditorLocalizableString
    ) {
        guard reportsMissingTranslations else { return }

        // Associated values distinguish cases that share a translation:
        // `patternsCount(3)` and `patternsCount(7)` are one missing string.
        let name = String(String(describing: key).prefix { $0 != "(" })

        guard reportedKeys.withLock({ $0.insert(name).inserted }) else { return }

        // Logged through `OSLog` rather than `EditorLogger`, which reaches only
        // hosts that install a logger and raise the log level. This message is
        // for whoever integrates the library, and the hosts most likely to miss
        // a translation are the ones least likely to have configured logging.
        //
        // Logged at `notice` rather than `debug` so it persists to the log
        // store. `debug` is held in an in-memory buffer that requires enabling
        // debug logging for the subsystem to read, which defeats the point of
        // reporting something the host is unaware of.
        Logger.localization.notice(
            "Missing host translation for \(name, privacy: .public), using the editor default."
        )
    }

    /// Convenience subscript for accessing localized strings.
    ///
    /// Falls back to the editor's own string when the host declines a key, and
    /// reports the gap.
    @MainActor
    public static subscript(key: EditorLocalizableString) -> String {
        if let translation = localize(key) {
            return translation
        }

        // Only a host returning `nil` reaches here. The default closure answers
        // every key, so reads before a host installs one are not reported.
        reportMissingTranslation(for: key)

        return defaultString(for: key)
    }

    /// Clears the record of which keys have already been reported so tests do
    /// not leak state into each other.
    static func resetMissingTranslationReportingForTesting() {
        reportsMissingTranslations = true
        reportedKeys.withLock { $0.removeAll() }
    }
}
