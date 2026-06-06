package com.fadevt.kismetcompanion

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class KismetStatus {
    object Disconnected : KismetStatus()
    object Connecting : KismetStatus()
    object Connected : KismetStatus()
    data class Error(val message: String) : KismetStatus()
}

data class KismetCounts(
    val runTotal: Int = 0,
    val apTotal: Int = 0,
    val packetsTotal: Long = 0,
    val sampledAtMs: Long = 0,
)

/**
 * Kismet's view of GPS state. Pulled from /gps/location.json. `fix` mirrors
 * the protocol's value (0=none, 2=2D, 3=3D). `timeSec` is the GPS module's
 * own timestamp of its last fix — that's what we age against to detect a
 * stuck u-blox even when the rest of Kismet is still happily polling. A
 * default-constructed snapshot (`sampledAtMs=0`) means "we haven't asked
 * Kismet for GPS yet this connection."
 */
data class KismetGpsSnapshot(
    val fix: Int = 0,
    val lat: Double? = null,
    val lon: Double? = null,
    val timeSec: Long = 0,
    val sampledAtMs: Long = 0,
)

/**
 * Connects to Kismet's eventbus websocket and, on each server TIMESTAMP tick,
 * fetches device counts via the REST API. Websocket acts as the heartbeat so
 * we update as fast as the server emits without client-side polling loops.
 */
class KismetClient {

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow<KismetStatus>(KismetStatus.Disconnected)
    val status: StateFlow<KismetStatus> = _status.asStateFlow()

    private val _counts = MutableStateFlow(KismetCounts())
    val counts: StateFlow<KismetCounts> = _counts.asStateFlow()

    private val _gps = MutableStateFlow(KismetGpsSnapshot())
    val gps: StateFlow<KismetGpsSnapshot> = _gps.asStateFlow()

    /**
     * Wall-clock millis since Kismet's reported lat/lon last shifted by more
     * than [KISMET_MOVE_THRESHOLD_M]. Long.MAX_VALUE means "we've never seen
     * Kismet report a position" or "client disconnected."
     *
     * This is the single source of truth for "is Kismet GPS actually live?"
     * — far more useful than `time_sec`, which keeps ticking even when the
     * coordinates are stuck on a stale fix.
     */
    private val _kismetMoveAgeMs = MutableStateFlow(Long.MAX_VALUE)
    val kismetMoveAgeMs: StateFlow<Long> = _kismetMoveAgeMs.asStateFlow()

    private var moveBaseLat: Double? = null
    private var moveBaseLon: Double? = null
    private var moveBaseAtMs: Long = 0L

    private var scope: CoroutineScope? = null
    private var socket: WebSocket? = null
    private var fetchJob: Job? = null
    private var fetchInFlight = false

    fun connect(endpoint: KismetEndpoint) {
        DevLog.event(
            "client_connect_called",
            "host" to endpoint.host,
            "port" to endpoint.port,
            "tls" to endpoint.useTls,
            "configured" to endpoint.isConfigured,
        )
        disconnect()
        if (!endpoint.isConfigured) {
            DevLog.event("client_connect_skip", "reason" to "endpoint_not_configured")
            _status.value = KismetStatus.Error("Host or API key missing")
            return
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        this.scope = scope

        scope.launch {
            while (isActive) {
                DevLog.event("runSession_start", "host" to endpoint.host)
                runSession(endpoint)
                if (!isActive) break
                _status.value = KismetStatus.Disconnected
                DevLog.event("runSession_loop_retry", "delay_ms" to 3_000)
                delay(3_000)
            }
        }
    }

    fun disconnect() {
        scope?.cancel()
        scope = null
        socket?.close(1000, "client disconnect")
        socket = null
        fetchJob?.cancel()
        fetchJob = null
        _status.value = KismetStatus.Disconnected
        // Drop any cached GPS state so the dashboard pill shows "idle / unknown"
        // rather than a stale fix pretending to still be alive after disconnect.
        _gps.value = KismetGpsSnapshot()
        moveBaseLat = null
        moveBaseLon = null
        moveBaseAtMs = 0L
        _kismetMoveAgeMs.value = Long.MAX_VALUE
    }

    private suspend fun runSession(endpoint: KismetEndpoint) {
        _status.value = KismetStatus.Connecting

        scheduleFetch(endpoint)

        val url = "${endpoint.wsBase}/eventbus/events.ws?KISMET=${endpoint.apiKey}"
        val request = Request.Builder().url(url).build()

        val done = kotlinx.coroutines.CompletableDeferred<Unit>()

        val ws = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _status.value = KismetStatus.Connected
                DevLog.event("ws_status", "state" to "connected", "host" to endpoint.host)
                webSocket.send(JSONObject().put("SUBSCRIBE", "TIMESTAMP").toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                scheduleFetch(endpoint)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _status.value = KismetStatus.Disconnected
                DevLog.event("ws_status", "state" to "disconnected", "code" to code, "reason" to reason)
                done.complete(Unit)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "ws failure: ${t.message}")
                _status.value = KismetStatus.Error(t.message ?: t.javaClass.simpleName)
                DevLog.event(
                    "ws_status",
                    "state" to "error",
                    "error" to (t.message ?: t.javaClass.simpleName),
                    "http" to (response?.code ?: "null"),
                )
                done.complete(Unit)
            }
        })
        socket = ws

        try {
            done.await()
        } finally {
            ws.cancel()
            if (socket === ws) socket = null
        }
    }

    private fun scheduleFetch(endpoint: KismetEndpoint) {
        if (fetchInFlight) return
        val scope = scope ?: return
        fetchInFlight = true
        fetchJob = scope.launch {
            try {
                val counts = fetchCounts(endpoint)
                if (counts != null) _counts.value = counts
                val gps = fetchGps(endpoint)
                if (gps != null) {
                    _gps.value = gps
                    updateMoveTracker(gps.lat, gps.lon, System.currentTimeMillis())
                }
            } catch (t: Throwable) {
                Log.w(TAG, "fetch failed: ${t.message}")
            } finally {
                fetchInFlight = false
            }
        }
    }

    /**
     * Maintain the "when did Kismet's position last actually change?" baseline.
     * On the first non-null reading we seed the baseline; subsequent readings
     * either reset it (when coords moved meaningfully) or simply advance the
     * stuck-age. Callers read `kismetMoveAgeMs` to decide whether Kismet GPS
     * is currently trustworthy.
     */
    private fun updateMoveTracker(lat: Double?, lon: Double?, now: Long) {
        if (lat == null || lon == null) return
        val baseLat = moveBaseLat
        val baseLon = moveBaseLon
        if (baseLat == null || baseLon == null) {
            moveBaseLat = lat
            moveBaseLon = lon
            moveBaseAtMs = now
            _kismetMoveAgeMs.value = 0L
            return
        }
        val results = FloatArray(1)
        android.location.Location.distanceBetween(baseLat, baseLon, lat, lon, results)
        if (results[0] > KISMET_MOVE_THRESHOLD_M) {
            moveBaseLat = lat
            moveBaseLon = lon
            moveBaseAtMs = now
            _kismetMoveAgeMs.value = 0L
        } else {
            _kismetMoveAgeMs.value = now - moveBaseAtMs
        }
    }

    private fun fetchCounts(endpoint: KismetEndpoint): KismetCounts? {
        val url = "${endpoint.httpBase}/system/status.json?KISMET=${endpoint.apiKey}"
        val request = Request.Builder().url(url).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w(TAG, "status.json http ${response.code}")
                return null
            }
            val body = response.body?.string() ?: return null
            return parseStatus(body)
        }
    }

    private fun fetchGps(endpoint: KismetEndpoint): KismetGpsSnapshot? {
        val url = "${endpoint.httpBase}/gps/location.json?KISMET=${endpoint.apiKey}"
        val request = Request.Builder().url(url).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w(TAG, "gps/location.json http ${response.code}")
                return null
            }
            val body = response.body?.string() ?: return null
            return parseGps(body)
        }
    }

    private fun parseGps(body: String): KismetGpsSnapshot {
        val o = JSONObject(body)
        val fix = o.optInt("kismet.common.location.fix", 0)
        val timeSec = o.optLong("kismet.common.location.time_sec", 0L)
        // geopoint is [lon, lat] per Kismet convention; tolerate missing.
        val gp = o.optJSONArray("kismet.common.location.geopoint")
        val lon = gp?.takeIf { it.length() >= 2 }?.optDouble(0)?.takeIf { !it.isNaN() }
        val lat = gp?.takeIf { it.length() >= 2 }?.optDouble(1)?.takeIf { !it.isNaN() }
        return KismetGpsSnapshot(
            fix = fix,
            lat = lat,
            lon = lon,
            timeSec = timeSec,
            sampledAtMs = System.currentTimeMillis(),
        )
    }

    private fun parseStatus(body: String): KismetCounts {
        val o = JSONObject(body)
        val run = o.optInt("kismet.system.devices.count", 0)
        val pkts = o.optLong("kismet.system.num_packets", 0L)
        return KismetCounts(
            runTotal = run,
            apTotal = 0,
            packetsTotal = pkts,
            sampledAtMs = System.currentTimeMillis(),
        )
    }

    data class FetchResult(
        val devices: List<KismetAp>,
        val rawCount: Int,
        val bodyBytes: Long,
        val httpCode: Int,
        val view: String,
    ) {
        companion object {
            fun empty(view: String, code: Int = 0) = FetchResult(emptyList(), 0, 0L, code, view)
        }
    }

    /**
     * Fetch APs seen within the last [windowSeconds] seconds.
     *
     * Pulls from the broad `phy-IEEE802.11` view and filters out clients on
     * our side. The narrower `phydot11_accesspoints` view requires kismet's
     * own AP-promotion bar — devices heard for only a handful of packets at
     * highway speed never make it in. Switching to the phy view + client-side
     * filter recovers them: anything 802.11 that isn't classified `Wi-Fi
     * Client` is a candidate AP. This is what wiglecsv export actually sees.
     */
    suspend fun fetchApsInRange(endpoint: KismetEndpoint, windowSeconds: Int = 30): FetchResult {
        val all = fetchDevicesInRange(endpoint, VIEW_WIFI_PHY, windowSeconds)
        val aps = all.devices.filter {
            val t = it.deviceType
            t.isNotBlank() && t != "Wi-Fi Client"
        }
        return all.copy(devices = aps)
    }

    /**
     * Fetch WiFi clients seen in the last [windowSeconds]. Same `phy-IEEE802.11`
     * view as APs; we just keep the other half here.
     */
    suspend fun fetchClientsInRange(endpoint: KismetEndpoint, windowSeconds: Int = 30): FetchResult {
        val all = fetchDevicesInRange(endpoint, VIEW_WIFI_PHY, windowSeconds)
        val clients = all.devices.filter { it.deviceType == "Wi-Fi Client" }
        return all.copy(devices = clients)
    }

    private suspend fun fetchDevicesInRange(
        endpoint: KismetEndpoint,
        view: String,
        windowSeconds: Int,
    ): FetchResult = withContext(Dispatchers.IO) {
        val url = "${endpoint.httpBase}/devices/views/$view/last-time/-$windowSeconds/devices.json" +
            "?KISMET=${endpoint.apiKey}"

        val bodyJson = JSONObject().put("fields", AP_FIELDS).toString()
        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Log.w(TAG, "$view http ${response.code}")
                return@withContext FetchResult.empty(view, response.code)
            }
            val body = response.body?.string() ?: return@withContext FetchResult.empty(view, response.code)
            val parsed = parseAps(body)
            FetchResult(
                devices = parsed,
                rawCount = parsed.size,
                bodyBytes = body.length.toLong(),
                httpCode = response.code,
                view = view,
            )
        }
    }

    suspend fun fetchDataSources(endpoint: KismetEndpoint): List<KismetDataSource> =
        withContext(Dispatchers.IO) {
            val url = "${endpoint.httpBase}/datasource/all_sources.json?KISMET=${endpoint.apiKey}"
            val request = Request.Builder().url(url).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                parseDataSources(body)
            }
        }

    private fun parseDataSources(body: String): List<KismetDataSource> {
        val arr = JSONArray(body)
        val out = ArrayList<KismetDataSource>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val hopVec = o.optJSONArray("kismet.datasource.hop_channels") ?: JSONArray()
            val hopChannels = buildList(hopVec.length()) {
                for (j in 0 until hopVec.length()) {
                    add(hopVec.optString(j, ""))
                }
            }.filter { it.isNotBlank() }
            out.add(
                KismetDataSource(
                    uuid = o.optString("kismet.datasource.uuid", ""),
                    name = o.optString("kismet.datasource.name", ""),
                    interfaceName = o.optString("kismet.datasource.interface", ""),
                    captureInterface = o.optString("kismet.datasource.capture_interface", ""),
                    hardware = o.optString("kismet.datasource.hardware", ""),
                    running = o.optInt("kismet.datasource.running", 0) == 1,
                    paused = o.optInt("kismet.datasource.paused", 0) == 1,
                    inError = o.optInt("kismet.datasource.error", 0) == 1,
                    errorReason = o.optString("kismet.datasource.error_reason", ""),
                    hopping = o.optInt("kismet.datasource.hopping", 0) == 1,
                    channel = o.optString("kismet.datasource.channel", ""),
                    hopChannels = hopChannels,
                    hopRate = o.optDouble("kismet.datasource.hop_rate", 0.0),
                    packets = o.optLong("kismet.datasource.num_packets", 0L),
                    errorPackets = o.optLong("kismet.datasource.num_error_packets", 0L),
                )
            )
        }
        return out
    }

    suspend fun fetchActiveLogs(endpoint: KismetEndpoint): List<KismetActiveLog> =
        withContext(Dispatchers.IO) {
            val url = "${endpoint.httpBase}/logging/active.json?KISMET=${endpoint.apiKey}"
            val request = Request.Builder().url(url).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                val arr = JSONArray(body)
                val out = ArrayList<KismetActiveLog>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    // Class lives nested inside `kismet.log.type_driver`, not flat.
                    val driver = o.optJSONObject("kismet.log.type_driver")
                    val cls = driver?.optString("kismet.logfile.type.class", "") ?: ""
                    out.add(
                        KismetActiveLog(
                            uuid = o.optString("kismet.logfile.uuid", ""),
                            logClass = cls,
                            path = o.optString("kismet.logfile.path", ""),
                            description = o.optString("kismet.logfile.description", ""),
                            open = o.optInt("kismet.logfile.open", 0) == 1,
                        )
                    )
                }
                out
            }
        }

    suspend fun fetchLogDrivers(endpoint: KismetEndpoint): List<KismetLogDriver> =
        withContext(Dispatchers.IO) {
            val url = "${endpoint.httpBase}/logging/drivers.json?KISMET=${endpoint.apiKey}"
            val request = Request.Builder().url(url).build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                val arr = JSONArray(body)
                val out = ArrayList<KismetLogDriver>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    out.add(
                        KismetLogDriver(
                            logClass = o.optString("kismet.logfile.type.class", ""),
                            name = o.optString("kismet.logfile.type.name", ""),
                            description = o.optString("kismet.logfile.type.description", ""),
                            singleton = o.optInt("kismet.logfile.type.singleton", 0) == 1,
                        )
                    )
                }
                out
            }
        }

    suspend fun startLog(endpoint: KismetEndpoint, logClass: String): Boolean =
        withContext(Dispatchers.IO) {
            val url = "${endpoint.httpBase}/logging/by-class/$logClass/start.cmd" +
                "?KISMET=${endpoint.apiKey}"
            val request = Request.Builder()
                .url(url)
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(request).execute().use { it.isSuccessful }
        }

    suspend fun stopLog(endpoint: KismetEndpoint, uuid: String): Boolean =
        withContext(Dispatchers.IO) {
            val url = "${endpoint.httpBase}/logging/by-uuid/$uuid/stop.cmd" +
                "?KISMET=${endpoint.apiKey}"
            val request = Request.Builder()
                .url(url)
                .post("{}".toRequestBody(JSON_MEDIA))
                .build()
            httpClient.newCall(request).execute().use { it.isSuccessful }
        }

    private fun parseAps(body: String): List<KismetAp> {
        val arr = JSONArray(body)
        val out = ArrayList<KismetAp>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val bssid = o.optString("macaddr", "")
            val ssidRaw = o.optString("ssid", "")
            val ssid = if (ssidRaw.isBlank() || ssidRaw == "null") "<hidden>" else ssidRaw
            val signal = o.optInt("signal", Int.MIN_VALUE).let { if (it == Int.MIN_VALUE || it == 0) null else it }
            val channel = o.optString("channel", "")
            val freq = o.optLong("frequency", 0L)
            val manuf = o.optString("manuf", "")
            val crypt = o.optString("crypt", "")
            val last = o.optLong("last_time", 0L)
            val deviceType = o.optString("type", "")
            out.add(
                KismetAp(
                    bssid = bssid,
                    ssid = ssid,
                    signalDbm = signal,
                    channel = channel,
                    frequencyKhz = freq,
                    manuf = manuf,
                    crypt = crypt,
                    lastTime = last,
                    deviceType = deviceType,
                )
            )
        }
        out.sortWith(compareByDescending { it.signalDbm ?: Int.MIN_VALUE })
        return out
    }

    companion object {
        private const val TAG = "KismetClient"
        const val VIEW_APS = "phydot11_accesspoints"
        const val VIEW_WIFI_PHY = "phy-IEEE802.11"
        private const val KISMET_MOVE_THRESHOLD_M = 5f
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val AP_FIELDS: JSONArray = JSONArray().apply {
            fun pair(src: String, alias: String) = JSONArray().put(src).put(alias)
            put(pair("kismet.device.base.macaddr", "macaddr"))
            put(pair("kismet.device.base.signal/kismet.common.signal.last_signal", "signal"))
            put(pair("kismet.device.base.channel", "channel"))
            put(pair("kismet.device.base.frequency", "frequency"))
            put(pair("kismet.device.base.last_time", "last_time"))
            put(pair("kismet.device.base.manuf", "manuf"))
            put(pair("kismet.device.base.crypt", "crypt"))
            put(pair("kismet.device.base.type", "type"))
            put(
                pair(
                    "dot11.device/dot11.device.last_beaconed_ssid_record/dot11.advertisedssid.ssid",
                    "ssid"
                )
            )
        }
    }
}
