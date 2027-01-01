package com.wdtt.client

import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

internal object GuestExpiry {
    // Same Unix seconds and fixed 30-day interval as GuestQuotaForm on iOS.
    const val MAX = 4_102_444_800L
    private const val PERIOD = 30L * 86_400L

    fun extend(expiry: Long, now: Long): Long? {
        val base = maxOf(expiry, now)
        return if (base <= MAX - PERIOD) base + PERIOD else null
    }

    fun forSave(limited: Boolean, expiry: Long, now: Long): Long? =
        if (!limited) 0L else expiry.takeIf { it > now && it <= MAX }

    // Reject a skipped local hour and retain the original offset for an ambiguous hour.
    fun selected(current: ZonedDateTime, date: LocalDate = current.toLocalDate(),
                 time: LocalTime = current.toLocalTime()): Long? {
        val local = date.atTime(time.hour, time.minute)
        val chosen = ZonedDateTime.ofLocal(local, current.zone, current.offset)
        return chosen.takeIf { it.toLocalDateTime() == local }?.toEpochSecond()
    }
}

// Saving a date change must not round an existing traffic limit or turn it into zero.
internal object GuestQuotaInput {
    private val gib = BigDecimal(1_073_741_824L)

    fun format(bytes: Long?): String = bytes?.takeIf { it > 0 }
        ?.let { BigDecimal(it).divide(gib).stripTrailingZeros().toPlainString() }.orEmpty()

    fun parse(text: String): Long? {
        if (text.isBlank()) return 0L
        val gb = text.replace(',', '.').toBigDecimalOrNull() ?: return null
        if (gb.signum() < 0 || gb > BigDecimal(100_000)) return null
        return (gb * gib).toLong().takeIf { it > 0 || gb.signum() == 0 }
    }
}
