package com.example.gutenbergkit

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.example.gutenbergkit.ui.theme.AppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.EditorDocumentLoadException
import org.wordpress.gutenberg.EditorHTTPClientError
import org.wordpress.gutenberg.GutenbergView
import org.wordpress.gutenberg.RecordedNetworkRequest
import org.wordpress.gutenberg.model.EditorDependencies
import org.wordpress.gutenberg.model.EditorDependenciesSerializer
import rs.wordpress.api.kotlin.WpRequestResult
import uniffi.wp_api.PostEndpointType
import uniffi.wp_api.PostUpdateParams
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// Throws from the selector the editor reads to choose between the visual and
// code editors, so the crash reaches the editor's error boundary in either mode
// rather than a single block's.
private const val TRIGGER_EDITOR_CRASH_SCRIPT = """
    (() => {
        const editor = wp.data.select('core/editor');
        editor.getEditorMode = () => {
            throw new Error('Editor crash triggered from the demo app');
        };
        wp.data.dispatch('core/editor').updateEditorSettings({});
    })();
"""

class EditorActivity : ComponentActivity() {

    companion object {
        const val EXTRA_DEPENDENCIES_PATH = "dependencies_path"
        const val EXTRA_ACCOUNT_ID = "account_id"
        const val EXTRA_ENABLE_NATIVE_MEDIA_UPLOAD = "enable_native_media_upload"
    }

    private var gutenbergView: GutenbergView? = null
    private lateinit var filePickerLauncher: ActivityResultLauncher<Intent>
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Register file picker launcher before setContent
        filePickerLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) { result ->
            val uris = gutenbergView?.extractUrisFromIntent(result.data)
            gutenbergView?.filePathCallback?.onReceiveValue(uris)
            gutenbergView?.resetFilePathCallback()
        }

        if (0 != (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        // Get the configuration from the intent
        val configuration =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(
                    MainActivity.EXTRA_CONFIGURATION,
                    EditorConfiguration::class.java
                )
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra<EditorConfiguration>(MainActivity.EXTRA_CONFIGURATION)
            } ?: EditorConfiguration.bundled()

        // The dependencies blob is on disk; deserialize it off the main thread
        // and feed the editor once it's ready.
        val dependenciesLoad = loadDependenciesFromIntent()

        // Optional account ID for REST API persistence (set when launched from PostsListActivity)
        val accountId = intent.getLongExtra(EXTRA_ACCOUNT_ID, -1L).takeIf { it >= 0 }?.toULong()

        val enableNativeMediaUpload = intent.getBooleanExtra(EXTRA_ENABLE_NATIVE_MEDIA_UPLOAD, true)

        setContent {
            AppTheme {
                when (val load = dependenciesLoad.value) {
                    is DependenciesLoad.Loading -> DependenciesLoadingScreen()
                    is DependenciesLoad.Ready -> EditorScreen(
                        configuration = configuration,
                        dependencies = load.dependencies,
                        accountId = accountId,
                        enableNativeMediaUpload = enableNativeMediaUpload,
                        coroutineScope =  this.lifecycleScope,
                        onClose = { finish() },
                        onGutenbergViewCreated = { view ->
                            gutenbergView = view
                            setupFileChooserListener(view)
                        }
                    )
                }
            }
        }
    }

    private sealed interface DependenciesLoad {
        data object Loading : DependenciesLoad
        data class Ready(val dependencies: EditorDependencies?) : DependenciesLoad
    }

    /**
     * Reads [EditorDependencies] from the intent's [EXTRA_DEPENDENCIES_PATH]
     * off the main thread. Returns a state holder that flips from
     * [DependenciesLoad.Loading] to [DependenciesLoad.Ready]. When no path was
     * provided, starts in [DependenciesLoad.Ready] with null dependencies (the
     * editor will load from the network).
     */
    private fun loadDependenciesFromIntent(): MutableState<DependenciesLoad> {
        val path = intent.getStringExtra(EXTRA_DEPENDENCIES_PATH)
        val state = mutableStateOf<DependenciesLoad>(
            if (path == null) DependenciesLoad.Ready(null) else DependenciesLoad.Loading
        )
        if (path != null) {
            lifecycleScope.launch {
                val deps = withContext(Dispatchers.IO) {
                    EditorDependenciesSerializer.readFromDisk(path)
                }
                // readFromDisk deletes the file after reading, so a recreated
                // activity or a reused path gets null. The editor then loads
                // from the network.
                state.value = DependenciesLoad.Ready(deps)
            }
        }
        return state
    }

    private fun setupFileChooserListener(view: GutenbergView) {
        view.setOnFileChooserRequestedListener { intent, _ ->
            filePickerLauncher.launch(intent)
        }
    }
}

@Composable
private fun DependenciesLoadingScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    configuration: EditorConfiguration,
    dependencies: EditorDependencies? = null,
    accountId: ULong? = null,
    enableNativeMediaUpload: Boolean = true,
    coroutineScope: CoroutineScope,
    onClose: () -> Unit,
    onGutenbergViewCreated: (GutenbergView) -> Unit = {}
) {
    var showMenu by remember { mutableStateOf(false) }
    var isModalDialogOpen by remember { mutableStateOf(false) }
    var hasUndoState by remember { mutableStateOf(false) }
    var hasRedoState by remember { mutableStateOf(false) }
    var isCodeEditorEnabled by remember { mutableStateOf(false) }
    var isEditorAvailable by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    // Whether the editor has locked saving, e.g. while a media upload is in progress.
    var isSavingLocked by remember { mutableStateOf(false) }
    var gutenbergViewRef by remember { mutableStateOf<GutenbergView?>(null) }
    val openedContent = GutenbergView.LatestContent(configuration.title, configuration.content)
    // The newest content read from the editor, held in memory as a host app's
    // autosave would. A read with no changes since the previous one returns the
    // `originalContent` it is given, so pass this rather than the configuration's.
    var latestContent by remember { mutableStateOf(openedContent) }
    // The content most recently persisted via Save.
    var savedContent by remember { mutableStateOf(openedContent) }
    val saveScope = rememberCoroutineScope()
    val context = LocalContext.current

    val hasChanges = latestContent != savedContent
    val canSave = isEditorAvailable && !isSaving && !isSavingLocked && accountId != null && configuration.postId != null && hasChanges

    BackHandler(enabled = isModalDialogOpen) {
        gutenbergViewRef?.dismissTopModal()
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        topBar = {
            TopAppBar(
                title = { },
                navigationIcon = {
                    IconButton(
                        onClick = onClose,
                        enabled = !isModalDialogOpen
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.close)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { gutenbergViewRef?.undo() },
                        enabled = isEditorAvailable && hasUndoState && !isModalDialogOpen
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Undo,
                            contentDescription = stringResource(R.string.undo)
                        )
                    }
                    IconButton(
                        onClick = { gutenbergViewRef?.redo() },
                        enabled = isEditorAvailable && hasRedoState && !isModalDialogOpen
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Redo,
                            contentDescription = stringResource(R.string.redo)
                        )
                    }
                    TextButton(
                        onClick = {
                            val view = gutenbergViewRef ?: return@TextButton
                            val postId = configuration.postId
                            if (accountId == null || postId == null) return@TextButton
                            isSaving = true
                            saveScope.launch {
                                try {
                                    var readContent = latestContent
                                    val errorMessage = persistPost(
                                        context = context,
                                        view = view,
                                        configuration = configuration,
                                        accountId = accountId,
                                        postId = postId,
                                        originalContent = latestContent.content,
                                        onRead = {
                                            latestContent = it
                                            readContent = it
                                        }
                                    )
                                    if (errorMessage != null) {
                                        Toast.makeText(context, errorMessage, Toast.LENGTH_LONG).show()
                                    } else {
                                        savedContent = readContent
                                    }
                                } finally {
                                    isSaving = false
                                }
                            }
                        },
                        enabled = canSave && !isModalDialogOpen
                    ) {
                        Text(stringResource(R.string.save))
                    }

                    // Overflow menu button and dropdown in Box for proper anchoring
                    Box {
                        IconButton(
                            onClick = { showMenu = true },
                            enabled = isEditorAvailable && !isModalDialogOpen
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.more_options)
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(if (isCodeEditorEnabled) R.string.visual_editor else R.string.code_editor)) },
                                onClick = {
                                    isCodeEditorEnabled = !isCodeEditorEnabled
                                    gutenbergViewRef?.textEditorEnabled = isCodeEditorEnabled
                                    showMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.trigger_editor_crash)) },
                                onClick = {
                                    gutenbergViewRef?.editorWebView?.evaluateJavascript(
                                        TRIGGER_EDITOR_CRASH_SCRIPT,
                                        null
                                    )
                                    showMenu = false
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        AndroidView(
            factory = { context ->
                GutenbergView(
                    configuration = configuration,
                    dependencies = dependencies,
                    coroutineScope = coroutineScope,
                    context = context
                ).apply {
                    // Explicitly set layoutParams to MATCH_PARENT to ensure proper
                    // viewport dimension communication to the WebView for CSS units.
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )

                    gutenbergViewRef = this
                    setEditorDidBecomeAvailable { isEditorAvailable = true }
                    setEditorDidBecomeUnavailable {
                        isEditorAvailable = false
                        // The crashed editor's save lock no longer applies.
                        isSavingLocked = false
                    }
                    setEditorDidFailToLoad { _, error -> logEditorLoadFailure(error) }
                    setSaveAvailabilityListener { availability ->
                        isSavingLocked = availability.isSavingLocked
                    }
                    setModalDialogStateListener(object : GutenbergView.ModalDialogStateListener {
                        override fun onModalDialogOpened(dialogType: String) {
                            isModalDialogOpen = true
                        }

                        override fun onModalDialogClosed(dialogType: String) {
                            isModalDialogOpen = false
                        }
                    })
                    setHistoryChangeListener(object : GutenbergView.HistoryChangeListener {
                        override fun onHistoryChanged(hasUndo: Boolean, hasRedo: Boolean) {
                            hasUndoState = hasUndo
                            hasRedoState = hasRedo
                        }
                    })
                    setNetworkRequestListener(object : GutenbergView.NetworkRequestListener {
                        override fun onNetworkRequest(request: RecordedNetworkRequest) {
                            Log.d("EditorActivity", "Network Request: ${request.method} ${request.url}")
                            Log.d("EditorActivity", "   Status: ${request.status} ${request.statusText}, Duration: ${request.duration}ms")

                            // Log request headers
                            if (request.requestHeaders.isNotEmpty()) {
                                Log.d("EditorActivity", "   Request Headers:")
                                request.requestHeaders.toSortedMap().forEach { (key, value) ->
                                    Log.d("EditorActivity", "      $key: $value")
                                }
                            }

                            request.requestBody?.let {
                                Log.d("EditorActivity", "   Request Body: ${it.take(200)}...")
                            }

                            // Log response headers
                            if (request.responseHeaders.isNotEmpty()) {
                                Log.d("EditorActivity", "   Response Headers:")
                                request.responseHeaders.toSortedMap().forEach { (key, value) ->
                                    Log.d("EditorActivity", "      $key: $value")
                                }
                            }

                            request.responseBody?.let {
                                Log.d("EditorActivity", "   Response Body: ${it.take(200)}...")
                            }
                        }
                    })
                    setAutocompleterTriggeredListener(object : GutenbergView.AutocompleterTriggeredListener {
                        override fun onAutocompleterTriggered(type: String) {
                            val suggestions = when (type) {
                                "at-symbol" -> arrayOf("alice", "bob", "charlie")
                                "plus-symbol" -> arrayOf("photoblog", "traveldiaries", "dailydev")
                                else -> return
                            }
                            AlertDialog.Builder(context)
                                .setTitle("Select a suggestion")
                                .setItems(suggestions) { _, which ->
                                    appendTextAtCursor(suggestions[which] + " ")
                                }
                                .setNegativeButton("Cancel", null)
                                .show()
                        }
                    })
                    // Mirror a host app's autosave: keep the latest content in memory so
                    // Save reflects unsaved changes and an editor reload restores them.
                    setContentChangeListener(object : GutenbergView.ContentChangeListener {
                        override fun onContentChanged() {
                            // Called on the JavaScript bridge thread.
                            post {
                                getTitleAndContent(
                                    originalContent = latestContent.content,
                                    callback = object : GutenbergView.TitleAndContentCallback {
                                        override fun onResult(title: CharSequence, content: CharSequence) {
                                            latestContent = GutenbergView.LatestContent(
                                                title = title.toString(),
                                                content = content.toString()
                                            )
                                        }

                                        override fun onError(error: Throwable) {
                                            Log.e("EditorActivity", "Failed to read the editor content", error)
                                        }
                                    }
                                )
                            }
                        }
                    })
                    setLatestContentProvider(object : GutenbergView.LatestContentProvider {
                        override fun getLatestContent(): GutenbergView.LatestContent? {
                            return latestContent
                        }
                    })
                    setOpenMediaLibraryListener(object : GutenbergView.OpenMediaLibraryListener {
                        override fun onOpenMediaLibrary(config: GutenbergView.OpenMediaLibraryConfig) {
                            val mediaJson = SampleMediaLibrary.mediaJson(config)
                            if (mediaJson == null) {
                                Toast.makeText(context, "No sample media for this type", Toast.LENGTH_SHORT).show()
                                return
                            }
                            // The standalone editor saves nothing, so only site editors need the warning.
                            if (configuration.enableOfflineMode) {
                                setMediaUploadAttachment(mediaJson)
                                return
                            }
                            val siteName = Uri.parse(configuration.siteURL).host ?: "your site"
                            AlertDialog.Builder(context)
                                .setTitle("Demo Media Library")
                                .setMessage(SampleMediaLibrary.siteWarning(siteName))
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Insert Samples") { _, _ ->
                                    setMediaUploadAttachment(mediaJson)
                                }
                                .show()
                        }
                    })
                    if (enableNativeMediaUpload) {
                        mediaProcessor = DemoMediaProcessor()
                    }
                    onGutenbergViewCreated(this)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        )
    }
}

/**
 * Reads the latest title/content from the editor and PUTs it to the WordPress REST API.
 */
private suspend fun persistPost(
    context: Context,
    view: GutenbergView,
    configuration: EditorConfiguration,
    accountId: ULong,
    postId: UInt,
    originalContent: CharSequence,
    onRead: (GutenbergView.LatestContent) -> Unit
): String? {
    return try {
        val titleAndContent = suspendCancellableCoroutine<Pair<CharSequence, CharSequence>> { cont ->
            view.getTitleAndContent(
                originalContent = originalContent,
                callback = object : GutenbergView.TitleAndContentCallback {
                    override fun onResult(title: CharSequence, content: CharSequence) {
                        if (cont.isActive) cont.resume(title to content)
                    }

                    override fun onError(error: Throwable) {
                        if (cont.isActive) {
                            cont.resumeWithException(
                                IllegalStateException("Could not read the editor content", error)
                            )
                        }
                    }
                }
            )
        }
        onRead(
            GutenbergView.LatestContent(
                title = titleAndContent.first.toString(),
                content = titleAndContent.second.toString()
            )
        )

        val app = context.applicationContext as GutenbergKitApplication
        val account = app.findAccount(accountId) ?: error("Account not found")
        val client = app.createApiClient(account)

        val endpointType = when (configuration.postType.postType) {
            "page" -> PostEndpointType.Pages
            "post" -> PostEndpointType.Posts
            else -> PostEndpointType.Custom(configuration.postType.restBase)
        }

        val params = PostUpdateParams(
            title = titleAndContent.first.toString(),
            content = titleAndContent.second.toString(),
            meta = null
        )

        val result = client.request { builder ->
            builder.posts().update(
                postEndpointType = endpointType,
                postId = postId.toLong(),
                params = params
            )
        }

        when (result) {
            is WpRequestResult.Success -> {
                Log.i("EditorActivity", "Post $postId persisted via REST API")
                null
            }
            else -> {
                Log.e("EditorActivity", "Failed to persist post $postId: $result")
                context.getString(R.string.save_failed_generic)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e("EditorActivity", "Failed to persist post $postId", e)
        context.getString(R.string.save_failed_with_reason, e.message ?: "unknown error")
    }
}

/** Logs why the editor failed to load, including the failed request's URL, which the error view leaves out. */
private fun logEditorLoadFailure(error: Throwable) {
    val url = when (error) {
        is EditorHTTPClientError -> error.url
        is EditorDocumentLoadException -> error.url
        else -> null
    }
    Log.e("EditorActivity", "Editor failed to load${url?.let { " requesting $it" }.orEmpty()}", error)
}
