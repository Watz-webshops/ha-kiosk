package io.hakiosk.app

import kotlinx.coroutines.flow.filterNotNull
import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date
import kotlin.math.max
import kotlin.math.min

/** The kiosk screen: the HA dashboard in a full-screen WebView, plus screensaver, screen off,
 *  maintenance mode and on-screen messages. */
class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private var webView: WebView? = null
    private lateinit var blackout: View
    private lateinit var errorView: TextView
    private lateinit var screensaver: LinearLayout
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var banner: TextView
    private lateinit var maintenanceBadge: TextView
    private var shownConfirm: Intent? = null

    private var screenOn = true
    private var screensaverOn = false
    private var retryJob: Job? = null
    private var bannerJob: Job? = null
    private val cornerTaps = ArrayDeque<Long>()
    private var cornerCorner = 0

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        KioskService.start(this, restart = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (!prefs.paired) {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
            return
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val dp = resources.displayMetrics.density

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        errorView = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 20f; gravity = Gravity.CENTER; visibility = View.GONE
        }
        clock = TextView(this).apply { setTextColor(Color.WHITE); textSize = 96f; gravity = Gravity.CENTER }
        date = TextView(this).apply { setTextColor(Color.parseColor("#9AA0A6")); textSize = 28f; gravity = Gravity.CENTER }
        screensaver = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            addView(clock); addView(date)
        }
        banner = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 24f; gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#E6202124"))
            val pad = (20 * dp).toInt(); setPadding(pad, pad, pad, pad)
            visibility = View.GONE
        }
        maintenanceBadge = TextView(this).apply {
            text = "Onderhoudsmodus"; setTextColor(Color.BLACK); textSize = 14f
            setBackgroundColor(Color.parseColor("#FFC107"))
            val pad = (6 * dp).toInt(); setPadding(pad * 2, pad, pad * 2, pad)
            visibility = View.GONE
        }
        blackout = View(this).apply { setBackgroundColor(Color.BLACK); visibility = View.GONE; isClickable = true }

        root.addView(errorView, FrameLayout.LayoutParams(-1, -1))
        createWebView()  // index 1
        root.addView(banner, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        root.addView(maintenanceBadge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        root.addView(screensaver, FrameLayout.LayoutParams(-1, -1))
        root.addView(blackout, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        hideSystemBars()
        applyOrientation()
        applyBrightness()
        applyMaintenance()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView?.takeIf { it.canGoBack() }?.goBack()
            }
        })

        askPermissions()
        KioskService.start(this)
        Bus.noteActivity("start")

        lifecycleScope.launch { Bus.ui.collect(::onUiCommand) }
        // Show Android's update confirmation when the kiosk is in front. Screen pinning is left
        // first, else Android blocks the dialog; onResume pins again afterwards.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                // Each confirmation is shown once. It is shown again only when HA asks for the
                // update again (a new Intent object); showing one twice could confirm the same
                // install twice ("Session files in use").
                Bus.pendingInstall.filterNotNull().collect { confirm ->
                    if (confirm === shownConfirm) return@collect
                    shownConfirm = confirm
                    Launcher.cancelUpdateConfirm(this@MainActivity)
                    setScreen(true)
                    if (isInLockTask()) runCatching { stopLockTask() }
                    runCatching { startActivity(confirm) }.onFailure { Bus.updateStatus.value = "failed: ${it.message}" }
                }
            }
        }
        lifecycleScope.launch { while (true) { delay(1_000); tick() } }

        if (!prefs.startupCheckDone) startActivity(Intent(this, StartupCheckActivity::class.java))
    }

    override fun onResume() {
        super.onResume()
        if (!::prefs.isInitialized || !prefs.paired) return
        hideSystemBars()
        KioskService.start(this, camera = true)
        applyKioskLock()
        reloadIfLayoutChanged()
        publishState()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        publishState()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        Bus.noteActivity("touch")
        if (dimmed) { dimmed = false; applyBrightness(); publishState() }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) onCornerTap(ev.x, ev.y)
        if (!screenOn) {
            if (ev.action == MotionEvent.ACTION_DOWN) setScreen(true)
            return true  // swallow the touch that woke the screen
        }
        if (screensaverOn) {
            if (ev.action == MotionEvent.ACTION_DOWN) setScreensaver(false)
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RELOAD, false)) {
            applyBrightness()
            applyOrientation()
            applyMaintenance()
            webView?.loadUrl(prefs.dashboardUrl())
        }
    }

    /** Every second: screensaver and screen-off timers, and the screensaver clock. */
    private fun tick() {
        if (screensaverOn) {
            val now = Date()
            clock.text = DateFormat.getTimeInstance(DateFormat.SHORT).format(now)
            date.text = DateFormat.getDateInstance(DateFormat.FULL).format(now)
        }
        if (prefs.maintenance || !screenOn) return
        val idle = System.currentTimeMillis() - Bus.lastInteraction
        val off = prefs.screenOffAfterSec
        val saver = prefs.screensaverTimeoutSec
        val dim = prefs.alwaysOn && prefs.dimAfterSec > 0 && idle > prefs.dimAfterSec * 1000L
        if (dim != dimmed) { dimmed = dim; applyBrightness(); publishState() }
        when {
            off > 0 && idle > off * 1000L -> setScreen(false)
            !screensaverOn && saver > 0 && idle > saver * 1000L -> setScreensaver(true)
        }
    }

    // ---- web view ------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() {
        webView?.let { root.removeView(it); it.destroy() }
        val wv = WebView(this)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        // Automatic sign-in: HA hands out the tokens, so no login screen (also after updates).
        appliedAutoLogin = prefs.autoLogin
        if (prefs.autoLogin) wv.addJavascriptInterface(ExternalAuth(wv, prefs, lifecycleScope), ExternalAuth.JS_NAME)
        wv.addOnLayoutChangeListener { v, l, _, r, _, _, ol, _, or_ -> if (r - l != or_ - ol) applyLayoutWidth(v as WebView) }
        wv.webViewClient = object : WebViewClient() {
            override fun onPageCommitVisible(view: WebView, url: String) = applyLayoutWidth(view)

            override fun onPageFinished(view: WebView, url: String) {
                applyLayoutWidth(view)
                errorView.visibility = View.GONE
                view.visibility = View.VISIBLE
                publishState()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                val lookup = error.errorCode == ERROR_HOST_LOOKUP
                val canSearch = lookup || prefs.haUrlName.isNotBlank() || prefs.haUuid.isNotBlank()
                if (canSearch && error.errorCode in listOf(ERROR_HOST_LOOKUP, ERROR_CONNECT, ERROR_TIMEOUT)) {
                    errorView.text = "Home Assistant zoeken in het netwerk…"
                    errorView.visibility = View.VISIBLE
                    lifecycleScope.launch {
                        if (HaDiscovery.recover(this@MainActivity, prefs)) {
                            errorView.visibility = View.GONE
                            view.loadUrl(prefs.dashboardUrl())
                        } else {
                            showErrorAndRetry(hostError(lookup, error.description))
                        }
                    }
                } else {
                    showErrorAndRetry(hostError(lookup, error.description))
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The page crashed: rebuild the WebView instead of letting the app die.
                createWebView()
                return true
            }
        }
        root.addView(wv, 1, FrameLayout.LayoutParams(-1, -1))
        webView = wv
        appliedLayoutWidth = prefs.layoutWidth
        appliedZoom = prefs.zoom
        wv.loadUrl(prefs.dashboardUrl())
    }

    /** Layout width and zoom the current page was loaded with; a change needs a reload. */
    private var appliedLayoutWidth = 0
    private var appliedZoom = 100

    /** "Zoom out": lay the dashboard out at a fixed width (like the PC it was designed on) and
     *  scale it to fit, instead of letting the responsive dashboard move the cards around. */
    private fun applyLayoutWidth(view: WebView) {
        if (view.width <= 0) return
        val cssWidth = view.width / resources.displayMetrics.density
        // A fixed width wins; else zoom: 50 % lays the page out twice as wide and shows it at half size.
        val w = prefs.layoutWidth.takeIf { it > 0 }
            ?: if (prefs.zoom != 100) (cssWidth * 100 / prefs.zoom).toInt() else return
        val scale = "%.4f".format(java.util.Locale.US, cssWidth / w)
        view.evaluateJavascript(layoutScript(w, scale), null)
    }

    /** Reload when the layout width changed (0 brings back HA's own viewport). */
    private var appliedAutoLogin = false

    private fun reloadIfLayoutChanged() {
        if (prefs.autoLogin != appliedAutoLogin) {
            createWebView()
            return
        }
        if (prefs.layoutWidth != appliedLayoutWidth || prefs.zoom != appliedZoom) {
            appliedLayoutWidth = prefs.layoutWidth
            appliedZoom = prefs.zoom
            webView?.reload()
        }
    }

    private fun hostError(lookup: Boolean, description: CharSequence): String {
        val host = HaDiscovery.hostOf(prefs.haUrlName.ifBlank { prefs.haUrl }) ?: prefs.haUrl
        return if (lookup) {
            "De tablet vindt $host niet in het netwerk.\n\nStel in de app-instellingen (5× tikken in een hoek) " +
                "het IP-adres van Home Assistant in, bv. http://192.168.1.10:8123."
        } else {
            "Home Assistant niet bereikbaar\n$description"
        }
    }

    private fun showErrorAndRetry(message: String) {
        errorView.text = "$message\n\nOpnieuw proberen over 10 s…"
        errorView.visibility = View.VISIBLE
        webView?.visibility = View.INVISIBLE
        retryJob?.cancel()
        retryJob = lifecycleScope.launch {
            delay(10_000)
            webView?.loadUrl(prefs.dashboardUrl())
        }
    }

    // ---- commands from Home Assistant ----------------------------------------------

    private fun onUiCommand(cmd: UiCommand) {
        when (cmd) {
            UiCommand.ScreenOn -> { Bus.noteActivity("ha"); setScreen(true) }
            UiCommand.ScreenOff -> setScreen(false)
            UiCommand.Wake -> {
                Bus.noteActivity("motion")
                if (!screenOn) setScreen(true) else if (screensaverOn) setScreensaver(false)
            }
            is UiCommand.Brightness -> { prefs.brightness = cmd.percent; applyBrightness(); publishState() }
            UiCommand.Reload -> webView?.reload()
            is UiCommand.LoadUrl -> webView?.loadUrl(prefs.resolve(cmd.url))
            UiCommand.LoadStartUrl -> webView?.loadUrl(prefs.dashboardUrl())
            UiCommand.RestartApp -> createWebView()
            UiCommand.ClearCache -> { webView?.clearCache(true); webView?.reload() }
            UiCommand.ToBackground -> if (!isInLockTask()) moveTaskToBack(true)
            UiCommand.ScreensaverOn -> { if (!screenOn) setScreen(true); setScreensaver(true) }
            UiCommand.ScreensaverOff -> { Bus.noteActivity("ha"); setScreensaver(false) }
            is UiCommand.Overlay -> showBanner(cmd.text, cmd.seconds)
            is UiCommand.Screenshot -> screenshot(cmd.requestId)
            UiCommand.OpenSettings -> openSettings()
            is UiCommand.SettingsChanged -> {
                if (cmd.dashboardChanged) webView?.loadUrl(prefs.dashboardUrl())
                reloadIfLayoutChanged()
                applyOrientation()
                applyMaintenance()
                Bus.noteActivity("ha")
                // "Always on" switched on while the screen was off: switch it on now.
                if (cmd.alwaysOnSwitchedOn && !screenOn) setScreen(true)
                applyBrightness()  // dimmed or screensaver brightness may have changed
                askPermissions()  // camera, if motion detection was just switched on
            }
        }
    }

    /** "Off" = black overlay at minimum brightness (the device never locks itself); as device
 *  admin the screen really switches off. */
    private fun setScreen(on: Boolean) {
        screenOn = on
        if (on) {
            val pm = getSystemService(PowerManager::class.java)
            @Suppress("DEPRECATION")
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "hakiosk:wake",
            ).acquire(3_000)
            blackout.visibility = View.GONE
            screensaverOn = false
            screensaver.visibility = View.GONE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            applyBrightness()
        } else {
            blackout.visibility = View.VISIBLE
            setWindowBrightness(0.0f)
            if (Kiosk.isAdminActive(this) && !Launcher.deviceSecure(this)) {
                // Device admin without a device PIN: really switch the screen off (the kiosk shows over
                // the lock screen again). With a PIN/fingerprint set, lockNow() would make the device
                // ask for it, so the screen then stays black instead.
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                runCatching { Kiosk.dpm(this).lockNow() }
            }
            // Otherwise keep the window awake: black at minimum brightness. If Android switched
            // the screen off itself, it would lock with the PIN/fingerprint of the device.
        }
        publishState()
    }

    /** "Dim after": the dashboard stays visible at a lower brightness until someone touches it. */
    private var dimmed = false

    private fun setScreensaver(on: Boolean) {
        if (screensaverOn == on) return
        screensaverOn = on
        screensaver.visibility = if (on) View.VISIBLE else View.GONE
        if (on) tick()
        applyBrightness()
        publishState()
    }

    private fun applyBrightness() {
        if (!screenOn) return
        if (dimmed && !screensaverOn) {
            // "Dimmed brightness" is a share of the normal brightness, also when that follows
            // Android's own (automatic) brightness: 50 % = half as bright as without dimming.
            setWindowBrightness(max(normalBrightness() * prefs.dimBrightness / 100f, 0.01f))
            return
        }
        val percent = if (screensaverOn) prefs.screensaverBrightness else prefs.brightness
        setWindowBrightness(if (percent < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else max(percent, 1) / 100f)
    }

    /** The brightness without dimming, 0..1: the app's own setting, or Android's current one. */
    private fun normalBrightness(): Float =
        if (prefs.brightness >= 0) prefs.brightness / 100f
        else runCatching {
            android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f).coerceIn(0.01f, 1f)

    private fun setWindowBrightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    private fun applyOrientation() {
        requestedOrientation = when (prefs.orientation) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            "reverse_portrait" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            "reverse_landscape" -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    /** Maintenance: kiosk unlocked and no timeouts, shown with a badge. */
    private fun applyMaintenance() {
        maintenanceBadge.visibility = if (prefs.maintenance) View.VISIBLE else View.GONE
        if (prefs.maintenance) {
            if (isInLockTask()) runCatching { stopLockTask() }
            if (!screenOn) setScreen(true)
            setScreensaver(false)
        } else {
            applyKioskLock()
        }
    }

    private fun showBanner(text: String, seconds: Int) {
        Bus.noteActivity("ha")
        if (!screenOn) setScreen(true)
        setScreensaver(false)
        banner.text = text
        banner.visibility = View.VISIBLE
        bannerJob?.cancel()
        bannerJob = lifecycleScope.launch {
            delay(seconds.coerceIn(1, 3600) * 1000L)
            banner.visibility = View.GONE
        }
    }

    /** Screenshot of what the kiosk shows, as base64 JPEG (max 1280 px). */
    private fun screenshot(requestId: String) {
        val w = root.width
        val h = root.height
        if (w == 0 || h == 0) {
            Bus.replies.tryEmit(Reply(requestId, null, "scherm niet zichtbaar"))
            return
        }
        val scale = min(1f, 1280f / max(w, h))
        val bmp = Bitmap.createBitmap((w * scale).toInt(), (h * scale).toInt(), Bitmap.Config.ARGB_8888)
        val result = runCatching {
            Canvas(bmp).apply { scale(scale, scale) }.let { root.draw(it) }
        }
        lifecycleScope.launch(Dispatchers.Default) {
            val reply = result.fold(
                onSuccess = {
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 75, out)
                    Reply(requestId, Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), null)
                },
                onFailure = { Reply(requestId, null, it.message ?: "screenshot mislukt") },
            )
            bmp.recycle()
            Bus.replies.emit(reply)
        }
    }

    private fun currentRotation(): Int {
        val rotation = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: 0
        else @Suppress("DEPRECATION") windowManager.defaultDisplay.rotation
        return rotation * 90
    }

    private fun publishState() {
        Bus.screen.value = ScreenState(screenOn, prefs.brightness, webView?.url ?: "", screensaverOn, currentRotation(), dimmed)
    }

    // ---- kiosk lock, settings access, permissions ---------------------------------

    private fun isInLockTask(): Boolean =
        getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE

    private fun applyKioskLock() {
        // Only as device owner: Android then pins silently. Without device owner, pinning always
        // shows "App is pinned"; the kiosk lock then works without it (the app reopens itself
        // within 2 s, as home app and with "show over other apps").
        val pin = prefs.kioskLock && !prefs.maintenance && Kiosk.isDeviceOwner(this)
        // Not while an app update waits or installs: the app restarts right after, and pinning
        // now would only show Android's "App is pinned" question once more.
        val updating = Bus.pendingInstall.value != null ||
            Bus.updateStatus.value in listOf("downloading", "installing", "waiting_for_user")
        if (pin && !updating && !isInLockTask()) {
            runCatching { startLockTask() }
        } else if (!pin && isInLockTask()) {
            runCatching { stopLockTask() }
        }
    }

    /** 5 taps within 4 s in the same corner (any of the four, 120 dp square) open the PIN
     *  prompt. Checked before the page sees the touch, so the dashboard cannot swallow it. */
    private fun onCornerTap(x: Float, y: Float) {
        val zone = 120 * resources.displayMetrics.density
        val w = root.width.toFloat().takeIf { it > 0 } ?: return
        val h = root.height.toFloat().takeIf { it > 0 } ?: return
        val corner = when {
            x < zone && y < zone -> 1
            x > w - zone && y < zone -> 2
            x < zone && y > h - zone -> 3
            x > w - zone && y > h - zone -> 4
            else -> 0
        }
        if (corner == 0) { cornerTaps.clear(); return }
        val now = System.currentTimeMillis()
        if (corner != cornerCorner) { cornerTaps.clear(); cornerCorner = corner }
        cornerTaps.addLast(now)
        while (cornerTaps.isNotEmpty() && now - cornerTaps.first() > 4_000) cornerTaps.removeFirst()
        if (cornerTaps.size >= 5) {
            cornerTaps.clear()
            askPin()
        }
    }

    private fun openSettings() {
        if (!screenOn) setScreen(true)
        setScreensaver(false)
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun askPin() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Pincode"
        }
        AlertDialog.Builder(this)
            .setTitle("Instellingen")
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                if (input.text.toString() == prefs.pin) openSettings()
            }
            .setNegativeButton("Annuleren", null)
            .show()
    }

    private fun askPermissions() {
        val wanted = buildList {
            if (prefs.motionEnabled) add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        const val EXTRA_RELOAD = "reload"
    }
}

/** Sets the page's viewport to [width] CSS px at [scale], and keeps it there if the page changes it. */
internal fun layoutScript(width: Int, scale: String): String = """
(function(){
  var c = 'width=$width, initial-scale=$scale, minimum-scale=$scale, maximum-scale=$scale, user-scalable=no';
  function apply(){
    var m = document.querySelector('meta[name="viewport"]');
    if (!m) { m = document.createElement('meta'); m.name = 'viewport'; (document.head || document.documentElement).appendChild(m); }
    if (m.getAttribute('content') !== c) m.setAttribute('content', c);
  }
  apply();
  if (window.__hakioskViewport) window.__hakioskViewport.disconnect();
  window.__hakioskViewport = new MutationObserver(apply);
  window.__hakioskViewport.observe(document.head || document.documentElement, {subtree: true, childList: true, attributes: true, attributeFilter: ['content']});
})();
""".trimIndent()
