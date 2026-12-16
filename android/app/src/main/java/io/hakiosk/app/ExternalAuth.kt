package io.hakiosk.app

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Signs the dashboard in without a login screen, the way the Companion app does: the HA frontend
 * sees `window.externalApp` and asks it for access tokens. They come from the HA Kiosk
 * integration (user "HA Kiosk"), requested with this tablet's device token.
 */
class ExternalAuth(private val webView: WebView, private val prefs: Prefs, private val scope: CoroutineScope) {
    private val main = Handler(Looper.getMainLooper())
    private var cached: Pair<String, Long>? = null // token, valid until (elapsedRealtime)

    @JavascriptInterface
    fun getExternalAuth(payload: String) {
        val p = runCatching { JSONObject(payload) }.getOrNull() ?: return
        val callback = p.optString("callback").takeIf { it.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$")) } ?: return
        val force = p.optBoolean("force", false)
        main.post {
            // Only for the Home Assistant this tablet is paired with.
            if (!onHa()) { answer(callback, false, null); return@post }
            scope.launch {
                val result = runCatching { token(force) }
                    .onFailure { Log.w(TAG, "auth token: ${it.message}") }.getOrNull()
                answer(callback, result != null, result)
            }
        }
    }

    @JavascriptInterface
    fun revokeExternalAuth(payload: String) {
        val callback = runCatching { JSONObject(payload).optString("callback") }.getOrNull()
            ?.takeIf { it.matches(Regex("^[A-Za-z_][A-Za-z0-9_]*$")) } ?: return
        cached = null
        main.post { answer(callback, true, null) }
    }

    private fun onHa(): Boolean {
        val page = HaDiscovery.hostOf(webView.url ?: return false)
        return page != null && page == HaDiscovery.hostOf(prefs.haUrl)
    }

    private suspend fun token(force: Boolean): JSONObject = withContext(Dispatchers.IO) {
        val now = SystemClock.elapsedRealtime()
        cached?.let { (t, until) -> if (!force && now < until) return@withContext JSONObject(t) }
        val body = JSONObject().put("device_id", prefs.deviceId).toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("${prefs.haUrl}/api/ha_kiosk/auth_token")
            .header("Authorization", "Bearer ${prefs.token}").post(body).build()
        client.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) error("HTTP ${r.code} $text")
            val o = JSONObject(text)
            val result = JSONObject().put("access_token", o.getString("access_token")).put("expires_in", o.optInt("expires_in", 1800))
            // Hand out the same token until a minute before it expires.
            cached = result.toString() to now + (result.getInt("expires_in") - 60).coerceAtLeast(0) * 1000L
            result
        }
    }

    private fun answer(callback: String, ok: Boolean, data: JSONObject?) = main.post {
        webView.evaluateJavascript("window.$callback && window.$callback($ok, ${data ?: "null"});", null)
    }

    companion object {
        private const val TAG = "ExternalAuth"
        private val client = OkHttpClient()
        const val JS_NAME = "externalApp"
    }
}
