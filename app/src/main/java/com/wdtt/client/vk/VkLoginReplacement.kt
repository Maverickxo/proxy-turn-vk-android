package com.wdtt.client

import android.content.Context

internal object VkLoginReplacement {
    suspend fun expectedUserID(context: Context): String {
        VkApiSessionStore(context).load()?.let { return it.userID }
        val cookieStore = VkSessionStore(context)
        cookieStore.accountId()?.let { return it.toString() }
        val identity = VkAccountIdentityClient.refreshFromSavedSession(context).getOrElse {
            throw IllegalStateException(
                "Не удалось определить текущий профиль VK. Проверьте вход и повторите обновление.",
                it,
            )
        }
        return identity.id.toString()
    }

    fun requireSameUser(expectedUserID: String, actualUserID: String) {
        if (expectedUserID != actualUserID) throw VkQrFailure(VkQrFailureReason.ACCOUNT_MISMATCH)
    }

    fun commitCookie(
        context: Context,
        expectedUserID: String,
        candidate: VkCookieLoginCandidate,
        identity: VkAccountIdentity,
    ) {
        requireSameUser(expectedUserID, identity.id.toString())
        if (!VkSessionStore(context).replaceLogin(candidate.cookieHeader, identity.id, identity.label)) {
            throw IllegalStateException("Не удалось сохранить обновлённый вход VK. Прежние данные сохранены.")
        }
    }

    fun commitApi(context: Context, expectedUserID: String, candidate: VkApiSession) {
        requireSameUser(expectedUserID, candidate.userID)
        val apiStore = VkApiSessionStore(context)
        val cookieStore = VkSessionStore(context)
        val previousApi = apiStore.load()
        if (!apiStore.save(candidate, notify = false)) {
            throw IllegalStateException("Не удалось сохранить обновлённый вход VK. Прежние данные сохранены.")
        }
        if (!cookieStore.clear(notify = false)) {
            if (previousApi != null) apiStore.save(previousApi, notify = false) else apiStore.clear(notify = false)
            throw IllegalStateException("Не удалось сохранить обновлённый вход VK. Прежние данные сохранены.")
        }
        ProfileSyncCoordinator.captureSessionChange(context.applicationContext)
    }
}
