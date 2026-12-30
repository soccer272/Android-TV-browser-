package tv.couchbrowser.web

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.graphics.createBitmap
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONException
import org.json.JSONObject
import tv.couchbrowser.data.Settings
import tv.couchbrowser.filter.Domains
import tv.couchbrowser.filter.FilterRepository
import tv.couchbrowser.filter.Types
import tv.couchbrowser.nav.HomeGate
import tv.couchbrowser.nav.HomeNetwork
import tv.couchbrowser.nav.Navigation
import tv.couchbrowser.nav.NavigationPolicy
import tv.couchbrowser.nav.Verdict
import tv.couchbrowser.sniff.DetectedStream
import tv.couchbrowser.sniff.StreamFinder
import tv.couchbrowser.sniff.StreamKind

/** A WebView with blocking, navigation control and stream finding attached. Use on the main thread. */
class BrowserEngine(
    private val context: Context,
    private val filters: FilterRepository,
    private val settings: Settings,
    private val screen: Screen,
) {
    interface Screen {
        fun onPageChanged()
        fun onProgress(percent: Int)
        fun onBlocked(count: Int)
        fun onStream(stream: DetectedStream?)
        fun onStoppedNavigation(url: String)
        fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback)
        fun onExitFullscreen()
        fun onPageCrashed(url: String?)
    }

    private val main = Handler(Looper.getMainLooper())
    private val finder = StreamFinder()
    private val responses = BlockedResponses(context.assets)
    private val policy = NavigationPolicy(
        isAdDestination = { url, from -> filters.engineNow().isAdDestination(url, from) },
        now = SystemClock::elapsedRealtime,
    )

    // Read by WebView's network threads.
    @Volatile private var pageUrl: String? = null
    @Volatile private var shieldsOn = true

    @Volatile private var lastPress = 0L
    private val home = HomeGate(now = SystemClock::elapsedRealtime)

    private var blocked = 0
    private var userAgent = ""
    private var dialogs = 0
    private var clearing = false

    val currentUrl: String? get() = pageUrl
    val title: String? get() = webView.title
    val webView: WebView = createWebView()

    /** For an address that the person chose: typed, bookmarked, or opened from another app. */
    fun open(url: String) {
        home.onPersonOpens(Domains.hostOf(url))
        openFromPage(url)
    }

    /** For an address that a page came up with, even if the person agreed to it. It may not lead into the home. */
    fun openFromPage(url: String) {
        if (!NavigationPolicy.isWeb(url)) return
        clearing = false
        policy.onUserNavigation()
        webView.loadUrl(url)
    }

    fun toggleShields() {
        val site = pageUrl?.let(Domains::hostOf)?.let(Domains::siteOf) ?: return
        settings.setShields(site, !shieldsOn)
        shieldsOn = !shieldsOn
        webView.reload()
    }

    val shields: Boolean get() = shieldsOn

    /** Forgets cookies, site storage, cached files and history. The page goes first, or it could write them again. */
    fun clearData() {
        clearing = true
        webView.stopLoading()
        webView.loadUrl(BLANK)
    }

    private fun finishClearing() {
        clearing = false
        settings.forgetSites()
        CookieManager.getInstance().run {
            removeAllCookies(null)
            flush()
        }
        WebStorage.getInstance().deleteAllData()
        webView.clearCache(true)
        webView.clearHistory()
        webView.clearFormData()
    }

    fun destroy() {
        main.removeCallbacksAndMessages(null)
        webView.stopLoading()
        webView.destroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView = WebView(context).apply {
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        WebView.setWebContentsDebuggingEnabled(debuggable)
        setBackgroundColor(android.graphics.Color.BLACK)
        setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        with(this.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            // With this on, a new window arrives in onCreateWindow. With it off it would replace the page.
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = false
            // Android's own rule refuses sites that start the video a moment after the press, so people would have to
            // press twice. guard.js applies the milder rule of desktop Chrome instead.
            mediaPlaybackRequiresUserGesture = !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            setGeolocationEnabled(false)
            userAgentString = desktopUserAgent(userAgentString)
            userAgent = userAgentString
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        hideMobileHints(this)
        webViewClient = Client()
        webChromeClient = Chrome()
        rememberPresses(this)
        attachGuard(this)
        attachServiceWorkers()
    }

    /** The app's own record of real key and touch input, which a page can't forge. */
    @SuppressLint("ClickableViewAccessibility") // Only looks at the event. The WebView still handles the click.
    private fun rememberPresses(view: WebView) {
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) notePress()
            false
        }
        view.setOnKeyListener { _, code, event ->
            val press = code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER
            if (press && event.action == KeyEvent.ACTION_DOWN) notePress()
            false
        }
    }

    /** Desktop Chrome on Linux, with the real engine version so that sites don't see a mismatch. */
    private fun desktopUserAgent(mobile: String): String {
        val version = Regex("Chrome/([0-9.]+)").find(mobile)?.groupValues?.get(1) ?: "140.0.0.0"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version Safari/537.36"
    }

    private fun hideMobileHints(view: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        val hints = UserAgentMetadata.Builder(WebSettingsCompat.getUserAgentMetadata(view.settings))
            .setMobile(false).setPlatform("Linux").setPlatformVersion("").setModel("").setArchitecture("x86")
            .build()
        WebSettingsCompat.setUserAgentMetadata(view.settings, hints)
    }

    private fun attachGuard(view: WebView) {
        val everywhere = setOf("*")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(view, "couchGuard", everywhere) { _, message, origin, isMainFrame, _ ->
                onGuardMessage(message, origin, isMainFrame)
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val script = context.assets.open("js/guard.js").bufferedReader().use { it.readText() }
            WebViewCompat.addDocumentStartJavaScript(view, script, everywhere)
        }
    }

    private fun attachServiceWorkers() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)) return
        ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : ServiceWorkerClientCompat() {
            override fun shouldInterceptRequest(request: WebResourceRequest) = intercept(request)
        })
    }

    /** Anything a page sends is untrusted: these messages can only add a hint, never skip the ad check. */
    private fun onGuardMessage(message: WebMessageCompat, origin: Uri, isMainFrame: Boolean) {
        val text = message.data ?: return
        // Real messages are flat and short. Deep nesting would overflow the parser's stack.
        if (text.length > MAX_MESSAGE || text.count { it == '{' || it == '[' } > MAX_BRACKETS) return
        val data = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return
        }
        val url = data.optString("url")
        when (data.optString("type")) {
            "trap" -> countBlocked()
            "link" -> if (isMainFrame && justPressed() && NavigationPolicy.isPlainWeb(url)) policy.onLinkPressed(url)
            "popup" -> onPopup(url, openSameSite = false)
            "form" -> if (isMainFrame && justPressed() && NavigationPolicy.isPlainWeb(url)) policy.onFormPressed(url)
            "manifest" -> {
                val kind = StreamKind.entries.firstOrNull { it.name == data.optString("kind") } ?: return
                if (!NavigationPolicy.isPlainWeb(url) || Domains.hostOf(url)?.let(home::allowsStream) != true) return
                // The origin comes from WebView, so a page can't pretend to be another site.
                if (finder.onManifest(url, kind, data.optBoolean("master"), origin.toString(), userAgent)) showStream()
            }
        }
    }

    private fun onPopup(url: String, openSameSite: Boolean) {
        // Without a press there is nothing to offer: no notice either, or pages could put one up as bait.
        if (!NavigationPolicy.isPlainWeb(url) || !justPressed()) return countBlocked()
        val sameSite = Domains.sameSite(Domains.hostOf(url), pageUrl?.let(Domains::hostOf))
        if (sameSite && !openSameSite) return countBlocked()
        when (policy.decide(Navigation(url, pageUrl, isRedirect = false, shieldsOn = shieldsOn))) {
            Verdict.ALLOW -> webView.loadUrl(url)
            Verdict.BLOCK_UNREQUESTED -> stopped(url)
            Verdict.BLOCK_AD, Verdict.BLOCK_SCHEME -> countBlocked()
        }
    }

    private fun showStream() = screen.onStream(finder.best()?.copy(pageUrl = pageUrl))

    private fun notePress() {
        lastPress = SystemClock.elapsedRealtime()
    }

    private fun justPressed() = SystemClock.elapsedRealtime() - lastPress < PRESS_MS

    /**
     * WebView asks nobody before it sends a form to another site, so that is decided here. "No content" makes
     * the browser stay on the page it is on.
     */
    private fun interceptPage(request: WebResourceRequest, url: String): WebResourceResponse? {
        if (request.method != "GET") {
            val verdict = policy.decide(Navigation(url, pageUrl, isRedirect = false, isForm = true, shieldsOn = shieldsOn))
            if (verdict != Verdict.ALLOW) {
                main.post { countBlocked() }
                return responses.stay()
            }
        }
        if (Domains.hostOf(url)?.let(home::allowsPage) == true) return null
        main.post { countBlocked() }
        return responses.stay()
    }

    private fun stopped(url: String) {
        countBlocked()
        screen.onStoppedNavigation(url)
    }

    private fun countBlocked() {
        blocked++
        screen.onBlocked(blocked)
    }

    /** Runs on a network thread for every request of every frame. Returns null to let it through. */
    private fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (!NavigationPolicy.isWeb(url)) return null
        if (request.isForMainFrame) return interceptPage(request, url)
        var headers = request.requestHeaders.orEmpty()
        val host = Domains.hostOf(url)
        if (host == null || !home.allowsRequest(host, headers.ignoringCase("Referer"), headers.ignoringCase("Origin"))) {
            main.post { countBlocked() }
            return responses.forRequest(url, Types.OTHER)
        }
        if (shieldsOn) {
            val initiator = headers.ignoringCase("Referer")?.let(Domains::hostOf) ?: pageUrl?.let(Domains::hostOf)
            val types = Types.infer(url, headers.ignoringCase("Accept"), headers.ignoringCase("Sec-Fetch-Dest"))
            if (filters.engine().shouldBlock(url, types, initiator)) {
                main.post { countBlocked() }
                return responses.forRequest(url, types)
            }
        }
        if (headers.ignoringCase("User-Agent") == null) headers = headers + ("User-Agent" to userAgent)
        if (finder.onRequest(url, headers)) main.post(::showStream)
        return null
    }

    private fun Map<String, String>.ignoringCase(name: String): String? =
        this[name] ?: entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = intercept(request)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (!request.isForMainFrame) {
                val harmless = NavigationPolicy.isWeb(url) || request.url.scheme in setOf("about", "blob", "data")
                if (!harmless) countBlocked()
                return !harmless
            }
            val local = Domains.hostOf(url)?.takeIf(HomeNetwork::isLocal)
            if (request.isRedirect && local != null) {
                // Form posts and jumps to a device are judged by interceptPage, but redirects only pass here.
                return !home.allowsRedirect(local).also { if (!it) stopped(url) }
            }
            return when (policy.decide(Navigation(url, pageUrl, isRedirect = request.isRedirect, shieldsOn = shieldsOn))) {
                Verdict.ALLOW -> false
                Verdict.BLOCK_UNREQUESTED -> true.also { stopped(url) }
                Verdict.BLOCK_AD, Verdict.BLOCK_SCHEME -> true.also { countBlocked() }
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            val host = Domains.hostOf(url)
            pageUrl = url.takeIf { it != BLANK }
            home.onPageShown(host)
            dialogs = 0
            shieldsOn = settings.shieldsOn(host?.let(Domains::siteOf))
            blocked = 0
            finder.reset()
            screen.onStream(null)
            screen.onPageChanged()
            if (shieldsOn && host != null) hideAds(view, host)
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
            pageUrl = url.takeIf { it != BLANK }
            screen.onPageChanged()
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (clearing && url == BLANK) finishClearing()
            screen.onPageChanged()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            screen.onPageCrashed(pageUrl)
            return true
        }
    }

    private fun hideAds(view: WebView, host: String) {
        val selectors = filters.engineNow().hiddenSelectors(host)
        if (selectors.isEmpty()) return
        // One rule per selector: a single selector the engine doesn't know would void a combined rule.
        val css = selectors.joinToString("\n") { "$it{display:none!important}" }
        view.evaluateJavascript(
            "(()=>{const s=document.createElement('style');s.textContent=${JSONObject.quote(css)};" +
                "(document.head||document.documentElement).append(s)})()",
            null,
        )
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) = screen.onProgress(newProgress)

        override fun onReceivedTitle(view: WebView, title: String?) = screen.onPageChanged()

        override fun onShowCustomView(view: View, callback: CustomViewCallback) =
            screen.onEnterFullscreen(view, callback)

        override fun onHideCustomView() = screen.onExitFullscreen()

        // WebView crashes on some versions if this is null.
        override fun getDefaultVideoPoster(): Bitmap = createBitmap(1, 1)

        override fun onCreateWindow(view: WebView, dialog: Boolean, gesture: Boolean, result: Message): Boolean {
            if (!gesture) {
                countBlocked()
                return false
            }
            // The address isn't known yet. A bare WebView with no network catches it, and nothing gets loaded.
            val probe = WebView(view.context)
            probe.settings.blockNetworkLoads = true
            var done = false
            fun finish(url: String?) {
                if (done) return
                done = true
                main.post { probe.destroy() }
                if (url != null) onPopup(url, openSameSite = true)
            }
            probe.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(probe: WebView, request: WebResourceRequest): Boolean {
                    finish(request.url.toString())
                    return true
                }

                override fun onRenderProcessGone(probe: WebView, detail: RenderProcessGoneDetail): Boolean {
                    finish(null)
                    return true
                }
            }
            main.postDelayed({ finish(null) }, 5_000)
            (result.obj as WebView.WebViewTransport).webView = probe
            result.sendToTarget()
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            // Lets protected video play on the page through Android's own DRM. Camera and microphone stay off.
            val drm = PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            if (drm in request.resources) request.grant(arrayOf(drm)) else request.deny()
        }

        // A page that opens box after box would lock people in. Two per page are enough.
        override fun onJsAlert(view: WebView, url: String, message: String?, result: JsResult) = refuseBox(result)

        override fun onJsConfirm(view: WebView, url: String, message: String?, result: JsResult) = refuseBox(result)

        override fun onJsPrompt(
            view: WebView, url: String, message: String?, value: String?, result: JsPromptResult,
        ) = refuseBox(result)

        private fun refuseBox(result: JsResult): Boolean {
            if (++dialogs <= MAX_DIALOGS) return false
            result.cancel()
            return true
        }

        override fun onJsBeforeUnload(view: WebView, url: String, message: String?, result: JsResult): Boolean {
            result.confirm()
            return true
        }

        override fun onShowFileChooser(
            view: WebView,
            callback: android.webkit.ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            callback.onReceiveValue(null)
            return true
        }
    }

    private companion object {
        const val BLANK = "about:blank"
        const val PRESS_MS = 1_500L
        const val MAX_MESSAGE = 10_000
        const val MAX_BRACKETS = 4
        const val MAX_DIALOGS = 2
    }
}
