package com.wdtt.client

import android.content.Context

internal const val PROFILE_CHANGED = "Подключение изменилось. Повторите попытку."

/** A user launch follows its original selection until the engine starts.
 * Recovery belongs to the previous session, even when the next choice changed. */
class SessionTarget private constructor(val id: String, val restoring: Boolean) {
    fun acceptsSelection(selectedId: String): Boolean =
        (restoring && id.isNotBlank()) || id == selectedId

    fun checkSelection(selectedId: String) {
        check(acceptsSelection(selectedId)) { PROFILE_CHANGED }
    }

    suspend fun load(read: suspend (String) -> ConnectionProfile?): ConnectionProfile? {
        if (id.isBlank()) return null
        return read(id)?.takeIf { it.id == id } ?: error(PROFILE_CHANGED)
    }

    companion object {
        fun start(selectedId: String, requestedId: String?) =
            SessionTarget(requestedId ?: selectedId, false).also { it.checkSelection(selectedId) }

        fun restore(savedId: String?, selectedId: String) =
            SessionTarget(savedId ?: error("Предыдущий сеанс не найден. Подключитесь заново."), true)
                .also { it.checkSelection(selectedId) }

        fun syncOwner(selectedId: String, sessionId: String, busy: Boolean): String =
            if (busy) sessionId else selectedId
    }
}

// Only a local ID survives process death. Never persist credentials or a profile snapshot here.
internal object SessionRecovery {
    private fun prefs(context: Context) = context.getSharedPreferences("vpn_session", Context.MODE_PRIVATE)
    fun read(context: Context): String? = prefs(context).getString("profile_id", null)
    fun remember(context: Context, id: String) = prefs(context).edit().putString("profile_id", id).apply()
    fun clear(context: Context) = prefs(context).edit().remove("profile_id").apply()
}
