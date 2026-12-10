package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

data class HashCheckResult(
    val hash: String,
    val status: String,
    val message: String,
)

object HashCheckHelper {
    /**
     * Проверяет VK-хеши через libclient.so `-check-hashes`.
     * Порядок слотов в [hashes] = Pair(slot, hash), slot обычно 1..4.
     * [onUpdate] вызывается с Main не гарантируется — обновляйте UI через callback сами.
     */
    suspend fun checkHashes(
        context: Context,
        hashes: List<Pair<Int, String>>,
        captchaMode: String = "auto",
        vkAnonPath: String = "vkcalls",
        goDnsArg: String = "yandex",
        authorizationMode: VKAuthorizationMode = VKAuthorizationMode.AUTOMATIC,
        onUpdate: (Int, HashCheckResult) -> Unit = { _, _ -> },
    ): Map<Int, HashCheckResult> {
        if (hashes.isEmpty()) return emptyMap()

        if (authorizationMode == VKAuthorizationMode.AUTHORIZED) {
            return checkAuthorizedHashes(context, hashes, onUpdate)
        }

        val anonymous = checkAnonymousHashes(
            context = context,
            hashes = hashes,
            captchaMode = captchaMode,
            vkAnonPath = vkAnonPath,
            goDnsArg = goDnsArg,
            onUpdate = onUpdate,
        )
        if (authorizationMode != VKAuthorizationMode.AUTOMATIC) return anonymous

        val authRequired = hashes.filter { (slot, _) ->
            anonymous[slot]?.let { result ->
                result.status == "auth_required" || isVkAuthRequiredHashCheck(result.message)
            } == true
        }
        if (authRequired.isEmpty()) return anonymous

        if (!VkSelectedCredential.hasStored(context)) {
            return anonymous + authRequired.associate { (slot, hash) ->
                slot to HashCheckResult(hash, "auth_required", "Требуется вход в VK")
            }
        }

        return anonymous + checkAuthorizedHashes(context, authRequired, onUpdate)
    }

    private suspend fun checkAuthorizedHashes(
        context: Context,
        hashes: List<Pair<Int, String>>,
        onUpdate: (Int, HashCheckResult) -> Unit,
    ): Map<Int, HashCheckResult> = withContext(Dispatchers.IO) {
        if (VkApiSessionStore(context).load() != null) {
            try {
                VkSessionRenewal.ensureFresh(context)
            } catch (failure: Exception) {
                return@withContext hashes.associate { (slot, hash) ->
                    val result = HashCheckResult(
                        hash,
                        "auth_required",
                        VkSessionRenewal.userMessage(failure),
                    )
                    onUpdate(slot, result)
                    slot to result
                }
            }
        }
        val credential = VkSelectedCredential.usable(context)
        if (credential == null) {
            return@withContext hashes.associate { (slot, hash) ->
                val message = if (VkApiSessionStore(context).load() != null) {
                    "Сессия VK завершена. Войдите в VK повторно"
                } else "Сначала войдите в VK"
                val result = HashCheckResult(hash, "auth_required", message)
                onUpdate(slot, result)
                slot to result
            }
        }

        val binaryPath = context.applicationInfo.nativeLibraryDir + "/libshadowcore.so"
        if (!java.io.File(binaryPath).exists()) {
            return@withContext hashes.associate { (slot, hash) ->
                val result = HashCheckResult(hash, "error", "Ядро Shadow Link не найдено")
                onUpdate(slot, result)
                slot to result
            }
        }

        val command = listOf(
            binaryPath,
            "-check-hashes",
            "-vk", hashes.joinToString(",") { it.second },
            "-vk-auth", "authorized",
        )
        val processBuilder = ProcessBuilder(command)
            .directory(context.filesDir)
            .redirectErrorStream(true)
        val environment = processBuilder.environment()
        environment["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
        when (credential) {
            is VkSelectedCredential.Api -> {
                environment["SHADOW_VK_API_TOKEN"] = credential.session.token
                environment["SHADOW_VK_API_EXPIRES_AT"] = credential.session.expiresAtSeconds?.toLong()?.toString().orEmpty()
                environment.remove("SHADOW_VK_COOKIE_HEADER")
            }
            is VkSelectedCredential.Cookie -> {
                environment["SHADOW_VK_COOKIE_HEADER"] = credential.header
                environment.remove("SHADOW_VK_API_TOKEN")
                environment.remove("SHADOW_VK_API_EXPIRES_AT")
            }
        }

        val process = try {
            processBuilder.start()
        } catch (_: Exception) {
            return@withContext hashes.associate { (slot, hash) ->
                val result = HashCheckResult(hash, "error", "Не удалось запустить проверку")
                onUpdate(slot, result)
                slot to result
            }
        } finally {
            environment.remove("SHADOW_VK_COOKIE_HEADER")
            environment.remove("SHADOW_VK_API_TOKEN")
            environment.remove("SHADOW_VK_API_EXPIRES_AT")
        }

        val byOrder = hashes.mapIndexed { index, pair -> (index + 1) to pair }.toMap()
        val parsed = mutableMapOf<Int, HashCheckResult>()
        val timeoutMs = (hashes.size * 40_000L).coerceAtLeast(45_000L)
        var timedOut = false
        val killer = Thread {
            try {
                Thread.sleep(timeoutMs)
                if (process.isAlive) {
                    timedOut = true
                    process.destroyForcibly()
                }
            } catch (_: InterruptedException) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        try {
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("HASH_CHECK_START|") -> {
                            val order = line.split("|", limit = 3).getOrNull(1)?.toIntOrNull() ?: continue
                            val original = byOrder[order] ?: continue
                            val result = HashCheckResult(original.second, "checking", "Проверяем через аккаунт VK…")
                            parsed[original.first] = result
                            onUpdate(original.first, result)
                        }

                        line.startsWith("HASH_CHECK|") -> {
                            val parts = line.split("|", limit = 5)
                            if (parts.size < 5) continue
                            val order = parts[1].toIntOrNull() ?: continue
                            val original = byOrder[order] ?: continue
                            val result = HashCheckResult(
                                hash = original.second,
                                status = parts[3],
                                message = parts[4].ifBlank { defaultMessage(parts[3]) },
                            )
                            parsed[original.first] = result
                            onUpdate(original.first, result)
                        }
                    }
                }
            }
            process.waitFor()
        } catch (_: Exception) {
            if (process.isAlive) process.destroyForcibly()
        } finally {
            killer.interrupt()
            if (process.isAlive) process.destroyForcibly()
        }

        hashes.associate { (slot, hash) ->
            val fallback = if (timedOut) {
                HashCheckResult(hash, "network", "Проверка не завершилась за отведённое время")
            } else {
                HashCheckResult(hash, "error", "Нет ответа проверки")
            }
            slot to (parsed[slot] ?: fallback)
        }
    }

    private suspend fun checkAnonymousHashes(
        context: Context,
        hashes: List<Pair<Int, String>>,
        captchaMode: String,
        vkAnonPath: String,
        goDnsArg: String,
        onUpdate: (Int, HashCheckResult) -> Unit,
    ): Map<Int, HashCheckResult> = withContext(Dispatchers.IO) {
        if (hashes.isEmpty()) return@withContext emptyMap()

        val binaryPath = context.applicationInfo.nativeLibraryDir + "/libclient.so"
        if (!java.io.File(binaryPath).exists()) {
            return@withContext hashes.associate { (slot, hash) ->
                slot to HashCheckResult(hash, "error", "Бинарный клиент не найден")
            }
        }

        val cmd = mutableListOf(
            binaryPath,
            "-check-hashes",
            "-vk", hashes.joinToString(",") { it.second },
            "-captcha-mode", captchaMode,
            "-vk-auth", "anonymous",
            "-vk-anon-path", if (vkAnonPath.equals("legacy", true)) "legacy" else "vkcalls",
            "-go-dns", goDnsArg,
            "-device-id",
            DeviceIdentity.stableUuid(context),
        )
        // DNS текущей сети — запасной (и основной для «Операторского»).
        NetworkDns.current(context).takeIf { it.isNotEmpty() }?.let {
            cmd += listOf("-dns-fallback", it.joinToString(","))
        }

        val process = ProcessBuilder(cmd)
            .directory(context.filesDir)
            .redirectErrorStream(true)
            .apply {
                environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
            }
            .start()

        val byOrder = hashes.mapIndexed { order, pair -> (order + 1) to pair }.toMap()
        val parsed = mutableMapOf<Int, HashCheckResult>()
        var timedOut = false
        var currentSlot: Int? = null
        val timeoutMs = (hashes.size * 100_000L).coerceAtLeast(90_000L)
        var cleanedUp = false
        val startedAutoWebView = !TunnelManager.running.value

        fun cleanup() {
            if (cleanedUp) return
            cleanedUp = true
            if (process.isAlive) {
                runCatching { process.destroyForcibly() }
            }
            ManlCaptchaWebViewManager.cancelCaptcha()
            if (startedAutoWebView && !TunnelManager.running.value) {
                CaptchaWebViewManager.onTunnelStop()
            }
        }

        if (startedAutoWebView) {
            CaptchaWebViewManager.onTunnelStart(context.applicationContext)
        }

        val killer = Thread {
            try {
                Thread.sleep(timeoutMs)
                if (process.isAlive) {
                    timedOut = true
                    process.destroyForcibly()
                }
            } catch (_: InterruptedException) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        try {
            val writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
            val reader = BufferedReader(InputStreamReader(process.inputStream))

            while (currentCoroutineContext().isActive) {
                val line = reader.readLine() ?: break
                when {
                    line.startsWith("HASH_CHECK_START|") -> {
                        val parts = line.split("|", limit = 3)
                        val order = parts.getOrNull(1)?.toIntOrNull() ?: continue
                        val original = byOrder[order] ?: continue
                        currentSlot = original.first
                        val result = HashCheckResult(
                            hash = original.second,
                            status = "checking",
                            message = "Проверяется VK Хеш ${original.first}"
                        )
                        parsed[original.first] = result
                        onUpdate(original.first, result)
                    }

                    line.startsWith("CAPTCHA_SOLVE|") -> {
                        val payload = line.substringAfter("CAPTCHA_SOLVE|")
                        val parts = payload.split("|", limit = 3)
                        val slot = currentSlot
                        val mode = parts.getOrNull(0).orEmpty()
                        val redirectUri = parts.getOrNull(1).orEmpty()
                        val sessionToken = parts.getOrNull(2).orEmpty()
                        val currentHash = slot?.let { parsed[it]?.hash }
                            ?: hashes.firstOrNull { it.first == slot }?.second
                            ?: ""

                        if (slot != null && redirectUri.isNotBlank() && sessionToken.isNotBlank()) {
                            val solving = HashCheckResult(
                                hash = currentHash,
                                status = "solving_captcha",
                                message = "VK запросил капчу, решаем…"
                            )
                            parsed[slot] = solving
                            onUpdate(slot, solving)

                            val captchaResult = runCatching {
                                val normalized = mode.lowercase().trim()
                                if (normalized == "manual") {
                                    ManlCaptchaWebViewManager.solveCaptchaAsync(
                                        context,
                                        redirectUri,
                                        sessionToken
                                    )
                                } else {
                                    CaptchaWebViewManager.solveCaptchaAsync(
                                        redirectUri,
                                        sessionToken
                                    )
                                }
                            }.getOrElse { err ->
                                "error:${err.message ?: "captcha failed"}"
                            }

                            writer.write("CAPTCHA_RESULT|$captchaResult\n")
                            writer.flush()
                        } else {
                            writer.write("CAPTCHA_RESULT|error:invalid CAPTCHA_SOLVE format\n")
                            writer.flush()
                        }
                    }

                    line.startsWith("HASH_CHECK|") -> {
                        val parts = line.split("|", limit = 5)
                        if (parts.size >= 5) {
                            val order = parts[1].toIntOrNull() ?: continue
                            val original = byOrder[order] ?: continue
                            currentSlot = null
                            val result = HashCheckResult(
                                hash = parts[2],
                                status = parts[3],
                                message = parts[4].ifBlank { defaultMessage(parts[3]) }
                            )
                            parsed[original.first] = result
                            onUpdate(original.first, result)
                        }
                    }
                }
            }

            process.waitFor()
        } catch (_: Exception) {
            cleanup()
        } finally {
            killer.interrupt()
            cleanup()
        }

        hashes.associate { (slot, hash) ->
            val fallbackStatus = if (timedOut) "network" else "error"
            val fallbackMessage = if (timedOut) {
                "Проверка не завершилась за отведённое время"
            } else {
                "Нет ответа проверки"
            }
            slot to (parsed[slot] ?: HashCheckResult(hash, fallbackStatus, fallbackMessage))
        }
    }

    private fun defaultMessage(status: String): String = when (status) {
        "ok" -> "TURN доступен"
        "auth_required" -> "Требуется вход в VK"
        "dead" -> "Звонок закрыт или хеш недействителен"
        "captcha" -> "Нужна капча VK"
        "limited" -> "VK ограничил частоту запросов"
        "network" -> "Не достучались по сети/DNS"
        "cancelled" -> "Остановлено"
        else -> "Диагностика не удалась"
    }
}

internal fun isVkAuthRequiredHashCheck(message: String): Boolean {
    val lower = message.lowercase()
    val hasAuthMessage = lower.contains("anonymous calls are disabled") ||
        lower.contains("call requires auth")
    if (!hasAuthMessage) return false
    return Regex("""(?:error_?code|code)\s*[=:]\s*(?:960|9005)\b""")
        .containsMatchIn(lower)
}
