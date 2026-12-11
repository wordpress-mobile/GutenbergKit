import Foundation

/// Configuration object passed to the editor's JavaScript as a global variable.
///
/// This struct is serialized to JSON and injected into the WebView as `window.GBKit`,
/// providing the JavaScript code with all the information it needs to initialize
/// the editor and communicate with the WordPress REST API.
public struct GBKitGlobal: Sendable, Codable {

    /// The post data passed to the editor.
    public struct Post: Sendable, Codable {
        /// The post ID, or -1 for new posts.
        let id: Int

        /// The post type (e.g., "post", "page").
        let type: String

        /// The REST API base path for this post type (e.g., "posts", "pages", "products").
        let restBase: String

        /// The REST API namespace for this post type (e.g., "wp/v2").
        let restNamespace: String

        /// The post status (e.g., "draft", "publish", "pending").
        let status: String

        /// The post title.
        let title: String

        /// The post content (Gutenberg block markup).
        let content: String
    }

    /// The site's base URL, or `nil` if offline mode is enabled.
    let siteURL: URL?

    /// The WordPress REST API root URL, or `nil` if offline mode is enabled.
    let siteApiRoot: URL?

    /// Namespace segments to insert into API request paths.
    ///
    /// Used primarily for WordPress.com sites where API requests need a site identifier.
    /// The first namespace is inserted after the first two path segments for eligible requests.
    ///
    /// For example, with `["sites/123"]`, a request to `/wp/v2/posts` becomes `/wp/v2/sites/123/posts`.
    ///
    /// All namespaces are used to detect whether a path already contains a namespace (to avoid
    /// double-insertion), but only the first one is used for insertion.
    let siteApiNamespace: [String]

    /// API paths that should not have the namespace inserted.
    ///
    /// Paths starting with any of these prefixes will bypass the namespace insertion middleware.
    let namespaceExcludedPaths: [String]

    /// The site credential, for the page to send with its own requests.
    ///
    /// `nil` while ``restRelay`` is set, which adds it natively, and in offline mode.
    let authHeader: String?

    /// Domains that `authHeader` may be sent to, besides the site and its API.
    let authHeaderDomains: [String]

    /// Whether to apply theme styles to the editor.
    let themeStyles: Bool

    /// Whether to load plugin assets.
    let plugins: Bool

    /// Whether to use the native block inserter instead of the web-based one.
    let enableNativeBlockInserter: Bool

    /// Whether to hide the post title field in the editor.
    let hideTitle: Bool

    /// The locale identifier for translations (e.g., `fr`).
    let locale: String

    /// The web editor's own strings, translated by the host, keyed as the web
    /// editor reads them. Gutenberg's strings come from the bundles the editor
    /// ships instead.
    let hostTranslations: [String: String]

    /// The post being edited.
    let post: Post

    /// The logging level for JavaScript console output.
    let logLevel: String

    /// Whether to log network requests in the JavaScript console.
    let enableNetworkLogging: Bool

    /// The URL scheme the editor's page sends media uploads to native code over, or
    /// `nil` when native code can't take them and the page sends them itself, through
    /// the REST relay.
    let nativeUploadScheme: String?

    /// The token the page sends with each request to ``nativeUploadScheme``. The same
    /// name Android uses for its loopback upload server's token.
    let nativeUploadToken: String?

    /// Where the page sends its requests to other origins for native code to relay, or
    /// `nil` when they go straight from the page.
    let restRelay: RestRelayLocation?

    /// Where the native REST relay is.
    struct RestRelayLocation: Codable, Sendable {
        /// The URL the page sends each request to, with that request's URL in the
        /// `url` query parameter.
        let endpoint: String

        /// Whether native code reports each relayed request to the host itself. The
        /// page then leaves those requests out of its own network log, which would
        /// otherwise record each of them twice.
        let reportsRequests: Bool

        /// The token the page sends with each relayed request.
        let token: String?
    }

    let editorSettings: JSON?

    let preloadData: JSON?

    /// Pre-fetched editor assets (scripts, styles, allowed block types) for plugin loading.
    let editorAssets: JSON?

    /// Creates a global configuration from an editor configuration and dependencies.
    ///
    /// - Parameters:
    ///   - configuration: The editor configuration.
    ///   - dependencies: The pre-fetched editor dependencies (unused but reserved for future use).
    ///   - nativeUploadScheme: The scheme native media uploads use, or nil when the
    ///     editor can't upload natively.
    ///   - restRelayEndpoint: The URL the page relays its requests to other origins
    ///     through, or nil when it sends them itself. When set, the page gets no
    ///     `authHeader`. Ignored in offline mode, where there is no site to relay for.
    ///   - restRelayReportsRequests: Whether native code reports each relayed
    ///     request to the host's ``EditorHTTPClientDelegate``.
    ///   - schemeCallerToken: The token the page sends to the upload scheme and the
    ///     REST relay, given to the page with each of them.
    ///   - hostTranslations: The web editor's own strings, translated by the host.
    public init(
        configuration: EditorConfiguration,
        dependencies: EditorDependencies,
        nativeUploadScheme: String? = nil,
        restRelayEndpoint: String? = nil,
        restRelayReportsRequests: Bool = false,
        schemeCallerToken: String? = nil,
        hostTranslations: [String: String] = [:]
    ) throws {
        self.siteURL = configuration.isOfflineModeEnabled ? nil : configuration.siteURL
        self.siteApiRoot = configuration.isOfflineModeEnabled ? nil : configuration.siteApiRoot
        self.siteApiNamespace = configuration.siteApiNamespace
        self.namespaceExcludedPaths = configuration.namespaceExcludedPaths
        self.authHeader = configuration.isOfflineModeEnabled || restRelayEndpoint != nil ? nil : configuration.authHeader
        self.authHeaderDomains = configuration.authHeaderDomains
        self.themeStyles = configuration.shouldUseThemeStyles
        self.plugins = configuration.shouldUsePlugins
        self.enableNativeBlockInserter = configuration.isNativeInserterEnabled
        self.hideTitle = configuration.shouldHideTitle
        self.locale = configuration.locale
        self.hostTranslations = hostTranslations
        self.post = Post(
            id: configuration.postID ?? -1,
            type: configuration.postType.postType,
            restBase: configuration.postType.restBase,
            restNamespace: configuration.postType.restNamespace,
            status: configuration.postStatus,
            title: configuration.escapedTitle,
            content: configuration.escapedContent
        )
        self.logLevel = configuration.logLevel.rawValue
        self.enableNetworkLogging = configuration.enableNetworkLogging
        self.nativeUploadScheme = nativeUploadScheme
        self.nativeUploadToken = nativeUploadScheme == nil ? nil : schemeCallerToken
        self.restRelay = configuration.isOfflineModeEnabled ? nil : restRelayEndpoint.map {
            RestRelayLocation(endpoint: $0, reportsRequests: restRelayReportsRequests, token: schemeCallerToken)
        }
        self.editorSettings = dependencies.editorSettings.jsonValue
        self.preloadData = try dependencies.preloadList?.build()
        self.editorAssets = Self.buildEditorAssets(from: dependencies.assetBundle)
    }

    private static func buildEditorAssets(from bundle: EditorAssetBundle) -> JSON? {
        guard let representation = try? bundle.getEditorRepresentation() as EditorAssetBundle.EditorRepresentation else {
            return nil
        }
        return .object([
            "scripts": .string(representation.scripts),
            "styles": .string(representation.styles),
            "allowed_block_types": .array(representation.allowedBlockTypes.map { .string($0) })
        ])
    }

    /// Serializes the configuration to a JSON string for injection into JavaScript.
    ///
    /// - Returns: A JSON string representation of this object.
    /// - Throws: An encoding error if serialization fails.
    public func toString() throws -> String {
        let data = try JSONEncoder().encode(self)
        return String(decoding: data, as: UTF8.self)
    }
}
