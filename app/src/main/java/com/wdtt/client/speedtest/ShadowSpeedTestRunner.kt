package com.wdtt.client.speedtest

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

data class ShadowSpeedServer(
    val id: String,
    val name: String,
    val sponsor: String,
    val country: String,
    val host: String,
    val distanceKm: Double,
    val latencyMs: Double,
) {
    val label: String get() = listOf(name, sponsor).filter { it.isNotBlank() }.joinToString(" · ")
}

data class ShadowSpeedPhase(
    val libraryMbps: Double = 0.0,
    val rawMbps: Double = 0.0,
    val bytes: Long = 0,
    val actualSec: Double = 0.0,
    val windowSec: Double = 0.0,
    val connsUsed: Int = 0,
    val warnings: List<String> = emptyList(),
)

data class ShadowSpeedProgress(
    val state: String = "idle",
    val stage: String = "",
    val error: String = "",
    val serverId: String = "",
    val serverDescription: String = "",
    val serverUrl: String = "",
    val ooklaSeesIp: String = "",
    val ooklaSeesIsp: String = "",
    val pingMs: Double = 0.0,
    val threads: Int = 0,
    val requestedSec: Int = 0,
    val direction: String = "both",
    val mode: String = "",
    val download: ShadowSpeedPhase? = null,
    val upload: ShadowSpeedPhase? = null,
    val engine: String = "",
)

data class ShadowSpeedConfig(
    val serverId: String = "",
    val threads: Int = 4,
    val direction: String = "both",
    val durationSec: Int = 15,
    val research: Boolean = false,
)

object ShadowSpeedTestRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _progress = MutableStateFlow(ShadowSpeedProgress())
    val progress: StateFlow<ShadowSpeedProgress> = _progress.asStateFlow()
    private val _servers = MutableStateFlow<List<ShadowSpeedServer>>(emptyList())
    val servers: StateFlow<List<ShadowSpeedServer>> = _servers.asStateFlow()
    private val _serverError = MutableStateFlow("")
    val serverError: StateFlow<String> = _serverError.asStateFlow()
    private val _loadingServers = MutableStateFlow(false)
    val loadingServers: StateFlow<Boolean> = _loadingServers.asStateFlow()

    @Volatile private var process: Process? = null
    private var task: Job? = null

    @Synchronized
    fun start(context: Context, config: ShadowSpeedConfig) {
        if (_loadingServers.value || process?.isAlive == true) {
            _progress.value = _progress.value.copy(state = "error", error = "Загрузка серверов ещё выполняется")
            return
        }
        task?.cancel()
        _progress.value = ShadowSpeedProgress(state = "running", stage = "ping")
        task = scope.launch {
            val json = JSONObject()
                .put("server_id", config.serverId)
                .put("threads", config.threads)
                .put("direction", config.direction)
                .put("duration_sec", config.durationSec)
                .put("research", config.research)
                .toString()
            runProcess(context, listOf("-speedtest-run", json), "SPEEDTEST|") { payload ->
                _progress.value = parseProgress(JSONObject(payload))
            }
            val last = _progress.value
            if (last.state == "running") {
                _progress.value = last.copy(state = "error", error = "Тест скорости был прерван")
            }
        }
    }

    @Synchronized
    fun cancel() {
        process?.destroy()
        process = null
        val last = _progress.value
        if (last.state == "running") {
            _progress.value = last.copy(state = "error", error = "Тест остановлен")
        }
    }

    @Synchronized
    fun loadServers(context: Context, query: String = "") {
        if (_loadingServers.value || process?.isAlive == true) return
        _loadingServers.value = true
        _serverError.value = ""
        scope.launch {
            val args = if (query.isBlank()) listOf("-speedtest-servers") else listOf("-speedtest-find", query.trim())
            runProcess(context, args, "SPEEDTEST_SERVERS|") { payload ->
                val root = JSONObject(payload)
                val error = root.optString("error")
                if (error.isNotBlank()) {
                    _serverError.value = error
                } else {
                    val array = root.optJSONArray("servers")
                    _servers.value = buildList {
                        if (array != null) for (i in 0 until array.length()) {
                            val row = array.getJSONObject(i)
                            add(
                                ShadowSpeedServer(
                                    id = row.optString("id"),
                                    name = row.optString("name"),
                                    sponsor = row.optString("sponsor"),
                                    country = row.optString("country"),
                                    host = row.optString("host"),
                                    distanceKm = row.optDouble("distance_km"),
                                    latencyMs = row.optDouble("latency_ms"),
                                )
                            )
                        }
                    }.sortedWith(compareBy<ShadowSpeedServer> { if (it.latencyMs > 0) it.latencyMs else Double.MAX_VALUE }.thenBy { it.name })
                }
            }
            _loadingServers.value = false
        }
    }

    private fun runProcess(
        context: Context,
        args: List<String>,
        prefix: String,
        consume: (String) -> Unit,
    ) {
        try {
            val binary = File(context.applicationInfo.nativeLibraryDir, "libshadowcore.so")
            val pb = ProcessBuilder(listOf(binary.absolutePath) + args)
                .directory(context.filesDir)
                .redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
            val child = pb.start()
            process = child
            child.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    if (line.startsWith(prefix)) {
                        val payload = line.removePrefix(prefix)
                        consume(payload)
                    }
                }
            }
            child.waitFor()
        } catch (t: Throwable) {
            if (prefix == "SPEEDTEST|") {
                _progress.value = _progress.value.copy(state = "error", error = t.message ?: "Не удалось запустить тест")
            } else {
                _serverError.value = t.message ?: "Не удалось загрузить серверы"
            }
        } finally {
            process = null
        }
    }

    private fun parseProgress(root: JSONObject): ShadowSpeedProgress = ShadowSpeedProgress(
        state = root.optString("state", "idle"),
        stage = root.optString("stage"),
        error = root.optString("error"),
        serverId = root.optString("server_id"),
        serverDescription = root.optString("server_desc"),
        serverUrl = root.optString("server_url"),
        ooklaSeesIp = root.optString("ookla_sees_ip"),
        ooklaSeesIsp = root.optString("ookla_sees_isp"),
        pingMs = root.optDouble("ping_ms"),
        threads = root.optInt("threads"),
        requestedSec = root.optInt("requested_sec"),
        direction = root.optString("direction", "both"),
        mode = root.optString("mode"),
        download = root.optJSONObject("download")?.let(::parsePhase),
        upload = root.optJSONObject("upload")?.let(::parsePhase),
        engine = root.optString("engine"),
    )

    private fun parsePhase(root: JSONObject): ShadowSpeedPhase {
        val warnings = root.optJSONArray("warnings")?.let { array ->
            List(array.length()) { index -> array.optString(index) }
        }.orEmpty()
        return ShadowSpeedPhase(
            libraryMbps = root.optDouble("library_mbps"),
            rawMbps = root.optDouble("raw_mbps"),
            bytes = root.optLong("bytes"),
            actualSec = root.optDouble("actual_sec"),
            windowSec = root.optDouble("window_sec"),
            connsUsed = root.optInt("conns_used"),
            warnings = warnings,
        )
    }
}
