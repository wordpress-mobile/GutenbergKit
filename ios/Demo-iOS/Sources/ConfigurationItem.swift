import Foundation
import GutenbergKit
import WordPressAPI

/// Represents a configuration item for the editor
enum ConfigurationItem: Identifiable, Equatable, Hashable {
    case bundledEditor
    case localWordPress
    case account(Account)

    var id: String {
        switch self {
        case .bundledEditor:
            return "bundled"
        case .localWordPress:
            return "local-wordpress"
        case .account(let account):
            return "\(account.id())"
        }
    }

    var displayName: String {
        switch self {
        case .bundledEditor:
            return "Standalone Editor"
        case .localWordPress:
            return "Local WordPress"
        case .account(let account):
            return account.displayName
        }
    }
}

struct RunnableEditor: Equatable, Hashable {
    let configuration: EditorConfiguration
    let dependencies: EditorDependencies?
    let apiClient: WordPressAPI?
    var enableNativeMediaUpload: Bool = true
    /// The wordpress-rs editor session the post is open in, which records what the editor does.
    let postEditorSession: PostEditorSession?

    init(
        configuration: EditorConfiguration,
        dependencies: EditorDependencies?,
        apiClient: WordPressAPI? = nil,
        enableNativeMediaUpload: Bool = true,
        postEditorSession: PostEditorSession? = nil
    ) {
        self.configuration = configuration
        self.dependencies = dependencies
        self.apiClient = apiClient
        self.enableNativeMediaUpload = enableNativeMediaUpload
        self.postEditorSession = postEditorSession
    }

    // `apiClient` and `postEditorSession` are intentionally excluded from `==` and `hash(into:)`:
    // `WordPressAPI` is not `Hashable`/`Equatable` (it owns native Rust state),
    // and two editors with the same configuration but different client
    // instances should be treated as equal for navigation/identity purposes.
    static func == (lhs: RunnableEditor, rhs: RunnableEditor) -> Bool {
        lhs.configuration == rhs.configuration && lhs.dependencies == rhs.dependencies && lhs.enableNativeMediaUpload == rhs.enableNativeMediaUpload
    }

    func hash(into hasher: inout Hasher) {
        hasher.combine(configuration)
        hasher.combine(dependencies)
        hasher.combine(enableNativeMediaUpload)
    }
}

/// Credentials loaded from the wp-env setup script output
struct LocalWordPressCredentials: Codable {
    let siteUrl: String
    let siteApiRoot: String
    let username: String
    let appPassword: String
    let authHeader: String

    /// Loads credentials from the file path specified in the `WP_ENV_CREDENTIALS_PATH` environment variable.
    static func load() -> LocalWordPressCredentials? {
        guard let path = ProcessInfo.processInfo.environment["WP_ENV_CREDENTIALS_PATH"] else {
            return nil
        }

        guard let data = FileManager.default.contents(atPath: path) else {
            return nil
        }

        return try? JSONDecoder().decode(LocalWordPressCredentials.self, from: data)
    }
}

// MARK: - Account Helpers

extension Account {

    /// Builds the API root stored for a WordPress.com site account.
    ///
    /// The site ID is parsed back out of the stored account, so every WordPress.com account must use this format.
    static func wpComSiteApiRoot(siteId: UInt64) -> String {
        "https://public-api.wordpress.com/wp/v2/sites/\(siteId)"
    }

    var displayName: String {
        switch self {
        case .selfHostedSite(_, let domain, _, _, _):
            return URL(string: domain)?.host ?? domain
        case .wpCom(_, let username, _, _):
            return username.isEmpty ? "WordPress.com" : username
        }
    }

    var authHeader: String {
        switch self {
        case .selfHostedSite(_, _, let username, let password, _):
            let authString = "\(username):\(password)"
            let authData = authString.data(using: .utf8)!
            return "Basic \(authData.base64EncodedString())"
        case .wpCom(_, _, let token, _):
            return "Bearer \(token)"
        }
    }

    /// The places the account's credentials may go to, besides the site and its API.
    ///
    /// A WordPress.com token is good across WordPress.com, which serves a site's assets from
    /// `wp.com` and its files from `files.wordpress.com`. An application password is good for the
    /// one site.
    var authHeaderDomains: [String] {
        switch self {
        case .selfHostedSite:
            return []
        case .wpCom:
            return ["*.wp.com", "*.files.wordpress.com"]
        }
    }

    var siteApiRoot: String {
        switch self {
        case .selfHostedSite(_, _, _, _, let siteApiRoot):
            return siteApiRoot
        case .wpCom(_, _, _, let siteApiRoot):
            return siteApiRoot
        }
    }

    var siteUrl: String {
        switch self {
        case .selfHostedSite(_, let domain, _, _, _):
            return domain
        case .wpCom(_, _, _, let siteApiRoot):
            return siteApiRoot
        }
    }
}
