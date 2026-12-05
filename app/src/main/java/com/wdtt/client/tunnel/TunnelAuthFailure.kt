package com.wdtt.client

/** Converts the native core's terminal auth marker into a stable user-facing
 * status. [wasConnected] lets a removed credential be distinguished from a
 * typo made before the first successful session. */
internal fun fatalAuthUiMessage(line: String, wasConnected: Boolean): String? {
    if (!line.contains("FATAL_AUTH", ignoreCase = true)) return null
    val normalized = line.lowercase()
    return when {
        normalized.contains("deactivated") ||
            normalized.contains("revoked") ||
            normalized.contains("disabled") ||
            normalized.contains("отозван") ||
            normalized.contains("деактив") -> "Доступ отозван администратором"

        normalized.contains("истёк") || normalized.contains("expired") ->
            "Срок действия доступа истёк"

        normalized.contains("другому устройству") || normalized.contains("device_mismatch") ->
            "Доступ привязан к другому устройству"

        wasConnected && (
            normalized.contains("неверный пароль") ||
                normalized.contains("wrong_password") ||
                normalized.contains("доступ запрещён")
            ) -> "Доступ отозван администратором"

        normalized.contains("неверный пароль") || normalized.contains("wrong_password") ->
            "Неверный пароль подключения"

        else -> "Доступ запрещён сервером"
    }
}
