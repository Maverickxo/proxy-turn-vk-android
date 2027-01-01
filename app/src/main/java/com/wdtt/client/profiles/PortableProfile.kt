package com.wdtt.client

import org.json.JSONObject

/** Common payload for standalone, group and ZIP exports. Guest credentials
 * require the dedicated enrollment flow. Device pools are never shared. */
internal fun ConnectionProfile.portableProfileJson(): JSONObject {
    require(invitationId.isBlank()) { "Используйте QR добавления устройства." }
    return JSONObject().apply {
        put("name", name)
        put("peer", peer)
        put("workersPerHash", workersPerHash)
        put("listenPort", listenPort)
        put("password", password)
        put("vkSource", vkHashSource.storedValue)
        put("vkHashes", vkHashes.takeIf {
            vkHashSource == VKHashSource.PROVIDED || vkHashSource == VKHashSource.UNSPECIFIED
        }.orEmpty())
        when (vkHashSource) {
            VKHashSource.WORKSPACE -> put("workspaceCallLink", requireNotNull(WorkspaceCallLink.validated(workspaceCallLink)) {
                "Сначала укажите ссылку WorkSpace."
            })
            VKHashSource.SERVER, VKHashSource.CATALOG -> if (serverVK.endpoint.isNotBlank()) put("serverVKURL", serverVK.endpoint)
            else -> Unit
        }
    }
}
