package io.hakiosk.app

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address

/**
 * Finds Home Assistant on the local network when its name (usually homeassistant.local) cannot be
 * resolved. Android's own DNS often does not resolve mDNS ".local" names, but HA announces itself
 * as the DNS-SD service "_home-assistant._tcp" (zeroconf), which Android's NsdManager can find.
 */
object HaDiscovery {
    private const val TAG = "HaDiscovery"
    private const val SERVICE = "_home-assistant._tcp."

    /** One HA instance seen on the network. */
    data class Found(val ip: String, val port: Int, val uuid: String?, val internalUrl: String?, val baseUrl: String?)

    /** Pick our HA: same instance id, else same host name in its URLs, else the only one. */
    fun choose(found: List<Found>, wantedHost: String?, uuid: String?): Found? {
        if (!uuid.isNullOrBlank()) found.firstOrNull { it.uuid == uuid }?.let { return it }
        if (!wantedHost.isNullOrBlank()) {
            found.firstOrNull { f ->
                listOfNotNull(f.internalUrl, f.baseUrl).any { hostOf(it).equals(wantedHost, ignoreCase = true) }
            }?.let { return it }
        }
        return found.distinctBy { it.uuid ?: it.ip }.singleOrNull()
    }

    fun hostOf(url: String): String? = runCatching { Uri.parse(url).host }.getOrNull()
        ?: Regex("^[a-z]+://([^/:]+)").find(url)?.groupValues?.get(1)

    fun isIp(host: String?) = host != null && (host.matches(Regex("^[0-9.]+$")) || host.contains(':'))

    private val mutex = Mutex()
    @Volatile private var lastRun = 0L

    /**
     * Point [Prefs.haUrl] at the IP address of our HA if it can be found. Returns true when the
     * address changed. Rate-limited to one search per 30 s; callers may run concurrently.
     */
    suspend fun recover(ctx: Context, prefs: Prefs): Boolean = mutex.withLock {
        val now = System.currentTimeMillis()
        if (now - lastRun < 30_000) return@withLock false
        lastRun = now
        val nameUrl = prefs.haUrlName.ifBlank { prefs.haUrl }
        val wantedHost = hostOf(nameUrl)
        if (isIp(wantedHost) && prefs.haUuid.isBlank()) return@withLock false // nothing to look up
        val found = discover(ctx)
        Log.i(TAG, "found ${found.size} HA instance(s): $found")
        val pick = choose(found, wantedHost.takeUnless { isIp(it) }, prefs.haUuid.ifBlank { null })
            ?: return@withLock false
        val scheme = Uri.parse(nameUrl).scheme ?: "http"
        val newUrl = "$scheme://${pick.ip}:${pick.port}"
        if (newUrl == prefs.haUrl) return@withLock false
        if (!isIp(wantedHost)) prefs.haUrlName = nameUrl
        prefs.haUrl = newUrl
        Log.i(TAG, "Home Assistant now at $newUrl (was $nameUrl)")
        true
    }

    /** Browse for HA instances for up to [timeoutMs] and resolve them (one at a time). */
    @Suppress("DEPRECATION")
    suspend fun discover(ctx: Context, timeoutMs: Long = 8_000): List<Found> = withContext(Dispatchers.IO) {
        val nsd = ctx.getSystemService(NsdManager::class.java) ?: return@withContext emptyList()
        val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { seen.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { Log.w(TAG, "discovery failed $code"); seen.close() }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }
        val result = mutableListOf<Found>()
        runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "discover: ${it.message}"); return@withContext emptyList() }
        try {
            withTimeoutOrNull(timeoutMs) {
                for (info in seen) resolve(nsd, info)?.let { result += it }
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        result
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): Found? {
        val done = Channel<NsdServiceInfo?>(1)
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) { done.trySend(null) }
            override fun onServiceResolved(i: NsdServiceInfo) { done.trySend(i) }
        })
        val r = withTimeoutOrNull(3_000) { done.receive() } ?: return null
        val host = r.host ?: return null
        val ip = (host as? Inet4Address)?.hostAddress ?: host.hostAddress ?: return null
        fun attr(key: String) = r.attributes[key]?.let { String(it) }?.takeIf { it.isNotBlank() }
        return Found(ip, r.port, attr("uuid"), attr("internal_url"), attr("base_url"))
    }
}
