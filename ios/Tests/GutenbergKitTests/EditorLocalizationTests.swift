import Foundation
import Testing
@testable import GutenbergKit

/// `EditorLocalization.localize` is process-global, so these tests cannot
/// safely interleave.
@MainActor
@Suite(.serialized)
struct EditorLocalizationTests {

    /// Restores the global localization state around each test.
    private func withLocalization(_ body: () throws -> Void) rethrows {
        let previousLocalize = EditorLocalization.localize
        defer { EditorLocalization.localize = previousLocalize }

        try body()
    }

    /// The only default that is computed rather than a literal. The rest are
    /// covered by the exhaustive switch in `defaultString(for:)`, which fails to
    /// compile if a case has no string.
    @Test
    func defaultsPluralizePatternCounts() {
        withLocalization {
            #expect(EditorLocalization[.patternsCount(1)] == "1 pattern")
            #expect(EditorLocalization[.patternsCount(3)] == "3 patterns")
        }
    }

    @Test
    func defaultsPluralizeSkippedMediaCounts() {
        withLocalization {
            #expect(EditorLocalization[.someSelectedMediaFailedToLoad(1)].hasPrefix("1 item "))
            #expect(EditorLocalization[.someSelectedMediaFailedToLoad(3)].hasPrefix("3 items "))
        }
    }

    /// Hosts translate the editor by carrying its keys in their own strings
    /// files, so the defaults must read a bundle's translations when present.
    @Test
    func defaultsUseABundlesTranslations() throws {
        try withStringsBundle([
            "editor.blockInserter.showMore": "Mehr anzeigen",
            "editor.patterns.count.plural": "%1$d Vorlagen",
        ]) { bundle in
            #expect(EditorLocalization.defaultString(for: .showMore, in: bundle) == "Mehr anzeigen")
            #expect(EditorLocalization.defaultString(for: .patternsCount(3), in: bundle) == "3 Vorlagen")
            // Keys the bundle lacks still render in English.
            #expect(EditorLocalization.defaultString(for: .showLess, in: bundle) == "Show Less")
        }
    }

    @Test
    func subscriptUsesTheDefaultsWithoutAHostOverride() {
        withLocalization {
            #expect(EditorLocalization[.showMore] == "Show More")
        }
    }

    @Test
    func hostTranslationsTakePrecedence() {
        withLocalization {
            EditorLocalization.localize = { key in
                switch key {
                case .showMore: "Mostrar más"
                default: nil
                }
            }

            #expect(EditorLocalization[.showMore] == "Mostrar más")
        }
    }

    @Test
    func declinedKeysFallBackToTheDefaults() {
        withLocalization {
            EditorLocalization.localize = { key in
                switch key {
                case .showMore: "Mostrar más"
                default: nil
                }
            }

            #expect(EditorLocalization[.search] == "Search")
        }
    }

    /// Creates a bundle on disk whose only localization carries `strings`, and
    /// removes it once `body` returns.
    ///
    /// Each call uses a new path, because `Bundle` caches instances and their
    /// strings tables by path.
    private func withStringsBundle(
        _ strings: [String: String],
        _ body: (Bundle) throws -> Void
    ) throws {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("EditorLocalizationTests-\(UUID().uuidString).bundle")
        let localization = directory.appendingPathComponent("en.lproj")
        try FileManager.default.createDirectory(at: localization, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }

        let contents = strings
            .map { "\"\($0.key)\" = \"\($0.value)\";" }
            .joined(separator: "\n")
        try contents.write(
            to: localization.appendingPathComponent("Localizable.strings"),
            atomically: true,
            encoding: .utf8
        )

        let bundle = try #require(Bundle(url: directory))
        try body(bundle)
    }
}
