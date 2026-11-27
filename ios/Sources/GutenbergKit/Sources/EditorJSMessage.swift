#if canImport(UIKit)
import WebKit

/// A type that represents JavaScript messages send from and to the web view.
@MainActor
struct EditorJSMessage {
    let type: MessageType
    let body: Any?

    init?(message: WKScriptMessage) {
        guard let object = message.body as? [String: Any],
              let type = (object["message"] as? String).flatMap(MessageType.init) else {
            return nil
        }
        self.type = type
        self.body = object["body"]
    }

    func decode<T: Decodable>(_ type: T.Type) throws -> T {
        // `JSONSerialization` raises an uncatchable exception for a body it can't encode
        // (e.g. `null`, a number, or a `Date`), so reject those as a thrown error instead.
        guard let body, JSONSerialization.isValidJSONObject(body) else {
            throw URLError(.unknown)
        }
        let data = try JSONSerialization.data(withJSONObject: body, options: [])
        return try JSONDecoder().decode(T.self, from: data)
    }

    enum MessageType: String {
        /// The editor was mounted (initial useEffect was called).
        case onEditorLoaded
        /// The editor content changed.
        case onEditorContentChanged
        /// The editor history (undo, redo) changed.
        case onEditorHistoryChanged
        /// The post's save availability changed.
        case onEditorSaveAvailabilityChanged
        /// The editor featured image changed.
        case onEditorFeaturedImageChanged
        /// The editor logged an exception.
        case onEditorExceptionLogged
        /// The editor crashed and its JS bridge methods are gone.
        case onEditorUnavailable
        /// The user tapped the inserter button.
        case showBlockInserter
        /// User requested the Media Library.
        case openMediaLibrary
        /// The user triggered an autocompleter.
        case onAutocompleterTriggered
        /// A modal dialog has opened.
        case onModalDialogOpened
        /// A modal dialog has closed.
        case onModalDialogClosed
        /// The app is emitting logging data
        case log
        /// A network request was made
        case onNetworkRequest
        /// The post changed, with the whole post. Only with a post activity delegate.
        case onPostChanged
        /// The editor sent a request for the post.
        case onPostRequestSent
        /// A request for the post got a response.
        case onPostRequestCompleted
        /// A request for the post got no response.
        case onPostRequestFailed
    }

    struct PostRequestFailedBody: Decodable {
        let requestId: String
        let reason: String
    }

    struct DidUpdateBlocksBody: Decodable {
        let isEmpty: Bool
    }

    struct DidUpdateEditorHistoryBody: Decodable {
        let hasUndo: Bool
        let hasRedo: Bool
    }

    struct DidUpdateFeaturedImageBody: Decodable {
        let mediaID: Int
    }

    struct AutocompleterTriggeredBody: Decodable {
        let type: String
    }

    struct ModalDialogBody: Decodable {
        let dialogType: String
    }

    struct ShowBlockInserterBody: Decodable {
        let sections: [BlockInserterSection]
        let patterns: [Pattern]
        let patternCategories: [PatternCategory]
        let sourceRect: SourceRect?

        struct SourceRect: Decodable {
            let x: CGFloat
            let y: CGFloat
            let width: CGFloat
            let height: CGFloat
        }

        private enum CodingKeys: String, CodingKey {
            case sections
            case patterns
            case patternCategories
            case sourceRect
        }

        init(from decoder: Decoder) throws {
            let container = try decoder.container(keyedBy: CodingKeys.self)

            self.sections = try container.decode([BlockInserterSection].self, forKey: .sections)
            self.patterns = try container.decodeSafely([Pattern].self, forKey: .patterns)
            self.patternCategories = try container.decodeSafely([PatternCategory].self, forKey: .patternCategories)
            self.sourceRect = try container.decodeIfPresent(SourceRect.self, forKey: .sourceRect)
        }
    }

    struct LogMessage: Decodable {
        let message: String
        let level: EditorLogLevel
    }
}
#endif
