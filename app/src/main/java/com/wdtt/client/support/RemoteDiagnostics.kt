package com.wdtt.client.support

import android.content.Context
import android.os.Build
import com.wdtt.client.BuildConfig
import com.wdtt.client.TunnelManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class DiagnosticUploadReply(val code: String, val expiresAt: String)

object DiagnosticReportCollector {
    private const val JOURNAL_BUDGET_BYTES = 260_000
    private const val LOGCAT_BUDGET_BYTES = 170_000

    suspend fun collect(): String = withContext(Dispatchers.IO) {
        val logcat = runCatching {
            val process = ProcessBuilder(
                "logcat",
                "-d",
                "--pid=${android.os.Process.myPid()}",
                "-v",
                "threadtime",
                "-t",
                "5000",
            )
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
            output
        }.getOrDefault("")
        val journal = DiagnosticSanitizer.keepUtf8Tail(
            DiagnosticJournal.snapshot(),
            JOURNAL_BUDGET_BYTES,
            "[Ранние события Shadow Link сокращены только в отправляемой копии]",
        )
        val boundedLogcat = DiagnosticSanitizer.keepUtf8Tail(
            logcat,
            LOGCAT_BUDGET_BYTES,
            "[Ранние строки системного журнала сокращены]",
        )

        buildString {
            appendLine("=== Информация о среде ===")
            appendLine("Приложение: Shadow Link ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
            appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Локаль: ${Locale.getDefault().toLanguageTag()}")
            appendLine()
            appendLine("=== Текущее подключение ===")
            appendLine(TunnelManager.connectionDiagnosticsSummary())
            appendLine()
            appendLine("=== Журнал Shadow Link ===")
            appendLine(journal)
            if (boundedLogcat.isNotBlank()) {
                appendLine()
                appendLine("=== Системный журнал процесса ===")
                append(boundedLogcat)
            }
        }
    }

    suspend fun export(context: Context): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "logs").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        File(directory, "shadow-link-$stamp.log").apply { writeText(collect()) }
    }
}

object RemoteDiagnosticUpload {
    private const val ENDPOINT = "https://ipastore.duckdns.org/api/shadow-link/diagnostics"
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun send(rawLog: String): DiagnosticUploadReply = withContext(Dispatchers.IO) {
        val uri = URI(ENDPOINT)
        check(uri.scheme == "https" && uri.host == "ipastore.duckdns.org") {
            "Адрес сервера диагностики некорректен."
        }
        val log = DiagnosticSanitizer.redactForUpload(rawLog)
        if (log.isBlank()) throw IllegalStateException("Журнал пуст")
        val body = JSONObject()
            .put("log", log)
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("appBuild", BuildConfig.VERSION_CODE.toString())
            .put("osVersion", "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            .put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("locale", Locale.getDefault().toLanguageTag())
            .toString()
            .toRequestBody(jsonType)
        val request = Request.Builder().url(ENDPOINT).post(body).build()
        client.newCall(request).execute().use { response ->
            val responseText = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(responseText) }.getOrNull()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    json?.optString("error")?.takeIf { it.isNotBlank() }
                        ?: "Сервер отклонил отчёт (HTTP ${response.code})."
                )
            }
            val code = json?.optString("code").orEmpty()
            if (code.isBlank()) throw IllegalStateException("Сервер не вернул код отчёта.")
            DiagnosticUploadReply(code, json?.optString("expiresAt").orEmpty())
        }
    }
}
