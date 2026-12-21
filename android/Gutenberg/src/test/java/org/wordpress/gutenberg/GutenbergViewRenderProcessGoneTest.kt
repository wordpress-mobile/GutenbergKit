package org.wordpress.gutenberg

import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.RoboCookieManager
import android.webkit.ValueCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.wordpress.gutenberg.model.EditorConfiguration
import org.wordpress.gutenberg.model.EditorDependencies

/** How the editor survives its web view's renderer process dying. */
@RunWith(RobolectricTestRunner::class)
class GutenbergViewRenderProcessGoneTest {

    private val testScope = TestScope()

    private fun siteView() = GutenbergView(
        EditorConfiguration.builder("https://example.com", "https://example.com/wp-json/").build(),
        EditorDependencies.empty,
        testScope,
        RuntimeEnvironment.getApplication()
    ).also { view ->
        // Runs the editor page's setup in place, so idling the main looper
        // finishes each load instead of racing a background thread.
        view.backgroundDispatcher = Dispatchers.Unconfined
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The editor document, mirroring the fallback in `loadEditor`. */
    private val editorUrl = BuildConfig.GUTENBERG_EDITOR_URL
        .ifEmpty { "https://example.com/assets/index.html" }

    private fun loadedSiteView() = siteView().also { view ->
        view.postBridgeMessage("onEditorLoaded")
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun killRenderer(view: GutenbergView): Boolean {
        val detail = mock(RenderProcessGoneDetail::class.java)
        `when`(detail.didCrash()).thenReturn(true)
        val webView = view.editorWebView
        val handled = webView.webViewClient.onRenderProcessGone(webView, detail)
        shadowOf(Looper.getMainLooper()).idle()
        return handled
    }

    @Test
    fun `a renderer death is handled so the app survives it`() {
        val view = loadedSiteView()

        assertTrue("an unhandled renderer death kills the app", killRenderer(view))
    }

    @Test
    fun `a renderer death replaces the web view`() {
        val view = loadedSiteView()
        val deadWebView = view.editorWebView

        killRenderer(view)

        assertNotSame("a web view can't be used once its renderer dies", deadWebView, view.editorWebView)
        assertNull("the dead web view leaves the hierarchy", deadWebView.parent)
        assertSame(view, view.editorWebView.parent)
        assertEquals("the new web view stays behind the overlays", 0, view.indexOfChild(view.editorWebView))
    }

    @Test
    fun `a renderer death fails reads waiting on the dead renderer`() {
        val view = loadedSiteView()
        val callback = RecordingTitleAndContentCallback()
        // Robolectric's shadow WebView never invokes the ValueCallback, like a
        // renderer that dies before it answers.
        view.getTitleAndContent("original content", callback)
        shadowOf(Looper.getMainLooper()).idle()

        killRenderer(view)

        assertTrue("the host is told the editor is not ready", callback.errors.single() is EditorNotReadyException)
    }

    @Test
    fun `a renderer death tells the host the editor is unavailable`() {
        val view = loadedSiteView()
        var unavailable = false
        view.setEditorDidBecomeUnavailable { unavailable = true }

        killRenderer(view)

        assertTrue(unavailable)
    }

    @Test
    fun `a renderer death reports the editor's open dialogs closed`() {
        val view = loadedSiteView()
        val closed = mutableListOf<String>()
        view.setModalDialogStateListener(object : GutenbergView.ModalDialogStateListener {
            override fun onModalDialogOpened(dialogType: String) = Unit

            override fun onModalDialogClosed(dialogType: String) {
                closed += dialogType
            }
        })
        view.postBridgeMessage("onModalDialogOpened", "dialogType" to "block-inspector")
        view.postBridgeMessage("onModalDialogOpened", "dialogType" to "block-inserter")
        view.postBridgeMessage("onModalDialogClosed", "dialogType" to "block-inserter")
        shadowOf(Looper.getMainLooper()).idle()
        closed.clear()

        killRenderer(view)

        assertEquals("the host would keep its navigation disabled", listOf("block-inspector"), closed)
    }

    @Test
    fun `a renderer death after the editor loaded loads it again`() {
        val view = loadedSiteView()

        killRenderer(view)

        assertEquals(editorUrl, shadowOf(view.editorWebView).lastLoadedUrl)
        assertEquals(View.VISIBLE, view.editorWebView.visibility)
    }

    @Test
    fun `a renderer death before the editor loaded offers a reload instead of looping`() {
        val view = siteView()

        killRenderer(view)

        assertNull("loading again may kill the renderer again", shadowOf(view.editorWebView).lastLoadedUrl)
        assertEquals("the crash notice covers the editor", View.INVISIBLE, view.editorWebView.visibility)

        view.reloadEditor()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("the blank web view has no page to reload", editorUrl, shadowOf(view.editorWebView).lastLoadedUrl)
    }

    // Web views in one app share a renderer, so another web view's renderer dying
    // reaches the editor's before its first page loads.
    @Test
    fun `a renderer death during the editor's setup stops that setup loading the editor`() {
        val view = GutenbergView(
            EditorConfiguration.builder("https://example.com", "https://example.com/wp-json/").build(),
            EditorDependencies.empty,
            testScope,
            RuntimeEnvironment.getApplication()
        ).also { view ->
            // Holds the setup until the test scheduler runs it.
            view.backgroundDispatcher = StandardTestDispatcher(testScope.testScheduler)
            shadowOf(Looper.getMainLooper()).idle()
        }

        killRenderer(view)
        testScope.testScheduler.advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("the setup would load the editor behind the crash notice", shadowOf(view.editorWebView).lastLoadedUrl)
    }

    @Test
    @Config(shadows = [ShadowHoldingCookieManager::class])
    fun `a renderer death while cookies clear stops the editor loading`() {
        val view = siteView()

        killRenderer(view)
        // Clearing cookies finishes later on a device, unlike Robolectric's default.
        ShadowHoldingCookieManager.manager.finishRemoval()
        testScope.testScheduler.advanceUntilIdle()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("the editor would load behind the crash notice", shadowOf(view.editorWebView).lastLoadedUrl)
    }

    @Test
    fun `a renderer death after an automatic recovery offers a reload instead of looping`() {
        val view = loadedSiteView()
        killRenderer(view)
        view.postBridgeMessage("onEditorLoaded")
        shadowOf(Looper.getMainLooper()).idle()

        killRenderer(view)

        assertNull("content that kills the renderer once loaded would reload forever", shadowOf(view.editorWebView).lastLoadedUrl)
        assertEquals("the crash notice covers the editor", View.INVISIBLE, view.editorWebView.visibility)
    }

    @Test
    fun `an automatic reload over a replacing page does not allow another automatic recovery`() {
        val view = loadedSiteView()
        killRenderer(view)
        view.postBridgeMessage("onEditorLoaded")
        shadowOf(Looper.getMainLooper()).idle()

        val webView = view.editorWebView
        webView.webViewClient.onPageStarted(webView, "https://example.com/a-page/", null)
        shadowOf(Looper.getMainLooper()).idle()
        view.postBridgeMessage("onEditorLoaded")
        shadowOf(Looper.getMainLooper()).idle()
        killRenderer(view)

        assertNull("only the user's reload allows another recovery", shadowOf(view.editorWebView).lastLoadedUrl)
    }

    @Test
    fun `reloading from the crash notice allows another automatic recovery`() {
        val view = loadedSiteView()
        killRenderer(view)
        view.postBridgeMessage("onEditorLoaded")
        shadowOf(Looper.getMainLooper()).idle()
        killRenderer(view)

        view.reloadEditor()
        shadowOf(Looper.getMainLooper()).idle()
        view.postBridgeMessage("onEditorLoaded")
        shadowOf(Looper.getMainLooper()).idle()
        killRenderer(view)

        assertEquals(editorUrl, shadowOf(view.editorWebView).lastLoadedUrl)
    }

    /** A cookie manager that holds `removeAllCookies` callbacks until told to finish. */
    // Robolectric instantiates shadows, so this can't be an `object`.
    @Suppress("UtilityClassWithPublicConstructor")
    @Implements(CookieManager::class)
    class ShadowHoldingCookieManager {
        companion object {
            val manager = HoldingCookieManager()

            @JvmStatic
            @Implementation
            fun getInstance(): CookieManager = manager
        }
    }

    class HoldingCookieManager : RoboCookieManager() {
        private val pendingRemovals = mutableListOf<ValueCallback<Boolean>?>()

        override fun removeAllCookies(callback: ValueCallback<Boolean>?) {
            pendingRemovals += callback
        }

        fun finishRemoval() {
            pendingRemovals.toList().also { pendingRemovals.clear() }.forEach { it?.onReceiveValue(true) }
        }
    }

    private class RecordingTitleAndContentCallback : GutenbergView.TitleAndContentCallback {
        val errors = mutableListOf<Throwable>()

        override fun onResult(title: CharSequence, content: CharSequence) = Unit

        override fun onError(error: Throwable) {
            errors += error
        }
    }
}
