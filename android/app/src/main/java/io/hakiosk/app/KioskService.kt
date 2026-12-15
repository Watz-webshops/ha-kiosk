package io.hakiosk.app

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Foreground service: live connection with Home Assistant, sensors (battery, light, camera
 * motion) and text-to-speech. Screen commands are passed to MainActivity through [Bus].
 */
class KioskService : LifecycleService(), SensorEventListener {
    private lateinit var prefs: Prefs
    private lateinit var ha: HaConnection
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var battery: Int? = null
    private var charging: Boolean? = null
    private var light: Float? = null
    private var lastSentLight: Float? = null

    private val detector = MotionDetector()
    private val cameraExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    private var lastFrameAt = 0L
    private var motionClearJob: Job? = null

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

        ha = HaConnection(prefs, lifecycleScope, onConnected = ::sendState, onCommand = ::handleCommand)
        ha.start()

        // Send state whenever the screen or motion changes, and every minute as a heartbeat.
        lifecycleScope.launch { combine(Bus.screen, Bus.motion) { _, _ -> }.collect { sendState() } }
        lifecycleScope.launch { while (true) { delay(60_000); sendState() } }
        // Hourly update check (installs only when the integration offers a newer version).
        lifecycleScope.launch { while (true) { delay(3_600_000); Updater.installIfNewer(this@KioskService, prefs) } }

        startMotion()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Called again from the activity in the foreground: upgrade to the camera type if allowed.
        goForeground()
        if (intent?.action == ACTION_RESTART) {
            ha.stop(); ha.start()
            stopMotion(); startMotion()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        ha.stop()
        stopMotion()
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
        val newBattery = if (level >= 0) level * 100 / scale else null
        val newCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (newBattery != battery || newCharging != charging) {
            battery = newBattery
            charging = newCharging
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

    private fun sendState() {
        if (!::ha.isInitialized) return
        val screen = Bus.screen.value
        lastSentLight = light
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
            "speak" -> speak(p.optString("text"))
            "set_config" -> applySettings(p.optJSONObject("settings") ?: return)
            "install_update" -> Log.i(TAG, Updater.installIfNewer(this, prefs, force = true))
            else -> Log.w(TAG, "unknown command ${cmd.name}")
        }
    }

    private suspend fun applySettings(json: org.json.JSONObject) {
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
        Bus.ui.emit(UiCommand.SettingsChanged(dashboardChanged = new.dashboardPath != old.dashboardPath))
        sendState()
    }

    private fun speak(text: String) {
        if (text.isBlank()) return
        if (!ttsReady) { Log.w(TAG, "TTS not ready"); return }
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "ha-${System.currentTimeMillis()}")
    }

    // ---- camera motion detection ------------------------------------------------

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
                        .setResolutionStrategy(ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            var buffer = ByteArray(0)
            analysis.setAnalyzer(cameraExecutor) { image ->
                image.use {
                    val now = System.currentTimeMillis()
                    if (now - lastFrameAt < FRAME_INTERVAL_MS) return@use
                    lastFrameAt = now
                    val plane = it.planes[0]
                    val buf = plane.buffer
                    if (buffer.size != buf.remaining()) buffer = ByteArray(buf.remaining())
                    buf.get(buffer)
                    if (detector.process(buffer, it.width, it.height, plane.rowStride)) onMotion()
                }
            }
            runCatching {
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, analysis)
            }.onFailure { Log.w(TAG, "camera bind failed: ${it.message}") }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopMotion() {
        cameraProvider?.unbindAll()
        cameraProvider = null
    }

    private fun onMotion() {
        lifecycleScope.launch {
            Bus.ui.emit(UiCommand.Wake)
            Bus.motion.value = true
            motionClearJob?.cancel()
            motionClearJob = launch { delay(MOTION_HOLD_MS); Bus.motion.value = false }
        }
    }

    companion object {
        const val ACTION_RESTART = "io.hakiosk.app.RESTART"
        private const val TAG = "KioskService"
        private const val NOTIFICATION_ID = 1
        private const val FRAME_INTERVAL_MS = 400L
        private const val MOTION_HOLD_MS = 30_000L

        fun start(ctx: Context, restart: Boolean = false) {
            val i = Intent(ctx, KioskService::class.java)
            if (restart) i.action = ACTION_RESTART
            ContextCompat.startForegroundService(ctx, i)
        }
    }
}
