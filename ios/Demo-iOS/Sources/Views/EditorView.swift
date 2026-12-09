import SwiftUI
import ImageIO
import OSLog
import UniformTypeIdentifiers
import GutenbergKit
import WordPressAPI
// `PostUpdateParams` is not yet re-exported from `WordPressAPI` in the pinned
// wordpress-rs release. It is reachable via the internal module, which is the
// same workaround WordPress-iOS uses. Remove this import once a tagged release
// including Automattic/wordpress-rs#1270 is adopted.
import WordPressAPIInternal

private extension Logger {
    static let demo = Logger(subsystem: "GutenbergKit-Demo", category: "media-upload")
}

/// Throws from the selector the editor reads to choose between the visual and
/// code editors, so the crash reaches the editor's error boundary in either mode
/// rather than a single block's.
private let triggerEditorCrashScript = """
    (() => {
        const editor = wp.data.select('core/editor');
        editor.getEditorMode = () => {
            throw new Error('Editor crash triggered from the demo app');
        };
        wp.data.dispatch('core/editor').updateEditorSettings({});
    })();
    """

struct EditorView: View {
    private let configuration: EditorConfiguration
    private let dependencies: EditorDependencies?
    private let apiClient: WordPressAPI?
    private let enableNativeMediaUpload: Bool

    @State private var viewModel = EditorViewModel()

    @Environment(\.dismiss) var dismiss

    init(configuration: EditorConfiguration, dependencies: EditorDependencies? = nil, apiClient: WordPressAPI? = nil, enableNativeMediaUpload: Bool = true) {
        self.configuration = configuration
        self.dependencies = dependencies
        self.apiClient = apiClient
        self.enableNativeMediaUpload = enableNativeMediaUpload
    }

    var body: some View {
        _EditorView(
            configuration: configuration,
            dependencies: dependencies,
            apiClient: apiClient,
            enableNativeMediaUpload: enableNativeMediaUpload,
            viewModel: viewModel
        )
            .toolbar { toolbar }
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Button {
                self.dismiss()
            } label: {
                Image(systemName: "xmark")
            }
            .accessibilityLabel("Close")
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            Group {
                Button {
                    viewModel.perform(.undo)
                } label: {
                    Image(systemName: "arrow.uturn.backward")
                }
                .disabled(!viewModel.hasUndo)
                .accessibilityLabel("Undo")

                Button {
                    viewModel.perform(.redo)
                } label: {
                    Image(systemName: "arrow.uturn.forward")
                }
                .disabled(!viewModel.hasRedo)
                .accessibilityLabel("Redo")
            }
            .disabled(!viewModel.isEditorReady || viewModel.isModalDialogOpen)
        }

        ToolbarItemGroup(placement: .topBarTrailing) {
            moreMenu
                .disabled(!viewModel.isEditorReady || viewModel.isModalDialogOpen)
        }

        ToolbarItem(placement: .topBarTrailing) {
            Button {
                viewModel.save()
            } label: {
                Text("Save")
                    .fontWeight(.semibold)
            }
            .disabled(!viewModel.canSave)
            .accessibilityLabel("Save")
        }
    }

    private var moreMenu: some View {
        Menu {
            Button(action: {
                viewModel.isCodeEditorEnabled.toggle()
            }, label: {
                Label(
                    viewModel.isCodeEditorEnabled ? "Visual Editor" : "Code Editor",
                    systemImage: viewModel.isCodeEditorEnabled ? "doc.richtext" : "curlybraces"
                )
            })

            Button(role: .destructive) {
                viewModel.perform(.triggerCrash)
            } label: {
                Label("Trigger Editor Crash", systemImage: "exclamationmark.triangle")
            }
        } label: {
            Image(systemName: "ellipsis")
        }
        .accessibilityLabel("More")
    }
}

private struct _EditorView: UIViewControllerRepresentable {
    private let configuration: EditorConfiguration
    private let dependencies: EditorDependencies?
    private let apiClient: WordPressAPI?
    private let enableNativeMediaUpload: Bool
    private let viewModel: EditorViewModel

    init(
        configuration: EditorConfiguration,
        dependencies: EditorDependencies? = nil,
        apiClient: WordPressAPI? = nil,
        enableNativeMediaUpload: Bool = true,
        viewModel: EditorViewModel
    ) {
        self.configuration = configuration
        self.dependencies = dependencies
        self.apiClient = apiClient
        self.enableNativeMediaUpload = enableNativeMediaUpload
        self.viewModel = viewModel
    }

    func makeCoordinator() -> Coordinator {
        let siteName = configuration.isOfflineModeEnabled ? nil : (configuration.siteURL.host ?? "your site")
        return Coordinator(viewModel: viewModel, siteName: siteName)
    }

    func makeUIViewController(context: Context) -> EditorViewController {
        let viewController = EditorViewController(
            configuration: configuration,
            dependencies: dependencies,
            mediaProcessor: enableNativeMediaUpload ? context.coordinator : nil
        )
        viewController.delegate = context.coordinator
        viewController.webView.isInspectable = true

        viewModel.perform = { [weak viewController] in
            switch $0 {
            case .redo: viewController?.redo()
            case .undo: viewController?.undo()
            case .triggerCrash:
                viewController?.webView.evaluateJavaScript(triggerEditorCrashScript, completionHandler: nil)
            }
        }

        viewModel.hasPostID = configuration.postID != nil

        viewModel.saveHandler = { [weak viewController, weak viewModel] in
            guard let viewController, let viewModel else { return nil }
            return await persistPost(viewController: viewController, viewModel: viewModel)
        }

        return viewController
    }

    func updateUIViewController(_ viewController: EditorViewController, context: Context) {
        viewController.isCodeEditorEnabled = viewModel.isCodeEditorEnabled
    }

    /// Persists the post via the REST API, returning the content it saved.
    private func persistPost(viewController: EditorViewController, viewModel: EditorViewModel) async -> PostContent? {
        guard let apiClient, let postID = configuration.postID else { return nil }
        do {
            let titleAndContent = try await viewController.getTitleAndContent()
            let content = PostContent(title: titleAndContent.title, content: titleAndContent.content)
            // Not every change sends a content-change event (e.g. undoing back
            // to the opened content), so keep the host copy current here too.
            viewModel.latestContent = content
            let params = PostUpdateParams(title: .some(content.title), content: .some(content.content), meta: nil)
            let endpointType: PostEndpointType
            switch configuration.postType.postType {
            case "post":
                endpointType = .posts
            case "page":
                endpointType = .pages
            default:
                endpointType = .custom(configuration.postType.restBase)
            }
            _ = try await apiClient.posts.updateCancellation(
                postEndpointType: endpointType,
                postId: Int64(postID),
                params: params,
                context: nil
            )
            print("Post \(postID) persisted via REST API")
            return content
        } catch {
            print("Failed to persist post \(postID): \(error)")
            return nil
        }
    }

    @MainActor
    class Coordinator: NSObject, EditorViewControllerDelegate, MediaProcessor {
        let viewModel: EditorViewModel
        /// The site the editor saves to, or `nil` for the standalone editor.
        let siteName: String?

        init(viewModel: EditorViewModel, siteName: String?) {
            self.viewModel = viewModel
            self.siteName = siteName
        }

        // MARK: - EditorViewControllerDelegate

        func editorDidLoad(_ viewContoller: EditorViewController) {
            viewModel.isEditorReady = true
        }

        func editorDidBecomeUnavailable(_ viewController: EditorViewController) {
            viewModel.isEditorReady = false
            // The crashed editor's save lock no longer applies.
            viewModel.isSavingLocked = false
        }

        func editor(_ viewContoller: EditorViewController, didDisplayInitialContent content: String) {
            // No-op for demo
        }

        func editor(_ viewContoller: EditorViewController, didEncounterCriticalError error: Error) {
            // No-op for demo
        }

        func editor(_ viewController: EditorViewController, didUpdateContentWithState state: EditorState) {
            // Mirror a host app's autosave: keep the latest content in memory so
            // Save reflects unsaved changes and an editor reload restores them.
            Task {
                do {
                    let result = try await viewController.getTitleAndContent()
                    viewModel.latestContent = PostContent(title: result.title, content: result.content)
                } catch {
                    Logger.demo.error("Failed to read the editor content: \(error.localizedDescription)")
                }
            }
        }

        func editor(_ viewController: EditorViewController, didUpdateHistoryState state: EditorState) {
            viewModel.hasUndo = state.hasUndo
            viewModel.hasRedo = state.hasRedo
        }

        func editor(_ viewController: EditorViewController, didUpdateSaveAvailability availability: EditorSaveAvailability) {
            viewModel.isSavingLocked = availability.isSavingLocked
        }

        func editor(_ viewController: EditorViewController, didUpdateFeaturedImage mediaID: Int) {
            // No-op for demo
        }

        func editor(_ viewController: EditorViewController, didLogException error: GutenbergJSException) {
            // No-op for demo
        }

        func editor(_ viewController: EditorViewController, didRequestMediaFromSiteMediaLibrary config: OpenMediaLibraryAction) {
            let media = SampleMediaLibrary.media(for: config)
            guard !media.isEmpty else {
                let alert = UIAlertController(
                    title: "Demo Media Library",
                    message: "No sample media for this type.",
                    preferredStyle: .alert
                )
                alert.addAction(UIAlertAction(title: "OK", style: .default))
                viewController.present(alert, animated: true)
                return
            }
            // The standalone editor saves nothing, so only site editors need the warning.
            guard let siteName else {
                insertSampleMedia(media, into: viewController)
                return
            }
            let alert = UIAlertController(
                title: "Demo Media Library",
                message: SampleMediaLibrary.siteWarning(siteName: siteName),
                preferredStyle: .alert
            )
            alert.addAction(UIAlertAction(title: "Cancel", style: .cancel))
            alert.addAction(UIAlertAction(title: "Insert Samples", style: .default) { [weak self, weak viewController] _ in
                guard let self, let viewController else { return }
                insertSampleMedia(media, into: viewController)
            })
            viewController.present(alert, animated: true)
        }

        private func insertSampleMedia(_ media: [MediaInfo], into viewController: EditorViewController) {
            guard let json = SampleMediaLibrary.json(for: media) else {
                Logger.demo.error("Failed to encode the sample media")
                return
            }
            viewController.setMediaUploadAttachment(json)
        }

        func editor(_ viewController: EditorViewController, didTriggerAutocompleter type: String) {
            let suggestions: [String]
            switch type {
            case "at-symbol":
                suggestions = ["alice", "bob", "charlie"]
            case "plus-symbol":
                suggestions = ["photoblog", "traveldiaries", "dailydev"]
            default:
                return
            }

            let alert = UIAlertController(title: "Select a suggestion", message: nil, preferredStyle: .actionSheet)
            for suggestion in suggestions {
                alert.addAction(UIAlertAction(title: suggestion, style: .default) { _ in
                    viewController.appendTextAtCursor(suggestion + " ")
                })
            }
            alert.addAction(UIAlertAction(title: "Cancel", style: .cancel))
            viewController.present(alert, animated: true)
        }

        func editor(_ viewController: EditorViewController, didOpenModalDialog dialogType: String) {
            viewModel.isModalDialogOpen = true
        }

        func editor(_ viewController: EditorViewController, didCloseModalDialog dialogType: String) {
            viewModel.isModalDialogOpen = false
        }

        func editor(_ viewController: EditorViewController, didLogNetworkRequest request: RecordedNetworkRequest) {
            print("🌐 Network Request: \(request.method) \(request.url)")
            print("   Status: \(request.status) \(request.statusText), Duration: \(request.duration)ms")

            // Log request headers
            if !request.requestHeaders.isEmpty {
                print("   Request Headers:")
                for (key, value) in request.requestHeaders.sorted(by: { $0.key < $1.key }) {
                    print("      \(key): \(value)")
                }
            }

            if let requestBody = request.requestBody {
                print("   Request Body: \(requestBody.prefix(200))...")
            }

            // Log response headers
            if !request.responseHeaders.isEmpty {
                print("   Response Headers:")
                for (key, value) in request.responseHeaders.sorted(by: { $0.key < $1.key }) {
                    print("      \(key): \(value)")
                }
            }

            if let responseBody = request.responseBody {
                print("   Response Body: \(responseBody.prefix(200))...")
            }
        }

        func editorDidRequestLatestContent(_ controller: EditorViewController) -> (title: String, content: String)? {
            viewModel.latestContent.map { ($0.title, $0.content) }
        }

        // MARK: - MediaProcessor

        /// Only non-GIF images are ever resized (see `processFile`), so decline
        /// everything else by metadata — the server then skips copying a file
        /// this processor would only pass through.
        nonisolated func handlesFile(ofType mimeType: String, named _: String) -> Bool {
            mimeType.hasPrefix("image/") && mimeType != "image/gif"
        }

        /// Resizes images to a maximum dimension of 2000px before upload.
        nonisolated func processFile(at url: URL, mimeType: String, filename: String) async throws -> ProcessedProxyFile {
            guard mimeType.hasPrefix("image/"), mimeType != "image/gif" else {
                return .original
            }

            let maxDimension: CGFloat = 2000

            guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
                  let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                  let width = properties[kCGImagePropertyPixelWidth] as? CGFloat,
                  let height = properties[kCGImagePropertyPixelHeight] as? CGFloat else {
                return .original
            }

            let longestSide = max(width, height)
            guard longestSide > maxDimension else {
                return .original
            }

            let options: [CFString: Any] = [
                kCGImageSourceThumbnailMaxPixelSize: maxDimension,
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true
            ]

            guard let thumbnail = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else {
                return .original
            }

            let outputURL = url.deletingLastPathComponent()
                .appending(component: "resized-\(url.lastPathComponent)")

            let sourceType = CGImageSourceGetType(source) ?? (UTType.png.identifier as CFString)
            guard let destination = CGImageDestinationCreateWithURL(
                outputURL as CFURL,
                sourceType,
                1,
                nil
            ) else {
                return .original
            }

            CGImageDestinationAddImage(destination, thumbnail, nil)
            guard CGImageDestinationFinalize(destination) else {
                return .original
            }

            Logger.demo.info("Resized image from \(Int(width))x\(Int(height)) to fit \(Int(maxDimension))px")
            // Same format, so the original mimeType/filename carry over.
            return .processed(outputURL, mimeType: mimeType, filename: filename)
        }
    }
}

@MainActor
@Observable
private final class EditorViewModel {
    var isModalDialogOpen = false
    var hasUndo = false
    var hasRedo = false
    var isCodeEditorEnabled = false
    var isSaving = false
    var isEditorReady = false
    /// Whether the editor has locked saving, e.g. while a media upload is in progress.
    var isSavingLocked = false

    var hasPostID = false

    /// The newest content read from the editor, held in memory as a host app's autosave would.
    var latestContent: PostContent?
    /// The content most recently persisted via Save.
    var savedContent: PostContent?

    var hasChanges: Bool {
        latestContent != nil && latestContent != savedContent
    }

    var canSave: Bool {
        isEditorReady && !isSaving && !isSavingLocked && hasPostID && hasChanges
    }

    enum Action {
        case undo
        case redo
        case triggerCrash
    }

    var perform: (_ action: Action) -> Void = { _ in assertionFailure() }
    /// Persists the post, returning the content it saved, or `nil` on failure.
    var saveHandler: () async -> PostContent? = { nil }

    func save() {
        guard canSave else { return }
        isSaving = true
        Task {
            if let saved = await saveHandler() {
                savedContent = saved
            }
            isSaving = false
        }
    }
}

private struct PostContent: Equatable {
    let title: String
    let content: String
}

#Preview {
    NavigationStack {
        EditorView(configuration: .bundled)
    }
}

extension EditorConfiguration {
    static let bundled = EditorConfigurationBuilder(
        postType: .post,
        siteURL: URL(string: "https://example.com")!,
        siteApiRoot: URL(string: "https://example.com/wp-json")!
    )
    .setShouldUsePlugins(false)
    .setAuthHeader("")
    .setIsOfflineModeEnabled(true)
    .build()
}
