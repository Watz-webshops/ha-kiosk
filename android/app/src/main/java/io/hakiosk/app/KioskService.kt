package io.hakiosk.app

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Foreground service: live connection with Home Assistant, sensors (battery, light, camera
 * motion, memory, storage, wifi), text-to-speech, media playback and camera snapshots.
 * Screen commands are passed to MainActivity through [Bus].
 */
class KioskService : LifecycleService(), SensorEventListener {
    private lateinit var prefs: Prefs
    private lateinit var ha: HaConnection
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var battery: Int? = null
    private var charging: Boolean? = null
    private var plugged: Boolean? = null
    private var batteryTemp: Double? = null
    private var light: Float? = null
    private var lastSentLight: Float? = null

    private val detector = MotionDetector()
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    @Volatile private var cameraBound = false
    private var lastFrameAt = 0L
    private var motionClearJob: Job? = null
    private val pendingSnapshots = ConcurrentLinkedQueue<String>()

    private var player: MediaPlayer? = null
    private var mediaState = "idle"
    private var mediaUrl: String? = null

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = readBattery(intent)
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        goForeground()

        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let { readBattery(it) }

        getSystemService(SensorManager::class.java)?.let { sm ->
            sm.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }

        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) tts?.language = Locale.getDefault()
        }

        ha = HaConnection(this, prefs, lifecycleScope, onConnected = ::sendState, onCommand = ::handleCommand)
        ha.start()

        // Send state when the screen, motion or wake reason changes, and every 30 s as a heartbeat.
        lifecycleScope.launch { combine(Bus.screen, Bus.motion, Bus.wake, Bus.updateStatus) { _, _, _, _ -> }.collect { sendState() } }
        lifecycleScope.launch { while (true) { delay(30_000); sendState() } }
        lifecycleScope.launch { Bus.replies.collect { ha.send(Protocol.reply(it)) } }
        // Hourly update check (installs only when the integration offers a newer version).
        lifecycleScope.launch { reopenWatchdog() }
        lifecycleScope.launch { awayGuard() }
        lifecycleScope.launch { updateTimeout() }
        lifecycleScope.launch { while (true) { delay(3_600_000); if (prefs.autoUpdate) runCatching { Updater.installIfNewer(this@KioskService, prefs) } } }

        startMotion()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Called again from the activity in the foreground: upgrade to the camera type if allowed.
        when (intent?.action) {
            ACTION_RESTART -> {
                goForeground()
                ha.stop(); ha.start()
                stopMotion(); startMotion()
            }
            ACTION_CAMERA -> if (!cameraBound && prefs.motionEnabled) { goForeground(); startMotion() }
            else -> goForeground()
        }
        return START_STICKY
    }

    /** "Reopen after closing": bring the kiosk back once it has been in the background for the
     *  configured time. Not in maintenance mode, while the screen is off, while an app update
     *  runs, or right after the app itself opened an Android settings screen. */
    private suspend fun reopenWatchdog() {
        var awaySince: Long? = null
        while (true) {
            delay(1_000)
            val status = Bus.updateStatus.value
            val watching = prefs.paired && !prefs.maintenance && !Foreground.visible && !Foreground.reopenPaused &&
                getSystemService(android.os.PowerManager::class.java).isInteractive &&
                Bus.pendingInstall.value == null && status !in listOf("downloading", "installing", "waiting_for_user")
            val (since, reopen) = Foreground.tick(android.os.SystemClock.elapsedRealtime(), awaySince, reopenDelaySec(), watching)
            awaySince = since
            if (reopen) {
                Log.i("KioskService", "reopening the kiosk after ${reopenDelaySec()} s in the background")
                lastReopen = System.currentTimeMillis()
                Launcher.bringToFront(this)
                sendState()
            }
        }
    }

    private var lastReopen = 0L

    /** Another app's screen in front of the kiosk (a Google sign-in confirmation, a dialog, an
     *  alarm): the kiosk window no longer keeps the screen on, so Android's own screen timeout
     *  would switch it off and lock the tablet with its PIN/fingerprint. While the kiosk is in
     *  the background the service keeps the screen awake itself, and once the kiosk's own
     *  "screen off after" time has passed it brings the kiosk back, which then shows its black
     *  screen without locking. Not in maintenance mode or while the screen is already off. */
    private suspend fun awayGuard() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        @Suppress("DEPRECATION")
        val lock = pm.newWakeLock(android.os.PowerManager.SCREEN_DIM_WAKE_LOCK, "hakiosk:away").apply { setReferenceCounted(false) }
        var awaySince: Long? = null
        try {
            while (true) {
                delay(1_000)
                val now = android.os.SystemClock.elapsedRealtime()
                val away = prefs.paired && !prefs.maintenance && !Foreground.visible && pm.isInteractive
                awaySince = if (away) (awaySince ?: now) else null
                when (Foreground.awayAction(awaySince?.let { now - it }, if (prefs.alwaysOn) 60 else prefs.screenTimeoutSec, busy())) {
                    Foreground.Away.NONE -> if (lock.isHeld) lock.release()
                    Foreground.Away.KEEP_AWAKE -> lock.acquire(10_000)
                    Foreground.Away.BRING_BACK -> {
                        lock.acquire(10_000)
                        if (!Foreground.reopenPaused) {
                            Log.i("KioskService", "kiosk covered by another screen: bringing it back before the screen times out")
                            lastReopen = System.currentTimeMillis()
                            Launcher.bringToFront(this)
                            awaySince = now
                        }
                    }
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun busy(): Boolean = Bus.pendingInstall.value != null ||
        Bus.updateStatus.value in listOf("downloading", "installing", "waiting_for_user")

    /** "Reopen after closing", or 2 s for the kiosk lock (the screen is pinned only as device owner). */
    private fun reopenDelaySec(): Int = when {
        prefs.reopenAfterSec > 0 -> prefs.reopenAfterSec
        prefs.kioskLock && !prefs.maintenance && !Kiosk.isDeviceOwner(this) -> 2
        else -> 0
    }

    /** An update that stays busy (no answer from Android, confirmation never shown or ignored)
     *  is marked failed after 10 minutes, so HA can offer or push it again. */
    private suspend fun updateTimeout() {
        var busySince: Long? = null
        while (true) {
            delay(5_000)
            val now = android.os.SystemClock.elapsedRealtime()
            if (Bus.updateStatus.value !in listOf("downloading", "installing", "waiting_for_user")) {
                busySince = null
            } else if (busySince == null) {
                busySince = now
            } else if (now - busySince > 600_000) {
                Log.w(TAG, "update stuck on ${Bus.updateStatus.value}; giving up")
                Bus.pendingInstall.value = null
                Launcher.cancelUpdateConfirm(this)
                Bus.updateStatus.value = "failed: geen reactie van Android na 10 minuten (bevestiging niet gegeven?)"
                busySince = null
            }
        }
    }

    override fun onDestroy() {
        ha.stop()
        stopMotion()
        stopMedia()
        cameraExecutor.shutdown()
        runCatching { unregisterReceiver(batteryReceiver) }
        getSystemService(SensorManager::class.java)?.unregisterListener(this)
        tts?.shutdown()
        super.onDestroy()
    }

    private fun hasCamera() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun goForeground() {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, App.CHANNEL)
            .setContentTitle("HA Kiosk actief")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        var type = 0
        if (Build.VERSION.SDK_INT >= 34) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (Build.VERSION.SDK_INT >= 30 && hasCamera() && prefs.motionEnabled) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (e: Exception) {
            // Camera type refused (e.g. started from boot): fall back to no camera for now.
            Log.w(TAG, "startForeground with camera refused: ${e.message}")
            val fallback = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fallback)
        }
    }

    private fun readBattery(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val newBattery = if (level >= 0) level * 100 / scale else null
        val newCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val newPlugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        batteryTemp = if (temp != Int.MIN_VALUE) temp / 10.0 else null
        if (newBattery != battery || newCharging != charging || newPlugged != plugged) {
            battery = newBattery
            charging = newCharging
            plugged = newPlugged
            if (::ha.isInitialized) sendState()
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        val lux = event.values.firstOrNull() ?: return
        light = lux
        // Only report meaningful changes (>20 % or crossing darkness).
        val last = lastSentLight
        if (last == null || kotlin.math.abs(lux - last) > maxOf(5f, last * 0.2f)) sendState()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun secondsLeft(timeoutSec: Int): Int? {
        if (timeoutSec <= 0 || prefs.maintenance) return null
        val idle = (System.currentTimeMillis() - Bus.lastInteraction) / 1000
        return (timeoutSec - idle).toInt().coerceAtLeast(0)
    }

    private fun systemInfo(): Map<String, Any?> {
        val mem = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val stat = StatFs(filesDir.absolutePath)
        val audio = getSystemService(AudioManager::class.java)
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        @Suppress("DEPRECATION")
        val rssi = runCatching { applicationContext.getSystemService(WifiManager::class.java).connectionInfo.rssi }
            .getOrNull()?.takeIf { it > -127 && it < 0 }
        fun mb(bytes: Long) = (bytes / 1_048_576.0 * 10).roundToInt() / 10.0
        return mapOf(
            "memory_free_mb" to mb(mem.availMem),
            "memory_total_mb" to mb(mem.totalMem),
            "storage_free_mb" to mb(stat.availableBytes),
            "storage_total_mb" to mb(stat.totalBytes),
            "wifi_rssi" to rssi,
            "volume" to (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / maxVol),
        )
    }

    private fun sendState() {
        if (!::ha.isInitialized) return
        val screen = Bus.screen.value
        val wake = Bus.wake.value
        lastSentLight = light
        val extra = mutableMapOf<String, Any?>(
            "screensaver_on" to screen.screensaverOn,
            "dimmed" to screen.dimmed,
            "orientation" to screen.orientation,
            "maintenance" to prefs.maintenance,
            "android_id" to prefs.androidId,
            // Whether a PIN other than the default 1234 is set (the PIN itself never leaves the tablet).
            "pin_custom" to (prefs.pin != "1234"),
            "last_reopen" to (if (lastReopen > 0) lastReopen / 1000 else null),
            "wake_reason" to wake.reason,
            "wake_time" to wake.at / 1000,
            "seconds_until_screen_off" to secondsLeft(prefs.screenOffAfterSec),
            "seconds_until_screensaver" to secondsLeft(prefs.screensaverTimeoutSec),
            "plugged" to plugged,
            "battery_temperature" to batteryTemp,
            "device_admin" to Kiosk.isAdminActive(this),
            "lock_task" to (getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE),
            "camera_active" to cameraBound,
            "media_state" to mediaState,
            "media_url" to mediaUrl,
            "autostart_ok" to Launcher.autostartOk(this),
            "autostart" to Launcher.status(this),
            "device_secure" to Launcher.deviceSecure(this),
            "update_status" to Bus.updateStatus.value,
            "install_allowed" to Updater.installAllowed(this),
            "silent_update" to (Updater.silentUpdateBlocker(this) == null),
            "silent_update_reason" to Updater.silentUpdateBlocker(this),
            "installer" to Updater.installer(this),
        )
        extra.putAll(runCatching { systemInfo() }.getOrDefault(emptyMap()))
        ha.send(
            Protocol.state(
                Protocol.DeviceState(
                    battery = battery,
                    charging = charging,
                    screenOn = screen.screenOn,
                    brightness = screen.brightness.takeIf { it >= 0 },
                    motion = Bus.motion.value,
                    light = light,
                    url = screen.url,
                    appVersion = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE,
                    kioskLocked = prefs.kioskLock,
                    deviceOwner = Kiosk.isDeviceOwner(this),
                    settings = KioskSettings.from(prefs),
                    extra = extra,
                ),
            ),
        )
    }

    private suspend fun handleCommand(cmd: Protocol.Incoming.Command) {
        val p = cmd.params
        when (cmd.name) {
            "screen_on" -> Bus.ui.emit(UiCommand.ScreenOn)
            "screen_off" -> Bus.ui.emit(UiCommand.ScreenOff)
            "brightness" -> Bus.ui.emit(UiCommand.Brightness(p.optInt("value", 50)))
            "reload" -> Bus.ui.emit(UiCommand.Reload)
            "load_url" -> p.optString("url").takeIf { it.isNotBlank() }?.let { Bus.ui.emit(UiCommand.LoadUrl(it)) }
            "load_start_url" -> Bus.ui.emit(UiCommand.LoadStartUrl)
            "restart_app" -> Bus.ui.emit(UiCommand.RestartApp)
            "clear_cache" -> Bus.ui.emit(UiCommand.ClearCache)
            "to_foreground" -> Launcher.bringToFront(this)
            "to_background" -> Bus.ui.emit(UiCommand.ToBackground)
            "screensaver_on" -> Bus.ui.emit(UiCommand.ScreensaverOn)
            "screensaver_off" -> Bus.ui.emit(UiCommand.ScreensaverOff)
            "trigger_motion" -> onMotion()
            "overlay_message" -> Bus.ui.emit(UiCommand.Overlay(p.optString("text"), p.optInt("duration", 10)))
            "screenshot" -> Bus.ui.emit(UiCommand.Screenshot(p.optString("request_id")))
            "snapshot" -> requestSnapshot(p.optString("request_id"))
            "reboot" -> reboot()
            "open_settings" -> Bus.ui.emit(UiCommand.OpenSettings)
            "speak" -> speak(p.optString("text"))
            "play_media" -> p.optString("url").takeIf { it.isNotBlank() }?.let { playMedia(it) }
            "media_stop" -> stopMedia()
            "media_pause" -> player?.takeIf { it.isPlaying }?.let { it.pause(); mediaState = "paused"; sendState() }
            "media_play" -> player?.takeIf { mediaState == "paused" }?.let { it.start(); mediaState = "playing"; sendState() }
            "volume" -> setVolume(p.optInt("value", 50))
            "set_config" -> applySettings(p.optJSONObject("settings") ?: return)
            "install_update" -> installUpdate(p.optString("request_id"))
            else -> Log.w(TAG, "unknown command ${cmd.name}")
        }
    }

    private suspend fun applySettings(json: JSONObject) {
        val old = KioskSettings.from(prefs)
        val new = old.merge(json)
        prefs.save(new)
        KioskSettings.validPin(json)?.let { prefs.pin = it }
        if (new.motionEnabled != old.motionEnabled || new.motionSensitivity != old.motionSensitivity) {
            stopMotion()
            goForeground()
            startMotion()
            if (!new.motionEnabled) Bus.motion.value = false
        }
        Bus.ui.emit(UiCommand.SettingsChanged(
            dashboardChanged = new.dashboardPath != old.dashboardPath,
            alwaysOnSwitchedOn = new.alwaysOn && !old.alwaysOn,
        ))
        sendState()
    }

    private fun installUpdate(requestId: String) {
        lifecycleScope.launch {
            val result = runCatching { Updater.installIfNewer(this@KioskService, prefs, force = true) }
                .getOrElse { Updater.Result(false, "Update mislukt: ${it.message}") }
            Log.i(TAG, "install_update: ${result.message}")
            if (!result.ok) Bus.updateStatus.value = "failed: ${result.message}"
            if (requestId.isNotEmpty()) {
                Bus.replies.emit(Reply(requestId, if (result.ok) result.message else null, if (result.ok) null else result.message))
            }
        }
    }

    private fun reboot() {
        if (Kiosk.isDeviceOwner(this)) {
            runCatching { Kiosk.dpm(this).reboot(Kiosk.admin(this)) }.onFailure { Log.w(TAG, "reboot: ${it.message}") }
        } else {
            Log.w(TAG, "reboot needs device owner")
        }
    }

    private fun speak(text: String) {
        if (text.isBlank()) return
        if (!ttsReady) { Log.w(TAG, "TTS not ready"); return }
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "ha-${System.currentTimeMillis()}")
    }

    // ---- media player -------------------------------------------------------------

    private fun playMedia(url: String) {
        stopMedia()
        mediaUrl = url
        mediaState = "buffering"
        player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            )
            setOnPreparedListener { it.start(); mediaState = "playing"; sendState() }
            setOnCompletionListener { stopMedia() }
            setOnErrorListener { _, what, extra ->
                Log.w(TAG, "media error $what/$extra for $url")
                stopMedia()
                true
            }
            runCatching {
                setDataSource(prefs.resolve(url))
                prepareAsync()
            }.onFailure { Log.w(TAG, "media: ${it.message}"); stopMedia() }
        }
        sendState()
    }

    private fun stopMedia() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        if (mediaState != "idle") {
            mediaState = "idle"
            mediaUrl = null
            if (::ha.isInitialized) sendState()
        }
    }

    private fun setVolume(percent: Int) {
        val audio = getSystemService(AudioManager::class.java)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (percent.coerceIn(0, 100) * max / 100.0).roundToInt(), 0)
        sendState()
    }

    // ---- camera: motion detection and snapshots ----------------------------------

    private fun requestSnapshot(requestId: String) {
        if (!cameraBound) {
            Bus.replies.tryEmit(Reply(requestId, null, "camera staat uit (bewegingsdetectie uit of geen toestemming)"))
            return
        }
        pendingSnapshots.add(requestId)
    }

    private fun startMotion() {
        if (!prefs.motionEnabled || !hasCamera()) return
        detector.sensitivity = prefs.motionSensitivity
        detector.reset()
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            cameraProvider = provider
            val selector = when {
                provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> CameraSelector.DEFAULT_FRONT_CAMERA
                provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> CameraSelector.DEFAULT_BACK_CAMERA
                else -> return@addListener
            }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            var buffer = ByteArray(0)
            analysis.setAnalyzer(cameraExecutor) { image ->
                image.use {
                    pendingSnapshots.poll()?.let { id ->
                        val jpeg = runCatching { toJpeg(it) }
                        Bus.replies.tryEmit(Reply(id, jpeg.getOrNull(), jpeg.exceptionOrNull()?.message))
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastFrameAt < FRAME_INTERVAL_MS) return@use
                    lastFrameAt = now
                    val plane = it.planes[0]
                    val buf = plane.buffer
                    buf.rewind()
                    if (buffer.size != buf.remaining()) buffer = ByteArray(buf.remaining())
                    buf.get(buffer)
                    if (detector.process(buffer, it.width, it.height, plane.rowStride)) onMotion()
                }
            }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, analysis)
                cameraBound = true
            }.onFailure { Log.w(TAG, "camera bind failed: ${it.message}"); cameraBound = false }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopMotion() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        cameraBound = false
    }

    private fun onMotion() {
        lifecycleScope.launch {
            Bus.ui.emit(UiCommand.Wake)
            Bus.motion.value = true
            motionClearJob?.cancel()
            motionClearJob = launch { delay(MOTION_HOLD_MS); Bus.motion.value = false }
        }
    }

    /** YUV_420_888 camera frame to an upright JPEG, base64. */
    private fun toJpeg(image: ImageProxy): String {
        val w = image.width
        val h = image.height
        val nv21 = ByteArray(w * h * 3 / 2)
        val y = image.planes[0]
        val u = image.planes[1]
        val v = image.planes[2]
        var pos = 0
        val yBuf = y.buffer
        for (row in 0 until h) {
            yBuf.position(row * y.rowStride)
            yBuf.get(nv21, pos, w)
            pos += w
        }
        val uBuf = u.buffer
        val vBuf = v.buffer
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                nv21[pos++] = vBuf.get(row * v.rowStride + col * v.pixelStride)
                nv21[pos++] = uBuf.get(row * u.rowStride + col * u.pixelStride)
            }
        }
        yBuf.rewind()
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 80, out)
        var bytes = out.toByteArray()
        val rotation = image.imageInfo.rotationDegrees
        if (rotation != 0) {
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
            val o2 = ByteArrayOutputStream()
            rotated.compress(Bitmap.CompressFormat.JPEG, 80, o2)
            src.recycle(); rotated.recycle()
            bytes = o2.toByteArray()
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    companion object {
        const val ACTION_RESTART = "io.hakiosk.app.RESTART"
        const val ACTION_CAMERA = "io.hakiosk.app.CAMERA"
        private const val TAG = "KioskService"
        private const val NOTIFICATION_ID = 1
        private const val FRAME_INTERVAL_MS = 400L
        private const val MOTION_HOLD_MS = 30_000L

        fun start(ctx: Context, restart: Boolean = false, camera: Boolean = false) {
            val i = Intent(ctx, KioskService::class.java)
            if (restart) i.action = ACTION_RESTART else if (camera) i.action = ACTION_CAMERA
            ContextCompat.startForegroundService(ctx, i)
        }
    }
}
