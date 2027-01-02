package com.wdtt.client

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Проверка соединения для отдельного профиля (вкладка «Профили»).
 *
 * Запускает Go-клиент (-diag или -check-workspace) отдельным процессом — туннель не
 * трогается, можно проверить любой профиль, даже когда подключён другой.
 * Параметры те же, с которыми профиль подключался бы сейчас: режим, порты,
 * транспорт и свои адреса TURN, маскировка, DNS (с запасным DNS сети),
 * ключ сервера из ссылки.
 */
object ProfileDiagnostics {
    private val states = mutableStateMapOf<String, DiagnosticsState>()
    private data class Attempt(val fingerprint: String, val id: String = java.util.UUID.randomUUID().toString())
    private val latest = mutableStateMapOf<String, Attempt>()

    // Keep no raw profile secrets in result keys. An older process can
    // finish after the source changed, but cannot update the new verdict.
    internal fun key(profile: ConnectionProfile, hashes: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        with(profile) {
            for (field in listOf(id, peer, password, vkHashSource.name, vkAuthorizationMode.name,
                    workspaceCallLink, hashes, invitationId, managedSubId, managedConfigRevision.toString(),
                    serverDirectPort.toString(), serverRawPort.toString(), serverWgPort.toString())) {
                val bytes = field.toByteArray()
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
                digest.update(bytes)
            }
        }
        return java.util.Base64.getEncoder().encodeToString(digest.digest())
    }

    fun state(profile: ConnectionProfile, globalHashes: String): DiagnosticsState? {
        val attempt = latest[profile.id] ?: return null
        if (attempt.fingerprint != key(profile, profile.effectiveVkHashes(globalHashes))) return null
        return states[attempt.id]
    }

    fun isRunning(profile: ConnectionProfile, globalHashes: String): Boolean =
        state(profile, globalHashes)?.let { it.running || it.requested } == true

    private const val TIMEOUT_MS = 60_000L

    /** Converts a native process that emitted no DIAG verdict into an actionable UI verdict. */
    internal fun nativeFailureVerdict(exitCode: Int?, timedOut: Boolean, output: String?): DiagVerdict {
        val detail = output?.trim()?.takeIf { it.isNotBlank() }?.takeLast(240)
        val text = when {
            timedOut -> "Native-проверка не завершилась за отведённое время. Проверьте сеть и повторите попытку."
            detail != null -> "Native-проверка завершилась без результата (код ${exitCode ?: "неизвестен"}): $detail"
            else -> "Native-проверка завершилась без результата (код ${exitCode ?: "неизвестен"}). Проверьте установленные компоненты и повторите попытку."
        }
        return DiagVerdict(
            code = if (timedOut) "native_timeout" else "native_no_output",
            severity = DiagSeverity.ERROR,
            title = if (timedOut) "Проверка не завершилась" else "Диагностика не вернула результат",
            text = text,
            actions = listOf("reconnect"),
            facts = buildMap {
                put("exit_code", exitCode?.toString() ?: "unknown")
                detail?.let { put("native_output", it) }
            },
        )
    }

    private fun isRunning(attemptId: String): Boolean =
        states[attemptId]?.let { it.running || it.requested } == true

    /**
     * Запускает проверку и ждёт итога. Возвращает задержку до сервера в мс
     * (если сервер ответил) или -1.
     */
    suspend fun run(context: Context, profile: ConnectionProfile, hashes: String): Long {
        val attempt = Attempt(key(profile, hashes))
        val id = attempt.id
        val started = withContext(Dispatchers.Main) {
            val current = latest[profile.id]
            if (current != null && current.fingerprint == attempt.fingerprint && isRunning(current.id)) false else {
                latest.put(profile.id, attempt)?.let { states.remove(it.id) }
                states[id] = DiagnosticsState(requested = true)
                true
            }
        }
        if (!started) return -1L
        return try {
            runCheck(context, profile, hashes, id)
        } catch (e: kotlinx.coroutines.CancellationException) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                if (isRunning(id)) states.remove(id)
            }
            throw e
        } catch (_: Exception) {
            finishWithError(id, "Проверка прервана", "Повторите проверку подключения.")
            -1L
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) {
                if (latest[profile.id] != attempt) states.remove(id)
            }
        }
    }

    private suspend fun runCheck(context: Context, profile: ConnectionProfile, hashes: String, id: String): Long {
        val workspace = profile.vkHashSource == VKHashSource.WORKSPACE
        if (workspace) {
            profile.connectionValidationIssue("")?.let {
                finishWithError(id, "Проверьте параметры WorkSpace", it)
                return -1L
            }
            if (context.getSystemService(android.net.ConnectivityManager::class.java)?.activeNetwork == null) {
                finishWithError(id, "Нет подключения к сети", "Включите Wi-Fi или мобильный интернет и повторите проверку.")
                return -1L
            }
        }
        if (profile.vkHashSource == VKHashSource.SERVER) {
            finishWithError(
                id,
                "Проверка находится в VK сервера",
                "Откройте подключение → VK сервера → Проверить все хеши. Обычная проверка не получает серверные TURN-реквизиты.",
            )
            return -1
        }
        val store = SettingsStore(context)
        val useCore = SettingsStore.normalizeConnectionMode(store.connectionMode.first()) == SettingsStore.CONNECTION_MODE_VPN
        val privateInput = if (workspace || useCore) {
            if (!useCore) {
                finishWithError(id, "Для проверки WorkSpace выберите режим VPN", "Откройте настройки параметров VPN.")
                return -1L
            }
            val managedPorts = profile.serverWgPort > 0 || profile.serverRawPort > 0 || profile.serverDirectPort > 0
            val manual = managedPorts || store.manualPortsEnabled.first()
            val peer = if (store.noDtlsEnabled.first()) {
                val port = profile.serverDirectPort.takeIf { it > 0 } ?: if (manual) store.serverDirectPort.first() else 56002
                PeerAddress.withPort(profile.peer, port)
            } else {
                PeerAddress.ensurePort(profile.peer, if (manual && !managedPorts) store.serverDtlsPort.first() else 56000)
            }
            val turn = store.turnHosts.first()
            val transport = SettingsStore.normalizeTurnTransport(store.turnTransport.first())
            val target = AppDnsResolver.preparedPeer(store.resolveGoDnsArg(), peer)
            if (workspace) workspaceRequest(profile, target, turn, transport)
            else {
                val rooms = VkRoomPool.parse(hashes)
                if (rooms.isEmpty() || rooms.size > SettingsStore.MAX_VK_HASHES || profile.password.isBlank()) {
                    finishWithError(id, "Нет данных для проверки", "Проверьте пароль и ссылки VK.")
                    return -1L
                }
                if (VkApiSessionStore(context).load() != null) {
                    try {
                        VkSessionRenewal.ensureFresh(context)
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) {
                        finishWithError(id, "Проверка входа VK", VkSessionRenewal.userMessage(e))
                        return -1L
                    }
                }
                val credential = VkSelectedCredential.usable(context)
                if (credential == null) {
                    finishWithError(id, "Нет действующей сессии VK", "Войдите в VK и повторите проверку.")
                    return -1L
                }
                accountRequest(target, profile.password, turn, transport, rooms, credential)
            }
        } else null
        val cmd = if (useCore) {
            val core = File(context.applicationInfo.nativeLibraryDir, "libshadowcore.so")
            if (!core.isFile || privateInput == null) {
                finishWithError(id, "Проверка подключения недоступна", "Проверьте ссылку и версию приложения.")
                return -1L
            }
            listOf(core.absolutePath, if (workspace) "-check-workspace" else "-check-account")
        } else buildCommand(context, profile, hashes)
        if (cmd == null) {
            finishWithError(id, "Нет данных для проверки", "Укажите сервер, пароль и VK-хеш профиля.")
            return -1
        }

        return withContext(Dispatchers.IO) {
            val process = runCatching {
                ProcessBuilder(cmd)
                    .directory(context.filesDir)
                    .redirectErrorStream(true)
                    .apply { environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir }
                    .start()
            }.getOrElse {
                finishWithError(id, "Проверка не запустилась", "Не удалось запустить модуль проверки.")
                return@withContext -1L
            }
            try {
                val nativeOutput = ArrayList<String>(8)
                var killedByTimeout = false
                coroutineScope {
                    // Чтение потока блокирующее и таймаутом не прерывается —
                    // по таймауту убиваем процесс, и чтение закончится само.
                    val killer = launch {
                        delay(TIMEOUT_MS)
                        killedByTimeout = true
                        process.destroyForcibly()
                    }
                    // Send the private link and password only over the child process pipe.
                    if (privateInput != null) {
                        process.outputStream.bufferedWriter().use { it.write(privateInput) }
                    }
                    process.inputStream.bufferedReader().useLines { lines ->
                        for (line in lines) {
                            val trimmed = line.trim()
                            if (!trimmed.startsWith(ConnectionDiagnostics.LINE_PREFIX)) {
                                if (!useCore && trimmed.isNotBlank()) {
                                    nativeOutput += trimmed.takeLast(240)
                                    if (nativeOutput.size > 8) nativeOutput.removeAt(0)
                                }
                                continue
                            }
                            withContext(Dispatchers.Main) {
                                val current = states[id] ?: DiagnosticsState()
                                ConnectionDiagnostics.apply(current, trimmed)?.let { states[id] = it }
                            }
                        }
                    }
                    killer.cancel()
                }
                val exitCode = runCatching { process.exitValue() }.getOrNull()
                withContext(Dispatchers.Main) {
                    val st = states[id] ?: DiagnosticsState()
                    if (st.verdict == null) {
                        states[id] = st.copy(
                            verdict = nativeFailureVerdict(exitCode, killedByTimeout, nativeOutput.lastOrNull()),
                        )
                    }
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            withContext(Dispatchers.Main) {
                val st = states[id] ?: DiagnosticsState()
                if (st.running || st.requested || st.verdict == null) {
                    // Процесс завершился без итога (таймаут, падение).
                    states[id] = st.copy(
                        running = false,
                        requested = false,
                        finishedAtMs = System.currentTimeMillis(),
                        steps = st.steps.map {
                            if (it.state == DiagStepState.RUNNING) it.copy(state = DiagStepState.SKIP, text = "не завершено") else it
                        },
                    )
                }
            }
            val verdict = states[id]?.verdict
            val rtt = verdict?.facts?.get(if (workspace) "handshake_ms" else "rtt_ms")?.toLongOrNull()
            if (rtt != null && verdict.severity != DiagSeverity.ERROR) rtt else -1L
        }
    }

    private suspend fun finishWithError(id: String, title: String, text: String) {
        withContext(Dispatchers.Main) {
            val now = System.currentTimeMillis()
            states[id] = DiagnosticsState(
                runId = now,
                trigger = "manual",
                startedAtMs = now,
                finishedAtMs = now,
                verdict = DiagVerdict("config", DiagSeverity.ERROR, title, text, emptyList(), emptyMap()),
            )
        }
    }

    internal fun accountRequest(peer: String, password: String, turn: String, transport: String,
                                rooms: List<String>, credential: VkSelectedCredential): String =
        org.json.JSONObject().put("peer", peer).put("password", password)
            .put("turn", turn.trim()).put("transport", transport).put("links", org.json.JSONArray(rooms))
            .apply {
                when (credential) {
                    is VkSelectedCredential.Api -> {
                        put("token", credential.session.token)
                        credential.session.expiresAtSeconds?.let { put("expiry", it.toLong()) }
                    }
                    is VkSelectedCredential.Cookie -> put("cookie", credential.header)
                }
            }.toString()

    internal fun workspaceRequest(profile: ConnectionProfile, peer: String, turn: String, transport: String): String? {
        if (profile.vkHashSource != VKHashSource.WORKSPACE || peer.isBlank() || profile.password.isBlank()) return null
        val link = WorkspaceCallLink.validated(profile.workspaceCallLink) ?: return null
        return org.json.JSONObject()
            .put("peer", peer)
            .put("password", profile.password)
            .put("link", link)
            .put("turn", turn.trim())
            .put("transport", transport)
            .toString()
    }

    private suspend fun buildCommand(context: Context, profile: ConnectionProfile, hashes: String): List<String>? {
        val binary = File(context.applicationInfo.nativeLibraryDir, "libclient.so")
        if (!binary.exists()) return null
        val hashList = VkRoomPool.parse(hashes)
        if (profile.peer.isBlank() || profile.password.isBlank() || hashList.isEmpty()) return null
        if (hashList.size > SettingsStore.MAX_VK_HASHES) return null

        val store = SettingsStore(context)
        val mode = SettingsStore.normalizeConnectionMode(store.connectionMode.first())
        val isRaw = mode == SettingsStore.CONNECTION_MODE_RAWTUN
        val noDtls = !isRaw && store.noDtlsEnabled.first()
        val manualPorts = store.manualPortsEnabled.first()
        val dtlsPort = if (manualPorts) store.serverDtlsPort.first() else 56000
        val directPort = if (manualPorts) store.serverDirectPort.first() else 56002
        val rawPort = if (manualPorts) store.serverRawPort.first() else 56003
        // Порт — как при подключении (TunnelService): у WG — из адреса профиля,
        // если он там есть; у Raw/Direct — из настроек.
        val peer = when {
            isRaw -> PeerAddress.withPort(profile.peer, rawPort)
            noDtls -> PeerAddress.withPort(profile.peer, directPort)
            else -> PeerAddress.ensurePort(profile.peer, dtlsPort)
        }
        val profileDtlsPort = PeerAddress.port(profile.peer) ?: dtlsPort

        val deviceId = DeviceIdentity.stableUuid(context)

        return buildList {
            add(binary.absolutePath)
            add("-diag")
            addAll(listOf("-peer", peer))
            addAll(listOf("-vk", hashList.joinToString(",")))
            addAll(listOf("-password", profile.password))
            addAll(listOf("-device-id", deviceId))
            addAll(listOf("-mode", if (isRaw) "rawtun" else "vpn"))
            if (noDtls) add("-notls")
            addAll(listOf("-obfs", SettingsStore.normalizeObfsMode(store.obfsMode.first())))
            addAll(listOf("-turn-transport", SettingsStore.normalizeTurnTransport(store.turnTransport.first())))
            store.turnHosts.first().trim().takeIf { it.isNotEmpty() }?.let { addAll(listOf("-turn", it)) }
            addAll(listOf("-go-dns", store.resolveGoDnsArg()))
            NetworkDns.current(context).takeIf { it.isNotEmpty() }?.let {
                addAll(listOf("-dns-fallback", it.joinToString(",")))
            }
            addAll(listOf("-diag-ports", "dtls=$profileDtlsPort,direct=$directPort,raw=$rawPort"))
            profile.diagKey.takeIf { it.isNotBlank() }?.let { addAll(listOf("-diag-key", it)) }
        }
    }
}
