package org.wordpress.gutenberg

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.security.NetworkSecurityPolicy
import android.util.Log
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewAssetLoader.AssetsPathHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import org.wordpress.gutenberg.inserter.BlockPickerDialog
import org.wordpress.gutenberg.inserter.clearPhotoPreferences
import org.wordpress.gutenberg.inserter.warmupPhotoPrefs
import org.wordpress.gutenberg.model.BlockInserterPayload
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.model.EditorDependencies
import org.wordpress.gutenberg.model.GBKitGlobal
import org.wordpress.gutenberg.services.EditorService
import org.wordpress.gutenberg.views.EditorErrorView
import org.wordpress.gutenberg.views.EditorProgressView
import org.wordpress.gutenberg.views.EditorSpinnerView
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

const val DEFAULT_ASSET_DOMAIN = "appassets.androidplatform.net"
const val ASSET_PATH_INDEX = "/assets/index.html"

/**
 * A WebView-based Gutenberg block editor for Android.
 *
 * This view manages its own loading UI internally (progress bar during dependency
 * fetching, spinner during WebView initialization, error state on failure).
 * Consumers do not need to implement loading UI — it is handled automatically.
 *
 * ## Creating a GutenbergView
 *
 * This view must be created programmatically - XML layout inflation is not supported.
 * Use the constructor directly or create it within a Compose `AndroidView`:
 *
 * ```kotlin
 * // In an Activity or Fragment:
 * val editor = GutenbergView(
 *     configuration = EditorConfiguration.builder(...).build(),
 *     dependencies = null,  // or pre-fetched dependencies
 *     coroutineScope = lifecycleScope,
 *     context = this
 * )
 *
 * // In Jetpack Compose:
 * AndroidView(factory = { context ->
 *     GutenbergView(configuration, dependencies, lifecycleScope, context)
 * })
 * ```
 *
 * ## Coroutine Scope Requirements
 *
 * The `coroutineScope` parameter is used for async operations like fetching editor
 * dependencies. The caller owns this scope and is responsible for its lifecycle:
 *
 * - **Use a lifecycle-aware scope** (e.g., `lifecycleScope`, `viewModelScope`)
 *   to automatically cancel operations when the host is destroyed
 * - The view does **not** cancel the scope in `onDetachedFromWindow()`
 * - If using a custom scope, ensure it's cancelled when the editor is no longer needed
 *
 * ## Loading Behavior
 *
 * - If `dependencies` is provided, the editor loads immediately (fast path)
 * - If `dependencies` is null, dependencies are fetched asynchronously before loading
 *
 * ## Renderer Crashes
 *
 * The view recovers when its WebView's renderer process dies, rather than
 * letting Android kill the app. An app's WebViews usually share one renderer,
 * though, and Android still kills the app if any WebView alive at the time
 * leaves `WebViewClient.onRenderProcessGone` unhandled. Hosts must handle it
 * in their own WebViews for the app to survive.
 */
class GutenbergView : FrameLayout {
    private var webView: WebView

    /** Whether [webView] replaced one whose renderer died and has yet to load the editor. */
    private var isWebViewBlank = false

    /**
     * Whether the editor reloaded on its own after a renderer death, since
     * the user last chose to reload it. The editor reports itself loaded
     * before its content finishes rendering, so content that kills the
     * renderer would otherwise reload forever.
     */
    private var hasRecoveredAutomatically = false
    @Volatile private var isEditorLoaded = false
    private var didFireEditorLoaded = false

    /**
     * Whether opening the editor has already placed the caret in its content.
     *
     * Unlike [didFireEditorLoaded], this survives a reload. Autofocus decides
     * from the post the editor was opened with, which a reload can replace
     * with newer content from the host, so repeating it would pop the keyboard
     * over a restored post.
     */
    private var hasAutofocused = false
    private lateinit var assetLoader: WebViewAssetLoader
    private lateinit var assetAuthority: String
    private lateinit var assetScheme: String

    /** The editor document [loadEditor] loaded, the only page given the editor globals. */
    private var editorUri: Uri? = null

    /** The origin of [editorUri], the only origin whose pages get the bridge. */
    @VisibleForTesting
    internal var editorOrigin: String? = null
        private set

    /** The web view the bridge was last exposed in. A web view accepts the bridge once. */
    private var bridgeWebView: WebView? = null

    /**
     * Counts the pages bridge messages can come from. It goes up whenever the page
     * that sent the messages still being parsed goes away: a main-frame page
     * starting, the web view being replaced, or the view detaching.
     */
    private var bridgePage = 0

    /** Web views created for new windows that have not navigated yet. */
    private val popupWebViews = mutableSetOf<WebView>()

    /**
     * How many times the editor reloaded on its own over another page, since the
     * user last chose to reload it. A successful load doesn't reset it, so a page
     * that replaces the editor on every load can't reload it forever.
     */
    private var editorRestoreCount = 0

    /**
     * Whether the editor stopped reloading over other pages after
     * [MAX_EDITOR_RESTORES], until the user chooses to reload it.
     */
    private var hasStoppedEditorRestores = false

    private val configuration: EditorConfiguration
    private lateinit var dependencies: EditorDependencies

    private val handler = Handler(Looper.getMainLooper())

    /**
     * [getTitleAndContent] calls awaiting a result, keyed by a token per call.
     * Removing a read claims it, so it reports once even if [onDetachedFromWindow]
     * fails it first.
     */
    private val pendingTitleAndContentReads = ConcurrentHashMap<Any, TitleAndContentCallback>()

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var lastKnownConnectivity: Boolean? = null
    private val availableNetworks = Collections.synchronizedSet(mutableSetOf<Network>())
    var filePathCallback: ValueCallback<Array<Uri?>?>? = null
    val pickImageRequestCode = 1

    var requestInterceptor: GutenbergRequestInterceptor = DefaultGutenbergRequestInterceptor()

    /**
     * Optional processor that transforms media before upload (resize, transcode,
     * strip EXIF).
     *
     * To perform the upload yourself, set [mediaUploader] instead.
     *
     * Provide this **before the editor loads** — typically right after
     * construction (e.g. in the `AndroidView` factory). It is captured once, just
     * before the page loads, and advertised to the page then; setting it
     * afterward has no effect, so the setter throws to surface the mistake.
     */
    var mediaProcessor: MediaProcessor? = null
        set(value) {
            check(!hasStartedLoading) { lateMediaAssignmentMessage("mediaProcessor") }
            field = value
        }

    /**
     * Takes over media upload on the host's own stack (background service, offline
     * queue, resumable transport). Setting it makes the host own every upload and its
     * whole lifecycle; GutenbergKit stays out of the network entirely for media.
     *
     * Same lifecycle rules as [mediaProcessor]: set it before the editor loads,
     * and this view owns it for its lifetime — so you needn't retain it yourself, just
     * don't strongly retain this [GutenbergView] from your uploader.
     *
     * A [mediaProcessor] can still transform the file first; only delivery moves
     * to the uploader.
     */
    var mediaUploader: MediaUploader? = null
        set(value) {
            check(!hasStartedLoading) { lateMediaAssignmentMessage("mediaUploader") }
            // An uploader's media deletes still relay through the internal media client,
            // which needs a site root and an auth header to reach the configured site.
            // Check it here, where the host hands the uploader over, rather than at
            // server start: the stack trace names the caller's own line, and the mistake
            // can't hide until the page loads. `configuration` is assigned in the
            // constructor, so it is always available by the time this runs.
            MediaServerCredentials.requireCredentialsForUploader(
                siteApiRoot = configuration.siteApiRoot,
                authHeader = configuration.authHeader,
                hasUploader = value != null
            )
            field = value
        }

    private fun lateMediaAssignmentMessage(name: String) =
        "$name must be set before the editor loads (e.g. right after construction). " +
            "It is captured before the page loads; setting it afterward has no effect."

    @Volatile private var uploadServer: MediaUploadServer? = null

    /**
     * True once [loadEditorPage] has captured the upload server's configuration.
     * After this the [mediaProcessor] can no longer take effect, so its setter
     * throws.
     */
    @Volatile private var hasStartedLoading = false

    /**
     * The editor globals as JSON. [loadEditorPage] builds them before the page
     * loads, and [onEditorPageStarted] gives them to each editor page as
     * `window.GBKit`.
     */
    private var editorGlobalsJson: String? = null

    /** The work [loadEditorPage] does before loading the page. Cancelled on detach. */
    private var editorPageJob: Job? = null

    /** True once the view leaves its window. Nothing would stop a server started after that. */
    private var isDetached = false

    /**
     * Where [loadEditorPage] does its disk and network setup. Tests replace it to
     * run that work in place.
     */
    @VisibleForTesting
    internal var backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO

    private val uploadHttpClient: okhttp3.OkHttpClient by lazy {
        // The read/write inactivity timeouts mirror URLSession's 60s
        // timeoutIntervalForRequest default — an inactivity timer that resets on
        // progress — so the iOS and Android upload clients behave the same. Like
        // URLSession, which governs uploads with that inactivity timer rather than a
        // total-duration cap, there is deliberately NO callTimeout here (unlike the
        // sibling EditorHTTPClient, which caps total call duration — fine for small
        // REST payloads, wrong for uploads): because each timeout resets on progress,
        // a large upload is never failed on total duration, only on a genuine 60s
        // stall in the active direction.
        //
        //  - writeTimeout (upload): a transient loss of connectivity during the upload
        //    fails within ~60s so it surfaces and can be retried, rather than hanging.
        //  - readTimeout (download): gives WordPress time to generate image sub-sizes
        //    synchronously inside POST /wp/v2/media, during which it sends no response
        //    bytes. The bare OkHttpClient() 10s default fired mid-resize — and since the
        //    attachment row exists before resizing finishes, that orphaned it
        //    server-side and duplicated it on retry.
        //  - connectTimeout: a much shorter 15s — establishing a socket should be
        //    quick, so this fails fast on an unreachable host instead of making the
        //    user wait out the full window. (URLSession has no separate connect dial;
        //    it folds connection setup into the same 60s request timer.)
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(UPLOAD_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(UPLOAD_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private var onFileChooserRequested: ((Intent, Int) -> Unit)? = null
    private var contentChangeListener: ContentChangeListener? = null
    private var historyChangeListener: HistoryChangeListener? = null
    private var saveAvailabilityListener: SaveAvailabilityListener? = null
    private var featuredImageChangeListener: FeaturedImageChangeListener? = null
    private var openMediaLibraryListener: OpenMediaLibraryListener? = null
    private var editorDidBecomeAvailableListener: EditorAvailableListener? = null
    private var editorDidBecomeUnavailableListener: EditorUnavailableListener? = null
    private var editorDidFailToLoadListener: EditorLoadFailureListener? = null
    private var logJsExceptionListener: LogJsExceptionListener? = null
    private var autocompleterTriggeredListener: AutocompleterTriggeredListener? = null
    private var modalDialogStateListener: ModalDialogStateListener? = null

    /** Modal dialogs the editor reports open, so a renderer death can report them closed. */
    private val openModalDialogs = mutableSetOf<String>()
    private var networkRequestListener: NetworkRequestListener? = null
    private var latestContentProvider: LatestContentProvider? = null
    private var blockInserterDialog: BlockPickerDialog? = null

    /**
     * Stores the contextId from the most recent openMediaLibrary call
     * to pass back to JavaScript when media is selected
     */
    private var currentMediaContextId: String? = null

    private val coroutineScope: CoroutineScope

    // Internal loading overlay views
    private val progressView: EditorProgressView
    private val spinnerView: EditorSpinnerView
    private val errorView: EditorErrorView

    /**
     * Provides access to the internal WebView for tests and advanced use cases.
     *
     * The instance is replaced when its renderer process dies, so read this
     * each time rather than holding on to it.
     */
    val editorWebView: WebView get() = webView

    var textEditorEnabled: Boolean = false
        set(value) {
            field = value
            if (!isEditorLoaded) return
            val mode = if (value) "text" else "visual"
            handler.post {
                webView.evaluateJavascript("editor.switchEditorMode('$mode');", null)
            }
        }

    fun setContentChangeListener(listener: ContentChangeListener) {
        contentChangeListener = listener
    }

    fun setHistoryChangeListener(listener: HistoryChangeListener) {
        historyChangeListener = listener
    }

    fun setSaveAvailabilityListener(listener: SaveAvailabilityListener) {
        saveAvailabilityListener = listener
    }

    fun setFeaturedImageChangeListener(listener: FeaturedImageChangeListener) {
        featuredImageChangeListener = listener
    }

    fun setOpenMediaLibraryListener(listener: OpenMediaLibraryListener) {
        openMediaLibraryListener = listener
    }

    fun setLogJsExceptionListener(listener: LogJsExceptionListener) {
        logJsExceptionListener = listener
    }

    fun setAutocompleterTriggeredListener(listener: AutocompleterTriggeredListener) {
        autocompleterTriggeredListener = listener
    }

    fun setModalDialogStateListener(listener: ModalDialogStateListener) {
        modalDialogStateListener = listener
    }

    fun setNetworkRequestListener(listener: NetworkRequestListener) {
        networkRequestListener = listener
    }

    fun setLatestContentProvider(provider: LatestContentProvider?) {
        latestContentProvider = provider
    }

    /**
     * Sets the listener that presents a file picker for the editor. It must start the
     * activity before returning, so the editor can recover when no app handles the intent.
     */
    fun setOnFileChooserRequestedListener(listener: (Intent, Int) -> Unit) {
        onFileChooserRequested = listener
    }

    fun setEditorDidBecomeAvailable(listener: EditorAvailableListener?) {
        editorDidBecomeAvailableListener = listener
    }

    fun setEditorDidBecomeUnavailable(listener: EditorUnavailableListener?) {
        editorDidBecomeUnavailableListener = listener
    }

    fun setEditorDidFailToLoad(listener: EditorLoadFailureListener?) {
        editorDidFailToLoadListener = listener
    }

    constructor(context: Context) : this(
        configuration = EditorConfiguration.bundled(),
        dependencies = null,
        coroutineScope = CoroutineScope(Dispatchers.IO),
        context = context
    ) {
        Log.e("GutenbergView", "Using the default constructor for `GutenbergView` – this is probably not what you want.")
    }

    /**
     * Creates a new GutenbergView with the specified configuration.
     *
     * @param configuration The editor configuration specifying site details and capabilities.
     * @param dependencies Pre-fetched editor dependencies, or null to fetch asynchronously.
     *                     Providing dependencies enables instant editor loading.
     * @param coroutineScope The scope for async operations. **Caller owns this scope** -
     *                       use a lifecycle-aware scope like `lifecycleScope` to ensure
     *                       operations are cancelled when the Activity/Fragment is destroyed.
     * @param context The Android context.
     */
    constructor(configuration: EditorConfiguration, dependencies: EditorDependencies?, coroutineScope: CoroutineScope, context: Context) : super(context) {
        this.configuration = configuration
        this.coroutineScope = coroutineScope

        // Warm the block-inserter's photo-prefs cache off the main thread now,
        // well before the user can navigate to the inserter. By the time they
        // tap `+`, the prefs read in `MediaStrip` is synchronous from the
        // process-wide cache — no async-load placeholder, no visible flash.
        warmupPhotoPrefs(context)

        // Initialize the asset loader now that context is available
        assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", AssetsPathHandler(context))
            .build()

        // Create the internal WebView as first child (behind overlays)
        webView = createWebView()
        addView(webView)

        // Create loading overlay views
        progressView = EditorProgressView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            loadingText = "Loading Editor..."
            visibility = GONE
        }
        addView(progressView)

        spinnerView = EditorSpinnerView(context).apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            visibility = GONE
        }
        addView(spinnerView)

        errorView = EditorErrorView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            visibility = GONE
        }
        addView(errorView)

        if (dependencies != null) {
            this.dependencies = dependencies

            // FAST PATH: Dependencies were provided - load immediately
            showSpinnerPhase()
            loadEditor(dependencies)
        } else {
            // ASYNC FLOW: No dependencies - fetch them asynchronously
            showProgressPhase()
            prepareAndLoadEditor()
        }
    }

    private fun createWebView(): WebView = WebView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        alpha = 0f
    }

    /**
     * Transitions to the progress bar phase (dependency fetching).
     */
    private fun showProgressPhase() {
        handler.post {
            progressView.visibility = VISIBLE
            spinnerView.visibility = GONE
            errorView.visibility = GONE
            webView.alpha = 0f
        }
    }

    /**
     * Transitions to the spinner phase (WebView initialization).
     */
    private fun showSpinnerPhase() {
        handler.post {
            progressView.animate().alpha(0f).setDuration(200).withEndAction {
                progressView.visibility = GONE
            }.start()
            spinnerView.alpha = 0f
            spinnerView.visibility = VISIBLE
            spinnerView.animate().alpha(1f).setDuration(200).start()
            errorView.visibility = GONE
            webView.alpha = 0f
            webView.visibility = VISIBLE
        }
    }

    /**
     * Transitions to the ready phase (editor visible).
     */
    private fun showReadyPhase() {
        handler.post {
            spinnerView.animate().alpha(0f).setDuration(200).withEndAction {
                spinnerView.visibility = GONE
            }.start()
            progressView.animate().alpha(0f).setDuration(200).withEndAction {
                progressView.visibility = GONE
            }.start()
            errorView.visibility = GONE
            webView.visibility = VISIBLE
            webView.animate().alpha(1f).setDuration(200).start()
        }
    }

    /**
     * Transitions to the error phase (loading failed).
     */
    private fun showErrorPhase(error: Throwable) {
        showErrorView { setError(error) }
        // Posted, so a failure during construction still reaches a listener set right after it.
        handler.post { editorDidFailToLoadListener?.onEditorFailedToLoad(this, error) }
    }

    /**
     * Replaces the editor and any loading indicator with [errorView], after
     * [configure] sets its content.
     */
    private fun showErrorView(configure: EditorErrorView.() -> Unit) {
        handler.post {
            progressView.animate().alpha(0f).setDuration(200).withEndAction {
                progressView.visibility = GONE
            }.start()
            spinnerView.animate().alpha(0f).setDuration(200).withEndAction {
                spinnerView.visibility = GONE
            }.start()
            errorView.configure()
            errorView.alpha = 0f
            errorView.visibility = VISIBLE
            errorView.animate().alpha(1f).setDuration(200).start()
            webView.alpha = 0f
            // Transparency alone leaves the web view reachable by touch and TalkBack.
            webView.visibility = INVISIBLE
            errorView.focusTitleForAccessibility()
        }
    }

    @SuppressLint("SetJavaScriptEnabled") // Without JavaScript we have no Gutenberg
    private fun initializeWebView() {
        webView.settings.javaScriptCanOpenWindowsAutomatically = true
        // Without this, `window.open()` and `target="_blank"` load into the editor's
        // own frame. With it, they reach `onCreateWindow`.
        webView.settings.setSupportMultipleWindows(true)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true

        // Set custom user agent
        val defaultUserAgent = webView.settings.userAgentString
        webView.settings.userAgentString = "$defaultUserAgent GutenbergKit/${GutenbergKitVersion.VERSION}"

        exposeBridge()

        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                val url = request?.url
                val description = error?.description?.toString()
                Log.e("GutenbergView", "Received web error ${error?.errorCode} ($description) for $url")
                super.onReceivedError(view, request, error)

                if (request?.isForMainFrame == true && url != null && isEditorDocument(url)) {
                    showEditorLoadErrorPhase(url, description)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)

                // A missing bundled `index.html` also lands here, as a 404 from the asset loader.
                val url = request?.url
                if (request?.isForMainFrame == true && url != null && isEditorDocument(url)) {
                    val status = "HTTP ${errorResponse?.statusCode}"
                    Log.e("GutenbergView", "Received $status for the editor document $url")
                    showEditorLoadErrorPhase(url, status)
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                onEditorPageStarted(url)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && isEditorDocument(Uri.parse(url))) reportMissingBridge()
            }

            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                if (view === webView) onEditorRenderProcessGone(detail?.didCrash() == true)
                // Unhandled, Android kills the app along with the renderer.
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                if (request.url == null) {
                    return super.shouldInterceptRequest(view, request)
                }

                // Check the cache interceptor first — it handles JS/CSS
                // assets from any allowed host, which may include the asset
                // domain when it matches the site domain.
                if (requestInterceptor.canIntercept(request)) {
                    val response = requestInterceptor.handleRequest(request)
                    if (response != null) return response
                }

                if (request.url.authority == assetAuthority) {
                    return assetLoader.shouldInterceptRequest(request.url)
                }

                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                val url = request.url

                // Local documents load in subframes, such as Gutenberg's `Iframe`
                // component. In the main frame they would replace the editor, and no
                // other app can open them.
                if (url.scheme in LOCAL_DOCUMENT_SCHEMES) {
                    return request.isForMainFrame
                }

                // Allow asset URLs (restrict to the asset path prefix so that
                // arbitrary site pages don't load inside the WebView when the
                // asset authority matches the site authority)
                if (isAssetUrl(url)) {
                    return false
                }

                // Allow local development server if configured
                if (isDevServerUrl(url, BuildConfig.GUTENBERG_EDITOR_URL)) {
                    return false
                }

                // For all other URLs, open in external browser. This includes the site's
                // REST API: the editor reaches it by fetch, which never passes through here.
                openExternally(url)
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                // The URL of a new window is only known once it navigates, so the window
                // is a hidden web view that hands that navigation to the browser.
                transport.webView = createPopupWebView()
                resultMsg.sendToTarget()
                return true
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null) {
                    Log.i("GutenbergView", consoleMessage.message())
                } else {
                    Log.i("GutenbergView", "null message")
                }
                return super.onConsoleMessage(consoleMessage)
            }
            override fun onShowFileChooser(
                webView: WebView?,
                newFilePathCallback: ValueCallback<Array<Uri?>?>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                // Cancel any existing callback to prevent WebView state corruption
                filePathCallback?.onReceiveValue(null)
                filePathCallback = null

                // With no host to present a picker, `false` lets the WebView cancel the
                // request, so the file input isn't left waiting on a callback.
                val requestFileChooser = onFileChooserRequested ?: return false

                filePathCallback = newFilePathCallback
                val allowMultiple = fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                // Only use `acceptTypes` if it is not merely an empty string
                val mimeTypes = fileChooserParams?.acceptTypes?.takeUnless { it.size == 1 && it[0].isEmpty() } ?: arrayOf("*/*")

                // Use ACTION_OPEN_DOCUMENT instead of ACTION_PICK_IMAGES to
                // bypass the Android Photo Picker, which returns proxy URIs
                // that trigger Chromium's ERR_UPLOAD_FILE_CHANGED error.
                // ACTION_OPEN_DOCUMENT routes directly to DocumentsUI, which
                // returns stable content URIs suitable for WebView uploads.
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                intent.setType(mimeTypes[0])
                intent.putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes)
                intent.addCategory(Intent.CATEGORY_OPENABLE)

                if (allowMultiple) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }

                handler.post {
                    launchFileChooser(requestFileChooser, intent, newFilePathCallback)
                }
                return true
            }
        }
    }

    /**
     * Asks the host to present [intent]. When no app can handle it, such as when the system
     * Files app is disabled, cancels the file input and says so rather than crashing the host.
     */
    private fun launchFileChooser(
        requestFileChooser: (Intent, Int) -> Unit,
        intent: Intent,
        callback: ValueCallback<Array<Uri?>?>?
    ) {
        try {
            requestFileChooser(intent, pickImageRequestCode)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No app can handle the file chooser intent", e)
            // A newer request may have replaced this one; leave that one alone.
            if (filePathCallback === callback) {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = null
            }
            Toast.makeText(context, R.string.gbk_file_chooser_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Exposes the bridge as `window.editorDelegate` to the editor's origin alone.
     * [receiveBridgeMessage] also drops what doesn't come from the main frame.
     */
    private fun exposeBridge() {
        val origin = editorOrigin ?: return
        if (bridgeWebView === webView) return
        bridgeRegistrar.register(webView, origin) { _, message, sourceOrigin, isMainFrame, replyProxy ->
            // `data` throws for any other type, and a message can be an `ArrayBuffer`.
            val json = message.takeIf { it.type == WebMessageCompat.TYPE_STRING }?.data
            if (json == null) {
                Log.w(TAG, "Dropped a bridge message that isn't a string")
                return@register
            }
            receiveBridgeMessage(json, sourceOrigin.toString(), isMainFrame) { reply -> replyProxy.postMessage(reply) }
        }
        bridgeWebView = webView
    }

    /** Whether [url] is the editor document, ignoring an explicit default port or empty path. */
    private fun isEditorDocument(url: Uri): Boolean {
        val editorUri = editorUri ?: return false
        return url.scheme == editorUri.scheme &&
            originAuthority(url.toString()) == originAuthority(editorUri.toString()) &&
            url.path.orEmpty().ifEmpty { "/" } == editorUri.path.orEmpty().ifEmpty { "/" }
    }

    /**
     * Shows why the editor document at [url] failed to load. Otherwise the editor
     * never signals readiness and the spinner never ends.
     */
    private fun showEditorLoadErrorPhase(url: Uri, reason: String?) {
        val isDevServer = BuildConfig.GUTENBERG_EDITOR_URL.isNotEmpty()
        showErrorPhase(
            EditorDocumentLoadException(
                url = url.toString(),
                reason = reason,
                message = editorLoadErrorMessage(url, reason, isDevServer)
            )
        )
    }

    /**
     * Opens [url] in another app, such as the browser, when one can open it. The
     * page chooses the URL, so no URL may crash the host app: besides no app
     * matching, the matched app can refuse the intent or the URL can exceed its limit.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun openExternally(url: Uri) {
        val intent = Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to open the ${url.scheme} URL", e)
        }
    }

    /**
     * Creates a hidden web view for a new window. Its first navigation opens in the
     * browser when it is http(s) and is dropped otherwise.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun createPopupWebView(): WebView {
        val popup = WebView(context)
        popupWebViews.add(popup)
        popup.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                closePopup(popup, request.url)
                return true
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                // Catches loads `shouldOverrideUrlLoading` doesn't see. A new window
                // is blank before its first navigation.
                if (url == null || url == "about:blank") return
                closePopup(popup, Uri.parse(url))
            }

            @RequiresApi(Build.VERSION_CODES.O)
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                closePopup(popup, url = null)
                // Popups share the editor's renderer, and any web view leaving this
                // unhandled kills the app.
                return true
            }
        }
        // Without JavaScript, `window.close()` never reaches `onCloseWindow`.
        popup.settings.javaScriptEnabled = true
        popup.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                closePopup(popup, url = null)
            }
        }
        return popup
    }

    private fun closePopup(popup: WebView, url: Uri?) {
        // A navigation can reach both callbacks.
        if (!popupWebViews.remove(popup)) return
        if (url?.scheme == "http" || url?.scheme == "https") {
            openExternally(url)
        }
        // The popup is still dispatching the callback that closes it.
        handler.post { popup.destroy() }
    }

    /**
     * Fetches all required dependencies and then loads the editor.
     *
     * This method is the entry point for the async flow when no dependencies were provided.
     */
    private fun prepareAndLoadEditor() {
        Log.i("GutenbergView", "Fetching dependencies...")

        coroutineScope.launch(Dispatchers.Main) {
            Log.i("GutenbergView", "In coroutine scope")
            try {
                // Creating the service and preparing it both read the disk, and
                // creating it sets up an SSL context, so neither runs on the main thread.
                val fetchedDependencies = withContext(Dispatchers.IO) {
                    Log.i("GutenbergView", "Fetching dependencies in IO context")
                    val editorService = EditorService.create(
                        context = context,
                        configuration = configuration,
                        coroutineScope = coroutineScope
                    )
                    Log.i("GutenbergView", "Created editor service")
                    editorService.prepare { progress ->
                        handler.post { progressView.setProgress(progress) }

                        Log.i("GutenbergView", "Progress: $progress")
                    }
                }

                Log.i("GutenbergView", "Finished fetching dependencies")

                // Store dependencies and load the editor
                loadEditor(fetchedDependencies)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("GutenbergView", "Failed to load dependencies", e)
                showErrorPhase(e)
            }
        }
    }

    /**
     * Whether [url] is an asset [assetLoader] serves over the scheme the editor loads
     * with. On an https site, http on the same authority reaches the site instead.
     */
    private fun isAssetUrl(url: Uri): Boolean =
        url.scheme == assetScheme &&
            url.authority == assetAuthority &&
            url.path?.startsWith("/assets/") == true

    /**
     * Loads the editor with the given dependencies.
     *
     * This is the shared loading path used by both flows after dependencies are available.
     */
    private fun loadEditor(dependencies: EditorDependencies) {
        // A dependency fetch can finish after detach. The storage and cookies
        // cleared below are shared with any other editor in the process.
        if (isDetached) return

        this.dependencies = dependencies
        isWebViewBlank = false

        // Derive the asset loader authority from the site URL so that the editor
        // document shares the site's origin, making REST API and AJAX requests
        // same-origin and eliminating CORS restrictions.
        //
        // This must carry the port, not just the host: an origin is scheme + host
        // + port, so dropping the port from a site served on a non-default one
        // (e.g. `http://10.0.2.2:8888`) would make the editor cross-origin with
        // the site. See [originAuthority] for why a default port is left off.
        assetAuthority = originAuthority(configuration.siteURL) ?: DEFAULT_ASSET_DOMAIN

        // Set up asset caching
        requestInterceptor = CachedAssetRequestInterceptor(
            dependencies.assetBundle,
            configuration.cachedAssetHosts
        )

        // Build the asset loader. When the site is a local dev server over HTTP,
        // serve assets over HTTP too so that Android WebView doesn't block site
        // resources as mixed content. Only allow this for known local hosts to
        // avoid accidentally downgrading asset traffic for production sites.
        val siteUri = Uri.parse(configuration.siteURL)
        val isLocalHttpSite = siteUri.scheme == "http" && siteUri.host in LOCAL_HOSTS
        assetScheme = if (isLocalHttpSite) "http" else "https"
        assetLoader = WebViewAssetLoader.Builder()
            .setDomain(assetAuthority)
            .setHttpAllowed(isLocalHttpSite)
            .addPathHandler("/assets/", AssetsPathHandler(this.context))
            .build()

        val assetUrl = "$assetScheme://$assetAuthority$ASSET_PATH_INDEX"
        val editorUrl = BuildConfig.GUTENBERG_EDITOR_URL.ifEmpty {
            assetUrl
        }
        editorUri = Uri.parse(editorUrl)
        editorOrigin = webOrigin(editorUrl)

        // The bridge needs each message's frame and origin to accept only the
        // editor's. A WebView that can run the editor's scripts has the feature.
        if (!bridgeRegistrar.isSupported()) {
            Log.e(TAG, "This WebView can't restrict the bridge to the editor, so the editor won't load")
            showErrorPhase(Exception(context.getString(R.string.gbk_editor_webview_unsupported)))
            return
        }

        // Transition to spinner phase (WebView initialization)
        showSpinnerPhase()

        initializeWebView()

        WebStorage.getInstance().deleteAllData()
        webView.clearCache(true)
        // All cookies are third-party cookies because the root of this document
        // lives under the configured asset domain (e.g., `https://appassets.androidplatform.net`)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        // Erase all local cookies before loading the URL – we don't want to persist
        // anything between uses – otherwise we might send the wrong cookies
        val preparedWebView = webView
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            for (cookie in configuration.cookies) {
                CookieManager.getInstance().setCookie(cookie.key, cookie.value)
            }
            // A renderer death while cookies clear replaces the web view, and the
            // replacement isn't set up for the editor. Any recovery loads it again.
            if (webView !== preparedWebView) return@removeAllCookies
            loadEditorPage(editorUrl)
        }
    }

    /**
     * Starts the upload server and builds the editor globals, then loads [editorUrl].
     *
     * The page needs both before its scripts run, and both read the disk. Building
     * them here, on [backgroundDispatcher], keeps that work off the main thread.
     * Hosts that run `StrictMode` would otherwise see violations on every launch.
     *
     * The work starts on a later pass of the main thread, so a [mediaProcessor] or
     * [mediaUploader] set right after construction is still captured. The server is
     * assigned on the main thread and stopped in [onDetachedFromWindow], so its
     * lifecycle can't race a processor assignment.
     *
     * Loading again after a renderer death keeps the server that is already running.
     */
    private fun loadEditorPage(editorUrl: String) {
        // Clearing cookies can finish after detach.
        if (isDetached) return

        // Cancelling stops any server the previous load started.
        editorPageJob?.cancel()
        editorPageJob = coroutineScope.launch(Dispatchers.Main) {
            hasStartedLoading = true
            val processor = mediaProcessor
            val uploader = mediaUploader
            val runningServer = uploadServer
            var startedServer: MediaUploadServer? = null
            try {
                editorGlobalsJson = withContext(backgroundDispatcher) {
                    val server = runningServer
                        ?: startUploadServer(processor, uploader).also { startedServer = it }
                    GBKitGlobal.fromConfiguration(
                        configuration,
                        dependencies,
                        nativeUploadPort = server?.port,
                        nativeUploadToken = server?.token,
                        hostTranslations = WebEditorStrings.resolve(context)
                    ).toJsonString()
                }
            } catch (e: CancellationException) {
                // The view was detached while the server started, so nothing else
                // will stop it.
                startedServer?.stop()
                throw e
            }
            startedServer?.let { uploadServer = it }
            webView.loadUrl(editorUrl)

            Log.i("GutenbergView", "Startup Complete")
        }
    }

    /**
     * Invoked when any page begins loading in the main frame. Resets readiness for
     * every page and loads the editor again over any other page; for the editor
     * document alone, advertises the editor globals (including the upload server's
     * port and token) that [loadEditorPage] built.
     */
    private fun onEditorPageStarted(url: String?) {
        // Readiness belongs to the page: a new page, including one a reload starts,
        // is not ready until it reports `onEditorLoaded`.
        isEditorLoaded = false
        didFireEditorLoaded = false
        bridgePage++

        if (url == null) return

        // The globals carry the site credential and the upload server's token, so
        // they go to the editor document alone. Some loads never pass
        // `shouldOverrideUrlLoading` (POST forms, history, a host's `loadUrl`), and
        // on Android the editor shares an origin with the site, so the destination
        // is checked rather than assumed.
        if (!isEditorDocument(Uri.parse(url))) {
            if (editorUri != null) restoreEditorDocument(url)
            return
        }

        val globalsJson = editorGlobalsJson ?: return
        webView.evaluateJavascript("window.GBKit = $globalsJson;", null)
    }

    /**
     * Loads the editor again after the page at [url] replaced it. Hosts are told
     * the editor is unavailable until it reports itself loaded.
     */
    private fun restoreEditorDocument(url: String) {
        if (hasStoppedEditorRestores) {
            // Hosts were already told, so only keep any later page out of the frame.
            if (url != BLANK_PAGE_URL) webView.loadUrl(BLANK_PAGE_URL)
            return
        }
        // Either way, the editor these reads were sent to is gone.
        failPendingTitleAndContentReads()
        // A script that navigates on every load would otherwise reload forever.
        if (editorRestoreCount < MAX_EDITOR_RESTORES) {
            editorRestoreCount++
            Log.w(TAG, "Another page replaced the editor document, so the editor is reloading")
            loadEditorDocumentAgain()
        } else {
            Log.e(TAG, "Another page keeps replacing the editor document, so the editor stopped reloading")
            hasStoppedEditorRestores = true
            // Unloads the other page, which would otherwise keep running behind the notice.
            webView.loadUrl(BLANK_PAGE_URL)
            showEditorCrashPhase()
        }
        handler.post {
            // Picks made in an open inserter can no longer reach the editor.
            blockInserterDialog?.dismiss()
            reportOpenModalDialogsClosed()
            editorDidBecomeUnavailableListener?.onEditorUnavailable(this)
        }
    }

    /**
     * Reports the editor's open dialogs closed after it went away without unmounting
     * them, rather than leave the host's navigation blocked.
     */
    private fun reportOpenModalDialogsClosed() {
        openModalDialogs.forEach { modalDialogStateListener?.onModalDialogClosed(it) }
        openModalDialogs.clear()
    }

    /**
     * Logs when the editor page finished loading without the bridge, as when its
     * origin isn't the one [exposeBridge] allowed. The editor would otherwise
     * never report itself loaded, with nothing saying why.
     */
    private fun reportMissingBridge() {
        webView.evaluateJavascript(MISSING_BRIDGE_CHECK_SCRIPT) { result ->
            // The result is JSON: `null` with the bridge, the origin as a string without.
            if (result == null || result == "null") return@evaluateJavascript
            val origin = runCatching { JSONTokener(result).nextValue() as? String }.getOrNull() ?: result
            Log.e(TAG, "The editor page at $origin has no bridge, which is exposed only to $editorOrigin")
        }
    }

    /**
     * Starts the upload server for [processor] and [uploader], or returns null when
     * uploads should use the default WebView path. Reads the disk, so it runs off
     * the main thread.
     */
    private fun startUploadServer(processor: MediaProcessor?, uploader: MediaUploader?): MediaUploadServer? {
        // Nothing to route through the native server unless the host provided a
        // processor or an uploader — leave it down and let uploads fall to the default
        // WebView path. (Matches iOS.)
        if (processor == null && uploader == null) return null

        // An InternalMediaClient delivers GutenbergKit-owned uploads (when no uploader
        // is set) and relays the editor's media DELETEs to the configured site — every
        // attachment lives there, even one a host uploader delivered. It needs a site
        // root and an auth header (the editor injects the latter because the WebView
        // has no auth cookies). Without them there is nothing to upload through, so
        // leave the server down and let uploads fall to the default WebView path
        // rather than start a server that could only fail.
        //
        // Only a mediaProcessor can reach this return: a mediaUploader without
        // credentials already failed in its setter, so by here it has them.
        if (!MediaServerCredentials.areUsable(configuration.siteApiRoot, configuration.authHeader)) return null

        // The editor reaches the loopback server over cleartext http://localhost. If
        // the host app's network-security config doesn't permit cleartext to
        // localhost, the WebView blocks every upload fetch (ERR_CLEARTEXT_NOT_PERMITTED)
        // before it leaves the page. Detect that here and don't start the server, so
        // the JS middleware routes uploads down the default path instead of a server
        // it can never reach. Hosts that want native media processing must permit
        // cleartext to localhost — see "Android: permit cleartext to localhost" in
        // docs/integration.md, and the demo's res/xml/network_security_config.xml.
        //
        // This drops a mediaUploader as silently as missing credentials would, and still
        // only warns. The difference is the cause, not the symptom: the configuration is
        // sound here — permit cleartext and the same setup works unchanged — so there is
        // nothing for the host to fix in what it handed us. See
        // MediaServerCredentials.requireCredentialsForUploader.
        if (!NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(LOOPBACK_HOST)) {
            Log.w(
                TAG,
                "Cleartext to $LOOPBACK_HOST is not permitted, so the native media upload " +
                    "server can't be reached from the WebView. Permit cleartext to $LOOPBACK_HOST " +
                    "in the app's network security config to enable native media processing."
            )
            return null
        }

        return try {
            val internalClient = InternalMediaClient(
                httpClient = uploadHttpClient,
                siteApiRoot = configuration.siteApiRoot,
                authHeader = configuration.authHeader,
                siteApiNamespace = configuration.siteApiNamespace.toList()
            )
            MediaUploadServer(
                processor = processor,
                internalClient = internalClient,
                uploader = uploader,
                cacheDir = context.cacheDir,
                scope = coroutineScope
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start upload server", e)
            null
        }
    }

    /**
     * Removes the injected configuration from the page.
     *
     * Call this only when tearing the view down. The editor reads its
     * configuration from `window.GBKit` alone, so clearing it under a live
     * editor leaves that editor without a site API root or credential.
     */
    fun clearConfig() {
        webView.evaluateJavascript("delete window.GBKit;", null)
    }

    fun setContent(newContent: String) {
        val encodedContent = newContent.encodeForEditor()
        evaluateIfLoaded("editor.setContent('$encodedContent');")
    }

    fun setTitle(newTitle: String) {
        val encodedTitle = newTitle.encodeForEditor()
        evaluateIfLoaded("editor.setTitle('$encodedTitle');")
    }

    /**
     * Receives the result of [getTitleAndContent]. Each read reports [onResult] or
     * [onError] once, and no later than when the view is detached.
     */
    interface TitleAndContentCallback {
        fun onResult(title: CharSequence, content: CharSequence)

        /**
         * The editor could not be read, so there is no title or content to
         * report.
         *
         * A failed read is not an empty post: hosts must leave the last known
         * title and content in place rather than persisting anything derived
         * from this call.
         *
         * @param error [EditorNotReadyException] when the editor has not
         * loaded or the view has been detached, or a [JSONException] when its
         * result could not be read.
         */
        fun onError(error: Throwable)
    }

    interface ContentChangeListener {
        fun onContentChanged()
    }

    interface HistoryChangeListener {
        fun onHistoryChanged(hasUndo: Boolean, hasRedo: Boolean)
    }

    /**
     * Whether the post can be saved, as reported by the editor.
     *
     * @property isSaveable `true` if the post has a title, excerpt, or content
     * worth saving.
     * @property isSavingLocked `true` while something in the editor, such as a
     * media upload, has locked saving.
     */
    data class SaveAvailability(
        val isSaveable: Boolean,
        val isSavingLocked: Boolean
    )

    /**
     * Notified on the main thread with the initial save availability, which
     * may arrive before [EditorAvailableListener.onEditorAvailable], then each
     * time it changes. Register before loading the editor to receive it.
     *
     * Hosts should not save the post to the server while
     * [SaveAvailability.isSavingLocked] is `true`, for example while a media
     * upload is in progress, so they don't persist temporary media URLs. That
     * covers saves the host starts in code, such as autosaves, not only its
     * save controls.
     * Gutenberg releases the lock for a multi-file upload as soon as any file
     * fails, while the remaining files may still be uploading.
     *
     * Disregard the last reported availability after
     * [EditorUnavailableListener.onEditorUnavailable]; the editor reports it
     * again once it reloads.
     */
    fun interface SaveAvailabilityListener {
        fun onSaveAvailabilityChanged(availability: SaveAvailability)
    }

    interface FeaturedImageChangeListener {
        fun onFeaturedImageChanged(mediaID: Long)
    }

    sealed class Value {
        data class Single(val value: Int): Value()
        data class Multiple(val values: IntArray): Value() {
            fun toList(): List<Int> {
                return values.toList()
            }
        }
    }

    data class OpenMediaLibraryConfig(
        val allowedTypes: Array<MediaType>,
        val multiple: Boolean,
        val value: Value?,
        val contextId: String
    )

    interface OpenMediaLibraryListener {
        fun onOpenMediaLibrary(config: OpenMediaLibraryConfig)
    }

    fun interface EditorAvailableListener {
        fun onEditorAvailable(view: GutenbergView?)
    }

    /**
     * Notified when the editor crashes or is replaced and is no longer usable.
     *
     * This can be called without a preceding
     * [EditorAvailableListener.onEditorAvailable] when the editor crashes before
     * it finishes loading.
     *
     * The editor's error boundary caught an error and React unmounted the editor,
     * the web view's renderer process died, or another page replaced the editor
     * document. Each removes every JavaScript `editor` API, so calls to them are
     * refused from this point until the editor reloads.
     *
     * GutenbergKit either reloads the editor automatically after a renderer death
     * or a replaced document, or covers it with a notice offering to reload it.
     * Until it reloads, hosts should disable the controls that depend on the
     * editor — history, editor mode — while leaving those that read from their own
     * persisted copy, such as saving and closing, available. Re-enable them the
     * next time [EditorAvailableListener.onEditorAvailable] is called.
     */
    fun interface EditorUnavailableListener {
        fun onEditorUnavailable(view: GutenbergView?)
    }

    /**
     * Notified after the editor fails to load and shows its error view in its place.
     *
     * [error] is an [EditorHTTPClientError] when a request for the editor's dependencies
     * failed, whose `url` names the request, or an `IOException` when the network did.
     * It is an [EditorDocumentLoadException] when the editor document itself failed to
     * load. The error view shows only its message, so hosts can log or report the rest.
     *
     * A crash or a replaced editor document is reported to [EditorUnavailableListener]
     * instead, even before the editor loads.
     */
    fun interface EditorLoadFailureListener {
        fun onEditorFailedToLoad(view: GutenbergView, error: Throwable)
    }

    interface LogJsExceptionListener {
        fun onLogJsException(exception: GutenbergJsException)
    }

    interface AutocompleterTriggeredListener {
        fun onAutocompleterTriggered(type: String)
    }

    interface ModalDialogStateListener {
        fun onModalDialogOpened(dialogType: String)
        fun onModalDialogClosed(dialogType: String)
    }

    interface NetworkRequestListener {
        fun onNetworkRequest(request: RecordedNetworkRequest)
    }

    /**
     * Provides the content the editor starts from when its page loads.
     *
     * Asked each time the editor page loads, including when it reloads after a
     * crash. Return the newest title and content the host holds, including
     * anything saved during this session. Asked on the main thread, so it
     * should answer from memory.
     */
    interface LatestContentProvider {
        /**
         * Returns the newest title and content the host holds.
         * @return LatestContent, or null to start from the content the editor was
         * opened with, discarding any edits made since.
         */
        fun getLatestContent(): LatestContent?
    }

    /**
     * Represents persisted editor content for recovery.
     */
    data class LatestContent(
        val title: String,
        val content: String
    )

    fun getTitleAndContent(originalContent: CharSequence, callback: TitleAndContentCallback, completeComposition: Boolean = false) {
        // Tracked before readiness is checked, so a read racing teardown is either
        // failed by `onDetachedFromWindow` or finds the editor unloaded.
        val read = Any()
        pendingTitleAndContentReads[read] = callback
        if (!isEditorLoaded) {
            Log.e("GutenbergView", "You can't change the editor content until it has loaded")
            // Posted so the error arrives on the main thread, as a read's result does.
            handler.post {
                if (pendingTitleAndContentReads.remove(read) != null) callback.onError(EditorNotReadyException())
            }
            return
        }
        handler.post {
            webView.evaluateJavascript(getTitleAndContentScript(completeComposition)) { result ->
                if (pendingTitleAndContentReads.remove(read) == null) return@evaluateJavascript
                parseTitleAndContent(result, originalContent).fold(
                    onSuccess = { (title, content) -> callback.onResult(title, content) },
                    onFailure = { error -> callback.onError(error) }
                )
            }
        }
    }

    fun undo() {
        evaluateIfLoaded("editor.undo();")
    }

    fun redo() {
        evaluateIfLoaded("editor.redo();")
    }

    fun dismissTopModal() {
        evaluateIfLoaded("editor.dismissTopModal();")
    }

    fun appendTextAtCursor(text: String) {
        val encodedText = text.encodeForEditor()
        evaluateIfLoaded("editor.appendTextAtCursor(decodeURIComponent('$encodedText'));")
    }

    /**
     * Evaluates [script] in the editor on the main thread, or refuses it when the
     * editor has not loaded. The editor's bridge methods exist only while it is
     * loaded, so a refused call would otherwise fail inside the web view.
     */
    private fun evaluateIfLoaded(script: String) {
        if (!isEditorLoaded) {
            Log.d(TAG, "Refused ${script.substringBefore('(')} because the editor is not ready")
            return
        }
        handler.post {
            webView.evaluateJavascript(script, null)
        }
    }

    /**
     * Dispatches a bridge message to its handler by name, answering a request
     * through [reply]. The editor posts from its own page in the main frame, so
     * only messages from the main frame of the editor's origin are handled.
     *
     * A message that can't be read, has an unknown name, or lacks a field its
     * handler needs is dropped and logged. Bodies stay out of the log, as they can
     * carry post content.
     *
     * Messages can be large, such as the inserter's, so they're parsed on
     * [bridgeParsingExecutor], one at a time to keep their order, and handled on
     * the main thread. A message whose page has gone by then is dropped, so a late
     * `onEditorLoaded` can't mark the next page ready. Handlers run within that
     * check rather than posting again, which would let them outlive their page.
     */
    @VisibleForTesting
    internal fun receiveBridgeMessage(json: String, sourceOrigin: String, isMainFrame: Boolean, reply: (String) -> Unit) {
        val origin = editorOrigin
        if (!isMainFrame || origin == null || webOrigin(sourceOrigin) != origin) {
            Log.d(TAG, "Dropped a bridge message from outside the editor page")
            return
        }
        val page = bridgePage
        bridgeParsingExecutor.execute {
            val call = parseBridgeCall(json, reply) ?: return@execute
            handler.post {
                if (page != bridgePage) {
                    Log.d(TAG, "Dropped a bridge message from a page that has since gone")
                    return@post
                }
                call()
            }
        }
    }

    /**
     * Reads [json] into the handler call it asks for, or null when it's dropped.
     * Runs off the main thread, so it only parses: no view state, no host code.
     */
    private fun parseBridgeCall(json: String, reply: (String) -> Unit): (() -> Unit)? {
        val message = EditorBridgeMessage.parse(json)
        if (message == null) {
            Log.w(TAG, "Dropped a bridge message that isn't a message object")
            return null
        }
        return try {
            parseBridgeCall(message, reply)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Dropped a '${message.name}' bridge message with a missing or invalid field: ${e.message}")
            null
        }
    }

    @Suppress("CyclomaticComplexMethod") // One branch per message, as iOS's `EditorJSMessage.MessageType`.
    private fun parseBridgeCall(message: EditorBridgeMessage, reply: (String) -> Unit): (() -> Unit)? {
        val body = message.body
        return when (message.name) {
            "requestLatestContent" -> requireNotNull(body["id"]) { "The 'id' field is missing" }
                .let { id -> { reply(latestContentReply(id)) } }
            "onEditorLoaded" -> ::onEditorLoaded
            "onEditorUnavailable" -> ::onEditorUnavailable
            "onEditorContentChanged" -> ::onEditorContentChanged
            "onEditorHistoryChanged" -> (body.requireBoolean("hasUndo") to body.requireBoolean("hasRedo"))
                .let { (hasUndo, hasRedo) -> { onEditorHistoryChanged(hasUndo, hasRedo) } }
            "onEditorSaveAvailabilityChanged" ->
                SaveAvailability(body.requireBoolean("isSaveable"), body.requireBoolean("isSavingLocked"))
                    .let { availability -> { onEditorSaveAvailabilityChanged(availability) } }
            "onEditorFeaturedImageChanged" -> body.requireLong("mediaID").let { id -> { onEditorFeaturedImageChanged(id) } }
            "onBlocksChanged" -> body.requireBoolean("isEmpty").let { isEmpty -> { onBlocksChanged(isEmpty) } }
            "openMediaLibrary" -> parseMediaLibraryConfig(body).let { config -> { openMediaLibrary(config) } }
            "onEditorExceptionLogged" -> parseJsException(body)?.let { exception -> { onEditorExceptionLogged(exception) } }
            "showBlockInserter" -> parseBlockInserterPayload(body).let { payload -> { showBlockInserter(payload) } }
            "onAutocompleterTriggered" -> body.requireString("type").let { type -> { onAutocompleterTriggered(type) } }
            "onModalDialogOpened" -> body.requireString("dialogType").let { type -> { onModalDialogOpened(type) } }
            "onModalDialogClosed" -> body.requireString("dialogType").let { type -> { onModalDialogClosed(type) } }
            "onNetworkRequest" -> RecordedNetworkRequest.fromJson(body).let { request -> { onNetworkRequest(request) } }
            else -> {
                Log.w(TAG, "Dropped a bridge message with an unknown name")
                null
            }
        }
    }

    private fun parseMediaLibraryConfig(json: JsonObject): OpenMediaLibraryConfig {
        val allowedTypes = json["allowedTypes"]?.let { types ->
            require(types is JsonArray) { "The 'allowedTypes' field isn't a list" }
            types.map { MediaType.getEnum(it.text()) }.toTypedArray()
        } ?: emptyArray()

        val multiple = json.requireBoolean("multiple")

        val value = json["value"]?.let { value ->
            if (multiple) {
                require(value is JsonArray) { "The 'value' field isn't a list" }
                Value.Multiple(value.map { requireNotNull(it.asLongOrNull()) { "A 'value' isn't a number" }.toInt() }.toIntArray())
            } else {
                Value.Single(json.requireLong("value").toInt())
            }
        }

        return OpenMediaLibraryConfig(
            allowedTypes = allowedTypes,
            multiple = multiple,
            value = value,
            contextId = json.requireString("contextId")
        )
    }

    /** Reads the exception the editor logged, or null when its shape is wrong. */
    @Suppress("TooGenericExceptionCaught") // Gson reports a body of the wrong shape with several runtime exceptions.
    private fun parseJsException(json: JsonObject): GutenbergJsException? = try {
        GutenbergJsException.fromString(json.toString())
    } catch (e: RuntimeException) {
        Log.w(TAG, "Dropped an exception the editor logged, which couldn't be read: ${e.message}")
        null
    }

    /** Reads the inserter's payload, or null when it can't be read, so the user is told. */
    @Suppress("TooGenericExceptionCaught") // Any failure means the same to the user: no inserter.
    private fun parseBlockInserterPayload(json: JsonObject): BlockInserterPayload? = try {
        BlockInserterPayload.fromJson(json)
    } catch (e: Exception) {
        Log.e(TAG, "Failed to parse showBlockInserter payload", e)
        null
    }

    /**
     * Answers the page's request [requestId] for the latest content, which it makes
     * while loading to recover edits after a reload. Always answers, with a null
     * result when [LatestContentProvider] has none or fails, as the page waits for it.
     */
    @Suppress("TooGenericExceptionCaught") // A failing host starts the editor from its opening content, not a crash.
    private fun latestContentReply(requestId: JsonElement): String {
        val latest = try {
            latestContentProvider?.getLatestContent()
        } catch (e: RuntimeException) {
            Log.e(TAG, "The host failed to provide the latest content, so the editor starts from its opening content", e)
            null
        }
        return buildJsonObject {
            put("message", "requestLatestContent")
            putJsonObject("body") {
                put("id", requestId)
                put("result", latest?.let { buildJsonObject { put("title", it.title); put("content", it.content) } } ?: JsonNull)
            }
        }.toString()
    }

    private fun onEditorLoaded() {
        Log.i("GutenbergView", "EditorLoaded received in native code")
        isEditorLoaded = true
        lastKnownConnectivity?.let { isConnected ->
            if (!isConnected) dispatchConnectivityEvent(false)
        }
        if(!didFireEditorLoaded) {
            // The web editor always starts in visual mode, so restore code
            // editor mode when the host enabled it, including after a reload.
            if (textEditorEnabled) {
                webView.evaluateJavascript("editor.switchEditorMode('text');", null)
            }
            editorDidBecomeAvailableListener?.onEditorAvailable(this)
            this.didFireEditorLoaded = true
            showReadyPhase()

            if (!hasAutofocused && configuration.isNewEmptyPost) {
                hasAutofocused = true

                // Focus the editor content
                webView.evaluateJavascript("editor.focus();", null)

                // Request focus on the WebView and show the soft keyboard
                handler.postDelayed({
                    webView.requestFocus()
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT)
                }, 100)
            }
        }
    }

    /**
     * The editor's error boundary caught an error, so React unmounted the editor
     * and deleted every `window.editor.*` bridge method.
     *
     * Readiness is reset until the editor reloads and emits `onEditorLoaded`
     * again. Without this, calls keep reaching a web view that can no longer
     * answer them.
     */
    private fun onEditorUnavailable() {
        Log.e("GutenbergView", "EditorUnavailable received in native code")
        isEditorLoaded = false
        showEditorCrashPhase()
        // Picks made in an open inserter can no longer reach the editor.
        blockInserterDialog?.dismiss()
        editorDidBecomeUnavailableListener?.onEditorUnavailable(this)
    }

    /**
     * Covers the editor with a notice offering to reload.
     *
     * The web view still shows the editor's error message underneath, so it is
     * covered rather than left showing two competing error states.
     */
    private fun showEditorCrashPhase() {
        showErrorView {
            setActionableState(
                titleResId = R.string.gbk_editor_crashed_title,
                descriptionResId = R.string.gbk_editor_crashed_description,
                actionResId = R.string.gbk_editor_crashed_reload,
                onAction = { reloadEditor() }
            )
        }
    }

    /**
     * Reloads the editor at the user's request, which also lets automatic recovery
     * run again.
     */
    internal fun reloadEditor() {
        hasRecoveredAutomatically = false
        editorRestoreCount = 0
        hasStoppedEditorRestores = false
        loadEditorDocumentAgain()
    }

    /**
     * Loads the editor document again, after it has crashed or another page
     * replaced it.
     *
     * The reloaded editor starts from the content [LatestContentProvider]
     * returns, or from the content it was opened with when there is none.
     * Readiness is reset immediately and restored only once the editor emits
     * `onEditorLoaded` again.
     */
    private fun loadEditorDocumentAgain() {
        val editorUrl = editorUri?.toString() ?: return
        isEditorLoaded = false
        // The reload replaces the page these reads were sent to, so their results
        // may never arrive.
        failPendingTitleAndContentReads()
        handler.post {
            if (isWebViewBlank) {
                loadEditor(dependencies)
            } else {
                showSpinnerPhase()
                // `reload()` would reload whichever page now occupies the frame.
                webView.loadUrl(editorUrl)
            }
        }
    }

    /**
     * The web view's renderer process died, taking the editor with it.
     *
     * Android can't use a web view again once its renderer dies, so it is
     * replaced, and the editor loads in the new one from the content
     * [LatestContentProvider] returns. That happens once: a renderer that dies
     * before the editor loads, or again after an automatic recovery, may die
     * on every load, so the crash notice offers a reload instead of looping.
     */
    private fun onEditorRenderProcessGone(didCrash: Boolean) {
        Log.e(TAG, if (didCrash) "The editor's renderer crashed" else "The system killed the editor's renderer")
        val wasEditorLoaded = isEditorLoaded
        isEditorLoaded = false
        // The dead renderer can never answer these reads.
        failPendingTitleAndContentReads()
        replaceWebView()
        blockInserterDialog?.dismiss()
        reportOpenModalDialogsClosed()
        editorDidBecomeUnavailableListener?.onEditorUnavailable(this)
        if (wasEditorLoaded && !hasRecoveredAutomatically) {
            hasRecoveredAutomatically = true
            loadEditor(dependencies)
        } else {
            showEditorCrashPhase()
        }
    }

    private fun replaceWebView() {
        // A load still in setup would land on the replacement, which is not set up
        // to show the editor. Any recovery loads the editor again.
        editorPageJob?.cancel()
        val deadWebView = webView
        deadWebView.animate().cancel()
        removeView(deadWebView)
        deadWebView.destroy()
        // A file pick still open would answer the dead web view.
        filePathCallback = null

        webView = createWebView()
        addView(webView, 0)
        isWebViewBlank = true
        bridgePage++
    }

    private fun onEditorContentChanged() {
        contentChangeListener?.onContentChanged()
    }

    private fun onEditorHistoryChanged(hasUndo: Boolean, hasRedo: Boolean) {
        historyChangeListener?.onHistoryChanged(hasUndo, hasRedo)
    }

    private fun onEditorSaveAvailabilityChanged(availability: SaveAvailability) {
        saveAvailabilityListener?.onSaveAvailabilityChanged(availability)
    }

    private fun onEditorFeaturedImageChanged(mediaID: Long) {
        featuredImageChangeListener?.onFeaturedImageChanged(mediaID)
    }

    private fun onBlocksChanged(isEmpty: Boolean) {
        if(isEmpty) {
            Log.i("GutenbergView", "BlocksChanged (empty)")
        } else {
            Log.i("GutenbergView", "BlocksChanged (not empty)")
        }
    }

    private fun openMediaLibrary(config: OpenMediaLibraryConfig) {
        // Store contextId to pass back when media is selected
        currentMediaContextId = config.contextId
        openMediaLibraryListener?.onOpenMediaLibrary(config)
    }

    fun setMediaUploadAttachment(media: String) {
        val contextId = currentMediaContextId
        if (contextId == null) {
            Log.e("GutenbergView", "setMediaUploadAttachment called without contextId")
            return
        }

        val escapedContextId = contextId.replace("'", "\\'")
        evaluateIfLoaded("editor.setMediaUploadAttachment($media, '$escapedContextId');")

        currentMediaContextId = null
    }

    private fun insertBlock(blockId: String) {
        evaluateIfLoaded("window.blockInserter?.insertBlock(${JSONObject.quote(blockId)});")
    }

    private fun dismissBlockInserter() {
        evaluateIfLoaded("window.blockInserter?.onClose?.();")
    }

    private fun onEditorExceptionLogged(exception: GutenbergJsException) {
        logJsExceptionListener?.onLogJsException(exception)
    }

    /** Presents the inserter for [payload], or says it can't when the payload couldn't be read. */
    private fun showBlockInserter(payload: BlockInserterPayload?) {
        if (payload == null) {
            Toast.makeText(
                context,
                R.string.gbk_block_inserter_failure,
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        presentBlockInserter(payload)
    }

    private fun presentBlockInserter(payload: BlockInserterPayload) {
        blockInserterDialog?.dismiss()
        val dialog = BlockPickerDialog(
            context = context,
            payload = payload,
            showMediaStrip = configuration.enableInserterMediaStrip,
            onBlockSelected = { block -> insertBlock(block.id) },
        )
        dialog.setOnDismissListener {
            if (blockInserterDialog === dialog) {
                blockInserterDialog = null
            }
            dismissBlockInserter()
        }
        blockInserterDialog = dialog
        dialog.show()
    }

    private fun onAutocompleterTriggered(type: String) {
        autocompleterTriggeredListener?.onAutocompleterTriggered(type)
    }

    private fun onModalDialogOpened(dialogType: String) {
        openModalDialogs.add(dialogType)
        modalDialogStateListener?.onModalDialogOpened(dialogType)
    }

    private fun onModalDialogClosed(dialogType: String) {
        openModalDialogs.remove(dialogType)
        modalDialogStateListener?.onModalDialogClosed(dialogType)
    }

    /** Reports [request] to the host. A failing listener is logged, as diagnostics shouldn't crash the app. */
    @Suppress("TooGenericExceptionCaught") // Hosts build their own requests from these, which can throw anything.
    private fun onNetworkRequest(request: RecordedNetworkRequest) {
        try {
            networkRequestListener?.onNetworkRequest(request)
        } catch (e: Exception) {
            Log.e(TAG, "The host failed to handle a network request: ${e.message}")
        }
    }

    fun resetFilePathCallback() {
        filePathCallback = null
    }

    /**
     * Extracts file URIs from a file picker Intent result.
     *
     * Handles both single file selection (Intent.data) and multiple file selection
     * (Intent.clipData). This is a utility method for processing ActivityResult data
     * from file picker requests.
     *
     * @param data Intent data from file picker result
     * @return Array of selected URIs, or null if no files were selected
     */
    fun extractUrisFromIntent(data: Intent?): Array<Uri?>? {
        return if (data != null) {
            if (data.clipData != null) {
                val clipData = data.clipData!!
                Array(clipData.itemCount) { i -> clipData.getItemAt(i).uri }
            } else if (data.data != null) {
                arrayOf(data.data)
            } else null
        } else null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startNetworkMonitoring()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopNetworkMonitoring()
        isDetached = true
        bridgePage++
        editorPageJob?.cancel()
        uploadServer?.stop()
        uploadServer = null
        clearConfig()
        // Cancel in-flight animations to prevent withEndAction callbacks from
        // firing on detached views.
        progressView.animate().cancel()
        spinnerView.animate().cancel()
        errorView.animate().cancel()
        webView.animate().cancel()
        webView.stopLoading()
        popupWebViews.forEach { it.destroy() }
        popupWebViews.clear()
        contentChangeListener = null
        historyChangeListener = null
        saveAvailabilityListener = null
        featuredImageChangeListener = null
        openMediaLibraryListener = null
        logJsExceptionListener = null
        editorDidBecomeAvailableListener = null
        editorDidBecomeUnavailableListener = null
        editorDidFailToLoadListener = null
        filePathCallback = null
        onFileChooserRequested = null
        autocompleterTriggeredListener = null
        modalDialogStateListener = null
        networkRequestListener = null
        requestInterceptor = DefaultGutenbergRequestInterceptor()
        latestContentProvider = null
        blockInserterDialog?.dismiss()
        blockInserterDialog = null
        // Reads from here on report the editor as not ready. Pending reads are failed
        // only after the handler is cleared, so none loses its error to the clear.
        isEditorLoaded = false
        handler.removeCallbacksAndMessages(null)
        webView.destroy()
        failPendingTitleAndContentReads()
    }

    private fun failPendingTitleAndContentReads() {
        pendingTitleAndContentReads.keys.forEach { read ->
            pendingTitleAndContentReads.remove(read)?.onError(EditorNotReadyException())
        }
    }

    // Network Monitoring

    private fun startNetworkMonitoring() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                availableNetworks.add(network)
                handleConnectivityChange(true)
            }
            override fun onLost(network: Network) {
                availableNetworks.remove(network)
                handleConnectivityChange(availableNetworks.isNotEmpty())
            }
        }
        networkCallback = callback
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        cm.registerNetworkCallback(request, callback)
    }

    private fun stopNetworkMonitoring() {
        try {
            connectivityManager?.let { cm -> networkCallback?.let { cb -> cm.unregisterNetworkCallback(cb) } }
        } catch (e: IllegalArgumentException) {
            Log.w("GutenbergView", "NetworkCallback was not registered: ${e.message}")
        }
        connectivityManager = null
        networkCallback = null
        availableNetworks.clear()
    }

    private fun handleConnectivityChange(isConnected: Boolean) {
        if (lastKnownConnectivity == isConnected) return
        lastKnownConnectivity = isConnected
        if (!isEditorLoaded) return
        handler.post { dispatchConnectivityEvent(isConnected) }
    }

    private fun dispatchConnectivityEvent(isConnected: Boolean) {
        val eventName = if (isConnected) "online" else "offline"
        webView.evaluateJavascript("window.dispatchEvent(new Event('$eventName'));", null)
    }

    companion object {
        private const val TAG = "GutenbergView"

        /**
         * Clears the block inserter's photo-library preferences (rationale
         * rejection + first-prompt tracking). Call from a host-app settings
         * screen if you want users to re-see the rationale after dismissing it.
         *
         * The OS-level photo permission itself is not affected — only the
         * in-app flags. The library's media permissions are declared in the
         * library's manifest and inherited via manifest merging; see
         * docs/integration.md (Android → Manifest Permissions) for the opt-out.
         */
        fun resetBlockPickerPhotoPreferences(context: Context) {
            clearPhotoPreferences(context)
        }

        /** Hosts that are safe to serve assets over HTTP (local development only). */
        private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "10.0.2.2")

        /** Schemes of documents the WebView creates or reads itself, without a server. */
        private val LOCAL_DOCUMENT_SCHEMES = setOf("about", "blob", "data", "file")

        /** How many times the editor reloads over other pages before asking the user to reload. */
        private const val MAX_EDITOR_RESTORES = 3

        /** The empty page that holds the frame once the editor stops reloading. */
        private const val BLANK_PAGE_URL = "about:blank"

        /** Evaluates to the page's origin when it has no bridge, and to null otherwise. */
        @VisibleForTesting
        internal const val MISSING_BRIDGE_CHECK_SCRIPT = "window.editorDelegate ? null : location.origin"

        /**
         * Parses bridge messages one at a time, off the main thread. Tests replace it
         * to parse in place.
         */
        @VisibleForTesting
        internal var bridgeParsingExecutor: Executor = Dispatchers.Default.limitedParallelism(1).asExecutor()

        /** Exposes the bridge to editor pages. Tests replace it, as Robolectric has no WebView provider. */
        @VisibleForTesting
        internal var bridgeRegistrar: EditorBridgeRegistrar = WebViewEditorBridgeRegistrar

        /**
         * Returns [url]'s origin as WebView writes one, `scheme://host[:port]`, with
         * the port only when it isn't the scheme's default. Null when [url] has no
         * scheme or host, as an opaque origin's `null` doesn't.
         */
        internal fun webOrigin(url: String): String? {
            val scheme = Uri.parse(url).scheme?.lowercase() ?: return null
            val authority = originAuthority(url) ?: return null
            return "$scheme://$authority"
        }

        /**
         * Returns [url]'s origin authority: its host, plus its port when that port
         * is not the scheme's default.
         *
         * This deliberately does not use [Uri.authority], which returns whatever the
         * URL was written with. Chromium canonicalizes a URL before it reaches
         * [WebResourceRequest.url], lowercasing the host and dropping a default port
         * and any userinfo, so `https://Example.com:443` arrives as `example.com`.
         * Comparing that against a raw authority of `Example.com:443` would never
         * match — and since
         * `WebViewAssetLoader.PathMatcher` compares authorities exactly, the bundled
         * editor document would not be served at all.
         *
         * Returns null when [url] has no host, leaving the caller to decide a default.
         */
        internal fun originAuthority(url: String): String? {
            val uri = Uri.parse(url)
            val authority = uri.authority ?: return null

            // `Uri` does not parse a bracketed IPv6 literal into `host`/`port`, so
            // fall back to the authority as written. A default port is not stripped
            // in that case, but an IPv6 site URL is not a configuration this
            // supports reaching, and the authority is at least well-formed.
            if (authority.startsWith("[")) return authority

            val host = uri.host?.lowercase() ?: return null
            val defaultPort = if (uri.scheme == "http") 80 else 443
            return if (uri.port != -1 && uri.port != defaultPort) "$host:${uri.port}" else host
        }

        /**
         * Whether [url] is on the local development server at [editorUrl]. Compares
         * host and port so another port on the same host, such as a local WordPress
         * site beside the dev server, isn't treated as the dev server.
         *
         * Returns false when [editorUrl] has no host (unset or missing a scheme), so
         * host-less URLs like `mailto:` never match it.
         */
        internal fun isDevServerUrl(url: Uri, editorUrl: String): Boolean {
            val devServerAuthority = originAuthority(editorUrl) ?: return false
            return url.authority == devServerAuthority
        }

        /**
         * Why the editor document at [url] failed to load, with a hint keyed to
         * [description] (Chromium's `net::ERR_CONNECTION_REFUSED`, or `HTTP 404`)
         * when it is a dev server. Null for the bundled editor, so the view shows
         * its localized text.
         */
        internal fun editorLoadErrorMessage(url: Uri, description: String?, isDevServer: Boolean): String? {
            if (!isDevServer) return null
            val reason = description.orEmpty()
            val hint = when {
                "ERR_CONNECTION_REFUSED" in reason && url.host in DEVICE_LOOPBACK_HOSTS && url.port != -1 ->
                    "Is the dev server running? Start it with \"make serve-dev\". " +
                        "On a physical device, also run \"adb reverse tcp:${url.port} tcp:${url.port}\". " +
                        BUNDLED_EDITOR_HINT
                "ERR_CONNECTION_REFUSED" in reason ->
                    "Is the dev server running? Start it with \"make serve-dev\". $BUNDLED_EDITOR_HINT"
                "ERR_CLEARTEXT_NOT_PERMITTED" in reason ->
                    "Allow cleartext traffic to ${url.host} in the app's network security config."
                UNREACHABLE_HOST_ERRORS.any { it in reason } && url.host == EMULATOR_HOST_ALIAS ->
                    "$EMULATOR_HOST_ALIAS reaches your computer only from the emulator. " +
                        "On a physical device, use your computer's LAN IP address instead. $BUNDLED_EDITOR_HINT"
                UNREACHABLE_HOST_ERRORS.any { it in reason } ->
                    "Check that this device can reach ${url.host}: its IP address, network, and firewall."
                reason.startsWith("HTTP ") ->
                    "Check that GUTENBERG_EDITOR_URL points at the dev server."
                else -> null
            }
            val summary = "Couldn't load the editor from $url (${description ?: "unknown error"})."
            return listOfNotNull(summary, hint).joinToString(" ")
        }

        /** Debug builds load the dev server by default, so name the opt-out where a missing server surfaces. */
        private const val BUNDLED_EDITOR_HINT =
            "To load the bundled editor instead, set an empty GUTENBERG_EDITOR_URL= in local.properties."

        /** Hosts that resolve to the device itself, which reaches the dev machine only through `adb reverse`. */
        private val DEVICE_LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1")

        /** The emulator's alias for the dev machine; a physical device can't reach it. */
        private const val EMULATOR_HOST_ALIAS = "10.0.2.2"

        private val UNREACHABLE_HOST_ERRORS = listOf(
            "ERR_CONNECTION_TIMED_OUT",
            "ERR_CONNECTION_FAILED",
            "ERR_TIMED_OUT",
            "ERR_ADDRESS_UNREACHABLE",
            "ERR_NAME_NOT_RESOLVED",
            "ERR_INTERNET_DISCONNECTED",
            "ERR_NETWORK_CHANGED"
        )

        private const val ASSET_LOADING_TIMEOUT_MS = 5000L

        /**
         * Read/write inactivity timeout for media uploads, matching URLSession's
         * 60s `timeoutIntervalForRequest` default. See [uploadHttpClient].
         */
        private const val UPLOAD_TIMEOUT_SECONDS = 60L

        /** Connection-setup timeout for media uploads — short, to fail fast on an unreachable host. */
        private const val CONNECT_TIMEOUT_SECONDS = 15L

        /** Host the WebView uses to reach the loopback upload server (must match the JS fetch host). */
        private const val LOOPBACK_HOST = "localhost"

        // Warmup state management
        private var warmupHandler: Handler? = null
        private var warmupRunnable: Runnable? = null
        private var warmupWebView: GutenbergView? = null

        /**
         * Clean up warmup resources.
         */
        private fun cleanupWarmup() {
            warmupWebView?.let { view ->
                view.webView.stopLoading()
                view.clearConfig()
                view.webView.destroy()
            }
            warmupWebView = null
            warmupHandler = null
            warmupRunnable = null
        }
    }
}

/**
 * Reported when the editor is read before it has loaded, or after the view is
 * detached.
 */
class EditorNotReadyException : IllegalStateException(
    "The editor is not ready. Wait for onEditorAvailable before calling bridge methods."
)

/**
 * Reported when the editor document at [url] failed to load, for [reason]: a
 * WebView error description such as `net::ERR_FAILED`, or an HTTP status such as
 * `HTTP 404`.
 *
 * [message], which the error view shows, is a hint for a dev server and otherwise
 * null, so the error view falls back to its localized text.
 */
data class EditorDocumentLoadException(
    val url: String,
    val reason: String?,
    override val message: String?
) : Exception()

/**
 * The script `getTitleAndContent` evaluates, shared so tests run exactly what the
 * editor is sent.
 */
@VisibleForTesting
internal fun getTitleAndContentScript(completeComposition: Boolean): String =
    "editor.getTitleAndContent($completeComposition);"

/**
 * Parses the result of `editor.getTitleAndContent`, failing when it cannot be
 * read.
 *
 * Failing rather than returning a partially defaulted pair is the point. A crashed
 * editor leaves `window.editor` an empty object, so the evaluation yields the
 * string `"null"`; substituting `""` for the title there is indistinguishable
 * from the user clearing it, and the host persists it over their own.
 */
@VisibleForTesting
internal fun parseTitleAndContent(
    result: String?,
    originalContent: CharSequence
): Result<Pair<CharSequence, CharSequence>> = try {
    val json = JSONObject(result.orEmpty())
    val title: CharSequence = json.getString("title")
    val updatedContent: CharSequence = json.getString("content")
    Result.success(title to if (json.getBoolean("changed")) updatedContent else originalContent)
} catch (e: JSONException) {
    Log.e("GutenbergView", "Received invalid JSON from editor.getTitleAndContent", e)
    Result.failure(e)
}

data class Media(
    val id: Int,
    val url: String,
    val type: String,
    val caption: String = "",
    val title: String = "",
    val alt: String = "",
    val metadata: Bundle = Bundle()
) {
    companion object {
        private fun convertToType(mimeType: String?): String {
            val isMediaType = { mediaType: MediaType ->
                mimeType?.startsWith(mediaType.name.lowercase(Locale.ROOT)) == true
            }
            val type = when {
                        isMediaType(MediaType.IMAGE) -> MediaType.IMAGE
                        isMediaType(MediaType.VIDEO) -> MediaType.VIDEO
                        else -> MediaType.OTHER
                    }.name.lowercase(Locale.ROOT)
            return type
        }

        @JvmStatic
        fun createMediaUsingMimeType(
            id: Int,
            url: String,
            mimeType: String?,
            caption: String?,
            title: String?,
            alt: String?,
        ): Media {
            val type = convertToType(mimeType)
            return Media(id, url, type, caption ?: "", title ?: "", alt ?: "")
        }
        @JvmStatic
        fun createMediaUsingMimeType(
            id: Int,
            url: String,
            mimeType: String?,
            caption: String?,
            title: String?,
            alt: String?,
            metadata: Bundle = Bundle()
        ): Media {
            val type = convertToType(mimeType)
            return Media(id, url, type, caption ?: "", title ?: "", alt ?: "", metadata)
        }
    }
}

enum class MediaType(var label: String) {
    IMAGE("image"),
    VIDEO("video"),
    MEDIA("media"),
    AUDIO("audio"),
    ANY("any"),
    OTHER("other");

    companion object {
        fun getEnum(value: String): MediaType {
            for (mediaType in entries) {
                if (mediaType.label == value) {
                    return mediaType
                }
            }

            return OTHER
        }
    }
}
