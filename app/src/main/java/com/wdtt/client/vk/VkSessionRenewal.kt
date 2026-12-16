package com.wdtt.client

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal object VkSessionRenewalPolicy {
    const val REFRESH_WINDOW_SECONDS = 10 * 60L

    fun needsRefresh(session: VkApiSession, nowSeconds: Long): Boolean =
        session.commonToken != null &&
            (session.expiresAtSeconds == null || session.expiresAtSeconds <= nowSeconds + REFRESH_WINDOW_SECONDS)

    fun canUseAfterRefreshFailure(session: VkApiSession, nowSeconds: Long): Boolean =
        session.isUsable(nowSeconds)

    fun shouldForceRefreshAfterCallError(code: Int, alreadyAttempted: Boolean): Boolean =
        code == 1117 && !alreadyAttempted
}

/** Rotates QR API credentials before expiry without touching rooms or connection profiles. */
internal object VkSessionRenewal {
    private val mutex = Mutex()

    suspend fun ensureFresh(
        context: Context,
        nowSeconds: Long = System.currentTimeMillis() / 1_000L,
        transportFactory: (Context) -> VkQrHttpTransport = VkQrHttpTransport::forContext,
        force: Boolean = false,
    ): VkApiSession? = mutex.withLock {
        val store = VkApiSessionStore(context)
        val current = store.load() ?: return@withLock null
        val commonToken = current.commonToken
        if (commonToken == null) {
            if (current.isUsable(nowSeconds)) return@withLock current
            throw VkQrFailure(VkQrFailureReason.EXPIRED)
        }
        if (!force && !VkSessionRenewalPolicy.needsRefresh(current, nowSeconds)) return@withLock current

        val refreshed = try {
            transportFactory(context).refresh(commonToken, current.userID)
        } catch (failure: Throwable) {
            if (VkSessionRenewalPolicy.canUseAfterRefreshFailure(current, nowSeconds)) return@withLock current
            throw failure
        }
        val latest = store.load()
        if (latest != current) {
            return@withLock latest?.takeIf { it.isUsable(nowSeconds) }
                ?: throw VkQrFailure(VkQrFailureReason.EXPIRED)
        }
        val expiry = if (refreshed.expiresInSeconds > 0.0) {
            nowSeconds + refreshed.expiresInSeconds
        } else {
            current.expiresAtSeconds
        }
        val updated = current.copy(
            token = refreshed.token,
            commonToken = commonToken,
            expiresAtSeconds = expiry,
            verifiedAtSeconds = nowSeconds.toDouble(),
        )
        if (!updated.hasValidStructure() || !store.save(updated)) {
            throw VkQrFailure(VkQrFailureReason.INVALID_REPLY)
        }
        updated
    }

    fun userMessage(failure: Throwable): String = when ((failure as? VkQrFailure)?.reason) {
        VkQrFailureReason.NETWORK, VkQrFailureReason.LIMITED ->
            "Не удалось автоматически продлить вход VK. Проверьте сеть и повторите; если ошибка останется, откройте Настройки → Аккаунты VK → Обновить вход VK. Личные хеши сохранены."
        else ->
            "Сессия VK завершена. Откройте Настройки → Аккаунты VK → Обновить вход VK. Личные хеши и комнаты сохранены."
    }
}
