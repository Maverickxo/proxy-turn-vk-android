package com.wdtt.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

// Android's JSONObject.optString can render an explicit JSON null as "null".
// The VPS returns null for unassigned fields on a WorkSpace invitation.
internal fun JSONObject.optionalSourceField(key: String): String =
    if (isNull(key)) "" else optString(key).trim()

internal fun JSONObject.workspaceRoomValue(): String =
    optionalSourceField(if (isNull("workspaceCallLink")) "callLink" else "workspaceCallLink")

object WorkspaceCallLink {
    const val HOST = "calls.myteam.mail.ru"

    // Only a managed invitation can defer room creation to the recipient.
    // Invalid nonempty links and ordinary incomplete profiles remain errors.
    internal fun imported(raw: String, invitationId: String, statsToken: String): String? {
        if (raw.isNotEmpty()) return validated(raw)
        val uuid = runCatching { UUID.fromString(invitationId) }.getOrNull() ?: return null
        if (!uuid.toString().equals(invitationId, ignoreCase = true) ||
            !Regex("[A-Za-z0-9_-]{32,128}").matches(statsToken)) return null
        return ""
    }

    fun validated(raw: String): String? {
        val u = runCatching { java.net.URI(raw.trim()) }.getOrNull() ?: return null
        if (u.scheme?.lowercase() != "https" || u.host?.lowercase() != HOST || u.userInfo != null || u.port != -1 || u.query != null || u.fragment != null) return null
        val seg = u.path.split('/').filter { it.isNotEmpty() }
        if (seg.size != 2 || seg[0] != "join" || !Regex("[A-Za-z0-9_-]{1,256}").matches(seg[1])) return null
        return "https://$HOST/join/${seg[1]}"
    }
}

object WorkspaceCallCreator {
    private const val API = "https://u.myteam.vmailru.net/api/v150/"
    private const val OK = "https://calls.okcdn.ru/fb.do"
    private const val DEV_KEY = "ic1zmlWFTdkiTnkL"
    private const val APP_KEY = "CIAPPDKGDIHBABABA"
    private const val CAPS = "094613584C7F11D18222444553540000,0946135C4C7F11D18222444553540000,0946135b4c7f11d18222444553540000,0946135E4C7F11D18222444553540000"

    suspend fun create(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val ua = "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/146 Mobile Safari/537.36"
            val device = UUID.randomUUID().toString().replace("-", "")
            val guest = postJson(API + "rapi/auth/guest", JSONObject().put("reqId", UUID.randomUUID().toString()).put("params", JSONObject().put("name", "ShadowLink-${device.take(8)}").put("scopes", org.json.JSONArray().put("calls/${device.take(12)}"))), ua)
            val gr = guest.getJSONObject("results")
            val session = postForm(API + "wim/aim/startSession", mapOf("k" to DEV_KEY, "view" to "online", "clientName" to "webVKTeams", "language" to "en-US", "sessionTimeout" to "2592000", "assertCaps" to CAPS, "events" to "myInfo,presence,buddylist,typing,hist,webrtcMsg", "a" to gr.getString("token"), "ts" to gr.getString("ts"), "userSn" to gr.getString("sn"), "deviceId" to device), ua)
            val aimsid = session.getJSONObject("response").getJSONObject("data").getString("aimsid")
            val auth = postJson(API + "rapi/okcalls/getAuthToken", JSONObject().put("reqId", UUID.randomUUID().toString()).put("aimsid", aimsid), ua).getJSONObject("results")
            require(auth.getString("apiServer").trimEnd('/') == "https://calls.okcdn.ru") { "WorkSpace указал неподдерживаемый сервер звонков" }
            val data = JSONObject().put("auth_token", auth.getString("token")).put("device_id", device).put("version", 3).put("client_version", 1.1).put("client_type", "SDK_JS").toString()
            val login = postForm(OK, mapOf("method" to "auth.anonymLogin", "format" to "JSON", "application_key" to APP_KEY, "session_data" to data), ua)
            val conv = UUID.randomUUID().toString()
            val created = postForm(OK, mapOf("method" to "vchat.startConversation", "format" to "JSON", "application_key" to APP_KEY, "session_key" to login.getString("session_key"), "anonymToken" to auth.getString("token"), "conversationId" to conv, "isVideo" to "false", "protocolVersion" to "6", "createJoinLink" to "true"), ua)
            val raw = created.optString("join_link").ifBlank { created.optString("joinLink") }
            val link = WorkspaceCallLink.validated(if (raw.startsWith("http")) raw else "https://${WorkspaceCallLink.HOST}/join/$raw") ?: error("WorkSpace вернул недействительную ссылку звонка")
            // The creating guest must leave after the link is minted. The call
            // itself remains alive and future tunnel guests join by the link.
            runCatching {
                postForm(OK, mapOf("method" to "vchat.hangupConversation", "format" to "JSON", "application_key" to APP_KEY, "conversationId" to created.optString("id").ifBlank { conv }, "session_key" to login.getString("session_key"), "reason" to "HUNGUP"), ua)
            }
            link
        }
    }

    private fun postJson(url: String, body: JSONObject, ua: String) = request(url, "application/json", body.toString(), ua)
    private fun postForm(url: String, values: Map<String, String>, ua: String) = request(url, "application/x-www-form-urlencoded", values.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }, ua)
    private fun request(url: String, type: String, body: String, ua: String): JSONObject {
        val c = (URL(url).openConnection() as HttpURLConnection).apply { requestMethod = "POST"; connectTimeout = 15000; readTimeout = 20000; doOutput = true; setRequestProperty("User-Agent", ua); setRequestProperty("Accept", "application/json"); setRequestProperty("Content-Type", type) }
        c.outputStream.use { it.write(body.toByteArray()) }
        if (c.responseCode !in 200..299) error("WorkSpace HTTP ${c.responseCode}")
        return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
    }
}
