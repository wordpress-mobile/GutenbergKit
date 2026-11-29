import CryptoKit
import Foundation
import GutenbergKit
import OSLog
import WordPressAPI
import WordPressApiCache

/// Opens a site's posts in wordpress-rs editor sessions, which record what the editor does:
/// each change to the post as a version of its working copy on the device, and each request the
/// editor sends for the post in the session's request log.
///
/// Only posts of the `post` type go through it: `PostEditorService` handles `/wp/v2/posts`.
final class PostEditing: Sendable {
    let service: PostEditorService

    /// The databases for the site at `siteURL`, kept in Application Support, so working copies
    /// and editor sessions outlive the app.
    init(client: WordPressAPI, siteURL: URL) throws {
        let directory = URL.applicationSupportDirectory
            .appending(path: "wordpress-rs", directoryHint: .isDirectory)
            .appending(path: siteURL.host(percentEncoded: false) ?? "site", directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)

        let cache = try WordPressApiCache(path: directory.appending(path: "cache.sqlite").path)
        _ = try cache.performMigrations()
        let store = try WpLocalContentStore(path: directory.appending(path: "local-content.sqlite").path)
        _ = try store.performMigrations()

        let localContent = LocalContentService(store: store, client: Self.sessionClient)
        // Every session an earlier run left open stopped unexpectedly. The demo only logs them.
        for session in try localContent.recordAbandonedSessions() {
            Logger(subsystem: "GutenbergKitDemo", category: "PostEditing")
                .info("Found an abandoned editing session \(session.id) of working copy \(session.workingCopyId)")
        }

        self.service = PostEditorService(
            wpService: try client.createService(cache: cache),
            localContent: localContent,
            site: SiteIdentity(url: try ParsedUrl.parse(input: siteURL.absoluteString), wordpressComSiteId: nil)
        )
    }

    /// The name the demo's sessions are recorded under.
    static let sessionClient = "gutenbergkit-demo"

    /// The editor the demo's sessions are recorded as.
    static let editor = EditorName.gutenbergKit

    /// Who the editor makes its requests as, without the credential: a SHA-256 hash of the
    /// authentication header the editor is configured with.
    static func editorIdentity(authHeader: String?) -> String? {
        guard let authHeader, !authHeader.isEmpty else { return nil }
        return SHA256.hash(data: Data(authHeader.utf8))
            .map { String(format: "%02x", $0) }
            .joined()
    }
}

/// Passes what the editor reports about its post to the post's editor session, in the order the
/// editor reports it.
@MainActor
final class SessionReporter: EditorPostActivityDelegate {
    private let session: PostEditorSession
    /// The reports not recorded yet, recorded one after another so a response is never recorded
    /// before its request.
    private var queue: Task<Void, Never>?

    init(session: PostEditorSession) {
        self.session = session
    }

    func editor(_ viewController: EditorViewController, didChangePost post: Data) {
        record("change") { try await $0.recordChange(post: post) }
    }

    func editor(_ viewController: EditorViewController, didSendPostRequest request: EditorPostRequest) {
        let report = SessionRequest(
            requestId: request.requestID,
            method: request.method,
            path: request.path,
            headers: request.headers,
            body: request.body.map { Data($0.utf8) }
        )
        record("request") { try await $0.recordRequestSent(request: report) }
    }

    func editor(_ viewController: EditorViewController, didReceivePostResponse response: EditorPostResponse) {
        let report = SessionResponse(
            statusCode: UInt32(response.status),
            headers: response.headers,
            body: Data(response.body.utf8)
        )
        record("response") { try await $0.recordRequestResponse(requestId: response.requestID, response: report) }
    }

    func editor(_ viewController: EditorViewController, postRequest requestID: String, didFailWithReason reason: String) {
        record("failure") { try await $0.recordRequestFailure(requestId: requestID, reason: reason) }
    }

    private func record(_ report: String, _ operation: @escaping @Sendable (PostEditorSession) async throws -> Void) {
        let previous = queue
        let session = session
        queue = Task {
            await previous?.value
            do {
                try await operation(session)
            } catch {
                Logger(subsystem: "GutenbergKitDemo", category: "PostEditing")
                    .error("Recording the editor's \(report) failed: \(String(describing: error))")
            }
        }
    }
}
