import Foundation

/// Receives what the editor does with the post it's editing: each change to the post,
/// and each request it sends for the post, when it's sent and when it completes.
///
/// Stand-in for the editor protocol until GutenbergKit builds it. Pass one to
/// ``EditorViewController/init(configuration:dependencies:mediaPicker:mediaProcessor:mediaUploader:postActivityDelegate:httpClient:isWarmupMode:)``;
/// the editor then saves the post itself, and reports what it did. The reports never
/// wait for the delegate. Without a delegate, the editor rejects writes to the post,
/// as the host saves it.
@MainActor
public protocol EditorPostActivityDelegate: AnyObject {
    /// The post changed. `post` is the whole post as the editor has it, as a JSON object
    /// in the REST API's edit shape: the saved record with the unsaved edits over it.
    func editor(_ viewController: EditorViewController, didChangePost post: Data)

    /// The editor sent a request for the post.
    func editor(_ viewController: EditorViewController, didSendPostRequest request: EditorPostRequest)

    /// A request the editor reported sending got a response, with any status.
    func editor(_ viewController: EditorViewController, didReceivePostResponse response: EditorPostResponse)

    /// A request the editor reported sending got no response, such as when the device
    /// is offline.
    func editor(_ viewController: EditorViewController, postRequest requestID: String, didFailWithReason reason: String)
}

/// A request the editor sent for its post.
public struct EditorPostRequest: Sendable, Equatable, Decodable {
    /// The editor's ID for the request, unique while the editor is open. Its response
    /// or failure is reported with it.
    public let requestID: String
    public let method: String
    /// The REST API path with its query, such as `/wp/v2/posts/42`.
    public let path: String
    /// The headers the editor set. The site credential isn't among them.
    public let headers: [String: String]
    public let body: String?

    enum CodingKeys: String, CodingKey {
        case requestID = "requestId"
        case method, path, headers, body
    }
}

/// The response to a request the editor sent for its post.
public struct EditorPostResponse: Sendable, Equatable, Decodable {
    public let requestID: String
    public let status: Int
    public let headers: [String: String]
    public let body: String

    enum CodingKeys: String, CodingKey {
        case requestID = "requestId"
        case status, headers, body
    }
}
