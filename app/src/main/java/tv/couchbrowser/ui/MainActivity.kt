package tv.couchbrowser.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import java.text.NumberFormat
import kotlinx.coroutines.launch
import tv.couchbrowser.CouchApp
import tv.couchbrowser.R
import tv.couchbrowser.data.Slot
import tv.couchbrowser.filter.Domains
import tv.couchbrowser.nav.AddressInput
import tv.couchbrowser.nav.HomeNetwork
import tv.couchbrowser.nav.NavigationPolicy
import tv.couchbrowser.player.PlayerActivity
import tv.couchbrowser.sniff.DetectedStream
import tv.couchbrowser.web.BrowserEngine

class MainActivity : ComponentActivity(), BrowserEngine.Screen {
    private val app get() = application as CouchApp
    private val settings get() = app.settings

    private lateinit var root: FrameLayout
    private lateinit var page: FrameLayout
    private lateinit var fullscreen: FrameLayout
    private lateinit var menu: View
    private lateinit var address: EditText
    private lateinit var progress: ProgressBar
    private lateinit var cursor: CursorView
    private lateinit var streamButton: TextView
    private lateinit var notice: View

    private var engine: BrowserEngine? = null
    private var stream: DetectedStream? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var blocked = 0

    /** The menu was opened by pressing Back on the first page, so another Back leaves the app. */
    private var leaving = false
    private val hideNotice = Runnable { notice.isVisible = false }

    private val hasPage get() = engine?.currentUrl != null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        hideSystemBars()
        root = findViewById(R.id.root)
        page = findViewById(R.id.page)
        fullscreen = findViewById(R.id.fullscreen)
        menu = findViewById(R.id.menu)
        address = findViewById(R.id.address)
        progress = findViewById(R.id.progress)
        cursor = findViewById(R.id.cursor)
        streamButton = findViewById(R.id.stream)
        notice = findViewById(R.id.notice)

        cursor.attachTo(root)
        cursor.setSpeed(settings.cursorSpeed)
        cursor.onLongPress = { if (!fullscreen.isVisible) showMenu() }
        streamButton.setOnClickListener { playStream() }
        setUpMenu()
        showSlots()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })

        if (WebView.getCurrentWebViewPackage() == null) {
            Toast.makeText(this, R.string.no_webview, Toast.LENGTH_LONG).show()
        } else {
            startEngine()
        }
        showMenu()
        if (savedInstanceState == null) openFrom(intent) else savedInstanceState.getString(STATE_PAGE)?.let(::open)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent) {
        val url = intent.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return
        if (NavigationPolicy.isWeb(url)) open(url)
    }

    private fun startEngine() {
        engine = BrowserEngine(this, app.filters, settings, this).also {
            page.addView(it.webView, FrameLayout.LayoutParams(MATCH, MATCH))
        }
    }

    private fun open(url: String) {
        val engine = engine ?: return
        engine.open(url)
        hideMenu()
    }

    // ---- Menu --------------------------------------------------------------------------------------------------

    private fun setUpMenu() {
        fun onClick(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }
        val go = { AddressInput.toUrl(address.text.toString())?.let(::open) }
        address.setOnEditorActionListener { _, action, event ->
            val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            (action == EditorInfo.IME_ACTION_GO || enter).also { if (it) go() }
        }
        onClick(R.id.go) { go() }
        onClick(R.id.play) { playStream() }
        onClick(R.id.close) { hideMenu() }
        onClick(R.id.back) { engine?.webView?.goBack(); hideMenu() }
        onClick(R.id.forward) { engine?.webView?.goForward(); hideMenu() }
        onClick(R.id.reload) { engine?.webView?.reload(); hideMenu() }
        onClick(R.id.zoom_in) { engine?.webView?.zoomIn() }
        onClick(R.id.zoom_out) { engine?.webView?.zoomOut() }
        onClick(R.id.shields) { engine?.toggleShields(); refreshMenu() }
        onClick(R.id.cursor_mode) { settings.cursorOn = !settings.cursorOn; refreshMenu() }
        onClick(R.id.cursor_speed) {
            settings.cursorSpeed = (settings.cursorSpeed + 1) % 3
            cursor.setSpeed(settings.cursorSpeed)
            refreshMenu()
        }
        onClick(R.id.update, ::updateLists)
        onClick(R.id.clear_data, ::confirmClearData)
    }

    private fun confirmClearData() {
        AlertDialog.Builder(this)
            .setTitle(R.string.clear_data_title)
            .setMessage(R.string.clear_data_message)
            .setPositiveButton(R.string.clear) { _, _ ->
                engine?.clearData()
                toast(R.string.data_cleared)
                refreshMenu()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updateLists() {
        val button = findViewById<TextView>(R.id.update)
        button.setText(R.string.updating_lists)
        lifecycleScope.launch {
            val done = app.filters.update()
            button.setText(R.string.update_lists)
            toast(if (done) R.string.lists_updated else R.string.lists_failed)
            refreshMenu()
        }
    }

    private fun showMenu() {
        cursor.stopMoving()
        refreshMenu()
        menu.isVisible = true
        cursor.isVisible = false
        val first = when {
            !hasPage -> findViewById<GridLayout>(R.id.slots).getChildAt(0)
            stream != null -> findViewById(R.id.play)
            else -> findViewById(R.id.close)
        }
        first.requestFocus()
    }

    private fun hideMenu() {
        leaving = false
        menu.isVisible = false
        WindowCompat.getInsetsController(window, address).hide(WindowInsetsCompat.Type.ime())
        cursor.isVisible = settings.cursorOn
        engine?.webView?.requestFocus()
    }

    private fun refreshMenu() {
        val engine = engine
        findViewById<View>(R.id.page_actions).isVisible = hasPage
        findViewById<View>(R.id.shields).isVisible = hasPage
        findViewById<View>(R.id.play).isVisible = stream != null
        findViewById<View>(R.id.back).isVisible = engine?.webView?.canGoBack() == true
        findViewById<View>(R.id.forward).isVisible = engine?.webView?.canGoForward() == true
        findViewById<TextView>(R.id.shields)
            .setText(if (engine?.shields != false) R.string.shields_on else R.string.shields_off)
        findViewById<TextView>(R.id.cursor_mode)
            .setText(if (settings.cursorOn) R.string.cursor_on else R.string.cursor_off)
        findViewById<TextView>(R.id.cursor_speed)
            .setText(listOf(R.string.cursor_slow, R.string.cursor_normal, R.string.cursor_fast)[settings.cursorSpeed])
        val numbers = NumberFormat.getIntegerInstance()
        val insecure = engine?.currentUrl?.startsWith("http://", ignoreCase = true) == true
        findViewById<View>(R.id.insecure).isVisible = insecure
        findViewById<TextView>(R.id.status).text = if (app.filters.isReady) {
            getString(
                R.string.status,
                numbers.format(app.filters.domainCount), numbers.format(app.filters.ruleCount), blocked,
            )
        } else {
            root.postDelayed({ if (menu.isVisible) refreshMenu() }, 500)
            getString(R.string.status_loading)
        }
        if (!address.hasFocus()) address.setText(engine?.currentUrl.orEmpty())
    }

    // ---- Bookmarks ---------------------------------------------------------------------------------------------

    private fun showSlots() {
        val grid = findViewById<GridLayout>(R.id.slots)
        grid.removeAllViews()
        settings.slots.forEachIndexed { index, slot ->
            val tile = layoutInflater.inflate(R.layout.slot, grid, false) as TextView
            tile.text = if (slot.isEmpty) getString(R.string.slot_empty) else slot.name
            if (slot.isEmpty) tile.alpha = 0.7f
            tile.setOnClickListener { if (slot.isEmpty) editSlot(index, slot) else open(slot.url) }
            tile.setOnLongClickListener { editSlot(index, slot); true }
            (tile.layoutParams as GridLayout.LayoutParams).columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
            grid.addView(tile)
        }
    }

    private fun editSlot(index: Int, slot: Slot) {
        fun field(hint: Int, value: String, type: Int) = EditText(this).apply {
            setHint(hint)
            setText(value)
            inputType = type
            maxLines = 1
        }
        // An empty slot offers the page you are on.
        val current = engine?.takeIf { slot.isEmpty && hasPage }
        val name = field(R.string.slot_name, current?.title ?: slot.name, InputType.TYPE_CLASS_TEXT)
        val url = field(
            R.string.slot_address, current?.currentUrl ?: slot.url,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val side = (24 * resources.displayMetrics.density).toInt()
            setPadding(side, side / 2, side, 0)
            addView(name)
            addView(url)
        }
        fun store(new: Slot) {
            settings.slots = settings.slots.toMutableList().also { it[index] = new }
            showSlots()
            findViewById<GridLayout>(R.id.slots).getChildAt(index).requestFocus()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.slot_edit)
            .setView(fields)
            .setPositiveButton(R.string.save) { _, _ ->
                val target = AddressInput.toUrl(url.text.toString())
                if (target != null) {
                    store(Slot(name.text.toString().trim().ifEmpty { Domains.hostOf(target) ?: target }, target))
                }
            }
            .setNeutralButton(R.string.clear) { _, _ -> store(Slot.EMPTY) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ---- Keys --------------------------------------------------------------------------------------------------

    // AndroidX marks its own override as internal. This is the public Activity method.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        when (event.keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_START -> {
                if (down && event.repeatCount == 0) if (menu.isVisible && hasPage) hideMenu() else showMenu()
                return true
            }
            KeyEvent.KEYCODE_BUTTON_B -> {
                if (down && event.repeatCount == 0) onBackPressedDispatcher.onBackPressed()
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_BUTTON_X ->
                if (stream != null && !fullscreen.isVisible) {
                    if (down && event.repeatCount == 0) playStream()
                    return true
                }
        }
        if (cursor.isVisible && !keyboardOpen && cursor.onKey(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private val keyboardOpen
        get() = ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    /** Sticks steer the cursor. Anywhere else Android turns them into direction keys by itself. */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val sticks = event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.actionMasked == MotionEvent.ACTION_MOVE
        if (sticks && cursor.isVisible && !keyboardOpen) {
            cursor.onSticks(event)
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun goBack() {
        val web = engine?.webView
        when {
            fullscreen.isVisible -> leaveFullscreen()
            menu.isVisible && hasPage && !leaving -> hideMenu()
            menu.isVisible -> finish()
            web?.canGoBack() == true -> web.goBack()
            else -> {
                leaving = true
                showMenu()
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars() else cursor.stopMoving()
    }

    // ---- What the page reports ---------------------------------------------------------------------------------

    override fun onPageChanged() {
        if (menu.isVisible) refreshMenu()
    }

    override fun onProgress(percent: Int) {
        progress.isVisible = percent < 100
        progress.progress = percent
    }

    override fun onBlocked(count: Int) {
        blocked = count
    }

    override fun onStream(stream: DetectedStream?) {
        this.stream = stream
        if (stream == null) blocked = 0
        streamButton.isVisible = stream != null
        if (menu.isVisible) findViewById<View>(R.id.play).isVisible = stream != null
    }

    override fun onStoppedNavigation(url: String) {
        // A film shouldn't be interrupted by a notice about something that didn't happen.
        // One that is up stays as it is, so that a page can't swap the address just before it is pressed.
        if (fullscreen.isVisible || notice.isVisible) return
        val host = Domains.hostOf(url)
        val shownAt = SystemClock.elapsedRealtime()
        findViewById<TextView>(R.id.notice_text).text = getString(R.string.stopped_jump, host ?: url)
        val action = findViewById<View>(R.id.notice_action)
        action.isVisible = host != null && !HomeNetwork.isLocal(host)
        action.setOnClickListener {
            // Too soon to have read it. The press was probably meant for the page.
            if (SystemClock.elapsedRealtime() - shownAt < 1_000) return@setOnClickListener
            hideNotice.run()
            engine?.openFromPage(url)
        }
        notice.isVisible = true
        notice.removeCallbacks(hideNotice)
        notice.postDelayed(hideNotice, 7_000)
    }

    override fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (fullscreen.isVisible) return callback.onCustomViewHidden()
        fullscreenCallback = callback
        fullscreen.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
        fullscreen.isVisible = true
        cursor.hidesWhenIdle = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view.requestFocus()
    }

    override fun onExitFullscreen() = leaveFullscreen()

    private fun leaveFullscreen() {
        if (!fullscreen.isVisible) return
        fullscreen.isVisible = false
        fullscreen.removeAllViews()
        cursor.hidesWhenIdle = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val callback = fullscreenCallback
        fullscreenCallback = null
        callback?.onCustomViewHidden()
        engine?.webView?.requestFocus()
    }

    override fun onPageCrashed(url: String?) {
        leaveFullscreen()
        page.removeAllViews()
        engine?.destroy()
        startEngine()
        onStream(null)
        onProgress(100)
        toast(R.string.page_crashed)
        showMenu()
        address.setText(url.orEmpty())
    }

    private fun playStream() {
        val found = stream ?: return
        startActivity(PlayerActivity.intent(this, found, engine?.title))
    }

    // ---- Life cycle --------------------------------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        engine?.webView?.run {
            resumeTimers()
            onResume()
        }
    }

    /** Stops the page fully, so it doesn't compete with the native player for the decoder and the connection. */
    override fun onPause() {
        cursor.stopMoving()
        engine?.webView?.run {
            onPause()
            pauseTimers()
        }
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Only the address: a page can make the full state too large for Android to store, which crashes the app.
        outState.putString(STATE_PAGE, engine?.currentUrl?.takeIf { it.length < 8_000 })
    }

    override fun onDestroy() {
        notice.removeCallbacks(hideNotice)
        page.removeAllViews()
        engine?.destroy()
        engine = null
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private companion object {
        const val STATE_PAGE = "page"
        const val MATCH = FrameLayout.LayoutParams.MATCH_PARENT
    }
}
