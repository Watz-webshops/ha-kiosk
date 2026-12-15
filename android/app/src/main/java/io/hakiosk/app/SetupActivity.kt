package io.hakiosk.app

import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputType
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** First start: pair with Home Assistant using the code from the "Kiosk-app" panel. */
class SetupActivity : ComponentActivity() {
    private lateinit var prefs: Prefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

        // hakiosk://pair?url=...&code=... (button or QR in the HA panel)
        val link = intent?.data
        val linkUrl = link?.getQueryParameter("url")
        val linkCode = link?.getQueryParameter("code")
        val linkName = link?.getQueryParameter("name")?.take(60)?.takeIf { it.isNotBlank() }

        val form = Form(this)
        form.title("HA Kiosk koppelen")
        form.text("Open in Home Assistant de pagina Kiosk-app in de zijbalk en tik op Koppelcode maken.")
        val url = form.field("Adres van Home Assistant", linkUrl ?: prefs.haUrl.ifBlank { "http://homeassistant.local:8123" }, InputType.TYPE_TEXT_VARIATION_URI)
        val code = form.field("Koppelcode (6 cijfers)", linkCode ?: "", InputType.TYPE_CLASS_NUMBER)
        val name = form.field("Naam van deze tablet", linkName ?: prefs.deviceName)
        val status = form.text("")
        val button = form.button("Koppelen") {}
        button.setOnClickListener {
            button.isEnabled = false
            status.setTextColor(Color.parseColor("#C8CDD3"))
            status.text = "Bezig…"
            lifecycleScope.launch {
                val result = pair(Prefs.normalizeBaseUrl(url.text.toString()), code.text.toString().trim(), name.text.toString().trim())
                button.isEnabled = true
                if (result == null) {
                    KioskService.start(this@SetupActivity, restart = true)
                    startActivity(Intent(this@SetupActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
                    if (!Launcher.autostartOk(this@SetupActivity)) startActivity(Intent(this@SetupActivity, StartupCheckActivity::class.java))
                    finish()
                } else {
                    status.setTextColor(Color.parseColor("#FF6B6B"))
                    status.text = result
                }
            }
        }
        setContentView(form.root)

        if (linkUrl != null && linkCode != null) button.performClick()
    }

    /** Returns null on success, else an error message. */
    private suspend fun pair(baseUrl: String, code: String, name: String): String? = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || code.length != 6) return@withContext "Vul het adres en de 6-cijferige code in"
        val body = JSONObject()
            .put("code", code)
            .put("device_id", prefs.deviceId)
            .put("name", name.ifBlank { prefs.deviceName })
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .toString().toRequestBody("application/json".toMediaType())
        try {
            OkHttpClient().newCall(Request.Builder().url("$baseUrl/api/ha_kiosk/pair").post(body).build()).execute().use { r ->
                val text = r.body?.string().orEmpty()
                when {
                    r.code == 404 -> "Integratie HA Kiosk niet gevonden op dit adres"
                    !r.isSuccessful -> runCatching { JSONObject(text).getString("message") }.getOrDefault("Fout ${r.code}")
                    else -> {
                        prefs.haUrl = baseUrl
                        prefs.deviceName = name.ifBlank { prefs.deviceName }
                        prefs.token = JSONObject(text).getString("token")
                        null
                    }
                }
            }
        } catch (e: Exception) {
            "Kan Home Assistant niet bereiken: ${e.message}"
        }
    }
}
