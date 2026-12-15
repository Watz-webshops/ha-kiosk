package io.hakiosk.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.text.InputType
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
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The kiosk screen: the HA dashboard in a full-screen WebView. */
class MainActivity : ComponentActivity() {
    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private var webView: WebView? = null
    private lateinit var blackout: View
    private lateinit var errorView: TextView

    private var screenOn = true
    private var lastInteraction = System.currentTimeMillis()
    private var retryJob: Job? = null
    private val cornerTaps = ArrayDeque<Long>()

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

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        errorView = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        blackout = View(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
        }
        // Invisible 80x80 dp hotspot top-left: tap 5x within 3 s for the settings.
        val hotspot = View(this).apply {
            val size = (80 * resources.displayMetrics.density).toInt()
            layoutParams = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START)
            setOnClickListener { onCornerTap() }
        }
        root.addView(errorView, FrameLayout.LayoutParams(-1, -1))
        createWebView()
        root.addView(hotspot)
        root.addView(blackout, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        hideSystemBars()
        applyBrightness(prefs.brightness)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView?.takeIf { it.canGoBack() }?.goBack()
            }
        })

        askPermissions()
        KioskService.start(this)

        lifecycleScope.launch { Bus.ui.collect(::onUiCommand) }
        lifecycleScope.launch {
            while (true) {
                delay(5_000)
                val timeout = prefs.screenTimeoutSec
                if (timeout > 0 && screenOn && System.currentTimeMillis() - lastInteraction > timeout * 1000L) {
                    setScreen(false)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::prefs.isInitialized || !prefs.paired) return
        hideSystemBars()
        KioskService.start(this)
        applyKioskLock()
        publishState()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastInteraction = System.currentTimeMillis()
        if (!screenOn) {
            if (ev.action == MotionEvent.ACTION_DOWN) setScreen(true)
            return true  // swallow the touch that woke the screen
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_RELOAD, false)) {
            applyBrightness(prefs.brightness)
            webView?.loadUrl(prefs.dashboardUrl())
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
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                errorView.visibility = View.GONE
                view.visibility = View.VISIBLE
                publishState()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) showErrorAndRetry("Home Assistant niet bereikbaar\n${error.description}")
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The page crashed: rebuild the WebView instead of letting the app die.
                createWebView()
                return true
            }
        }
        root.addView(wv, 1, FrameLayout.LayoutParams(-1, -1))
        webView = wv
        wv.loadUrl(prefs.dashboardUrl())
    }

    private fun showErrorAndRetry(message: String) {
        errorView.text = "$message\n\nOpnieuw proberen over 10 s…"
        errorView.visibility = View.VISIBLE
        webView?.visibility = View.INVISIBLE
        retryJob?.cancel()
        retryJob = lifecycleScope.launch {
            delay(10_000)
            webView?.reload()
        }
    }

    // ---- commands from Home Assistant ----------------------------------------------

    private fun onUiCommand(cmd: UiCommand) {
        when (cmd) {
            UiCommand.ScreenOn -> { lastInteraction = System.currentTimeMillis(); setScreen(true) }
            UiCommand.ScreenOff -> setScreen(false)
            UiCommand.Wake -> { lastInteraction = System.currentTimeMillis(); if (!screenOn) setScreen(true) }
            is UiCommand.Brightness -> { prefs.brightness = cmd.percent; applyBrightness(cmd.percent); publishState() }
            UiCommand.Reload -> webView?.reload()
            is UiCommand.LoadUrl -> webView?.loadUrl(resolveUrl(cmd.url))
            is UiCommand.SettingsChanged -> {
                if (cmd.dashboardChanged) webView?.loadUrl(prefs.dashboardUrl())
                if (!prefs.kioskLock && isInLockTask()) runCatching { stopLockTask() } else applyKioskLock()
                lastInteraction = System.currentTimeMillis()
                askPermissions()  // camera, if motion detection was just switched on
            }
            is UiCommand.ConfirmInstall -> {
                if (isInLockTask()) runCatching { stopLockTask() }
                startActivity(cmd.intent)
            }
        }
    }

    private fun resolveUrl(url: String): String =
        if (url.startsWith("http://") || url.startsWith("https://")) url
        else prefs.haUrl + (if (url.startsWith("/")) url else "/$url")

    /** "Off" = black overlay at minimum brightness; as device admin the screen really locks. */
    private fun setScreen(on: Boolean) {
        screenOn = on
        if (on) {
            val pm = getSystemService(PowerManager::class.java)
            @Suppress("DEPRECATION")
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "hakiosk:wake",
            ).acquire(3_000)
            blackout.visibility = View.GONE
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            applyBrightness(prefs.brightness)
        } else {
            blackout.visibility = View.VISIBLE
            setWindowBrightness(0.0f)
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Kiosk.isAdminActive(this)) runCatching { Kiosk.dpm(this).lockNow() }
        }
        publishState()
    }

    private fun applyBrightness(percent: Int) {
        if (!screenOn) return
        setWindowBrightness(if (percent < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else percent / 100f)
    }

    private fun setWindowBrightness(value: Float) {
        window.attributes = window.attributes.apply { screenBrightness = value }
    }

    private fun publishState() {
        Bus.screen.value = ScreenState(screenOn, prefs.brightness, webView?.url ?: "")
    }

    // ---- kiosk lock, settings access, permissions ---------------------------------

    private fun isInLockTask(): Boolean =
        getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE

    private fun applyKioskLock() {
        if (prefs.kioskLock && !isInLockTask()) {
            // As device owner this locks silently; otherwise Android asks to pin the screen.
            runCatching { startLockTask() }
        }
    }

    private fun onCornerTap() {
        val now = System.currentTimeMillis()
        cornerTaps.addLast(now)
        while (cornerTaps.isNotEmpty() && now - cornerTaps.first() > 3_000) cornerTaps.removeFirst()
        if (cornerTaps.size >= 5) {
            cornerTaps.clear()
            askPin()
        }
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
                if (input.text.toString() == prefs.pin) startActivity(Intent(this, SettingsActivity::class.java))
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
