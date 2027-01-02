package com.wdtt.client.ui

import com.wdtt.client.RussianBypassRouteStore
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun russianRouteDetails(
    status: RussianBypassRouteStore.Status,
    applied: Int?,
    pending: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val format = DateTimeFormatter.ofPattern("dd.MM 'в' HH:mm", Locale.ROOT).withZone(zone)
    fun time(value: Long) = format.format(Instant.ofEpochMilli(value))
    return buildList {
        add(when {
            status.saved == 0 -> "Список Amnezia ещё не загружен"
            pending && applied != null -> "Подсети Amnezia · сохранено ${status.saved}, активно $applied"
            applied != null && !status.checking -> "Подсети Amnezia · активно $applied из ${status.saved}"
            else -> "Подсети Amnezia · сохранено ${status.saved}"
        })
        if (status.updatedAt > 0) add("Список обновлён ${time(status.updatedAt)}")
        if (status.checkedAt > status.updatedAt) add("Проверено ${time(status.checkedAt)}")
        if (pending) add("Новый список применится при переподключении")
        if (status.failed && !status.checking) {
            add(if (status.saved > 0) "Не удалось обновить список. Сохранена предыдущая версия."
                else "Не удалось загрузить список. Доступны встроенные домены.")
        }
        when {
            status.checking -> add("Проверяем список…")
            status.nextAt != null -> add((if (status.failed) "Повторная попытка " else "Следующая проверка ") + time(status.nextAt))
            else -> add("Проверка каждые 12 часов при включённом VPN")
        }
    }.joinToString("\n")
}
