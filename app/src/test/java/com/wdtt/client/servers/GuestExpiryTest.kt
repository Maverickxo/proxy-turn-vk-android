package com.wdtt.client

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class GuestExpiryTest {
    private val now = 1_800_000_053L
    private val day = 86_400L

    @Test fun activeKeepsRemainingTimeAndRepeatedExtensionStacks() {
        val next = GuestExpiry.extend(now + 10 * day, now)!!
        assertEquals(now + 40 * day, next)
        assertEquals(now + 70 * day, GuestExpiry.extend(next, now + 3))
    }

    @Test fun expiredStartsTodayAndNewLimitDefaultsToThirtyDays() {
        for (old in listOf(0L, now - 10 * day, now)) {
            assertEquals(now + 30 * day, GuestExpiry.extend(old, now))
        }
    }

    @Test fun rejectExpiredOrOutOfRangeEvenIfFormWasOpenedEarlier() {
        val last = GuestExpiry.MAX
        assertEquals(last, GuestExpiry.forSave(true, last, now))
        assertNull(GuestExpiry.extend(last - 30 * day + 1, now))
        assertNull(GuestExpiry.forSave(true, last + 1, now))
        assertNull(GuestExpiry.forSave(true, now, now))
        assertNull(GuestExpiry.forSave(true, now - 1, now))
    }

    @Test fun disablingAlwaysSendsZeroWithoutResuming() {
        for (expiry in listOf(0L, now - 4, now + day)) {
            val value = GuestExpiry.forSave(false, expiry, now)!!
            val request = VpsGuestRequest("settings", expiresAt = value, trafficLimitBytes = 333L).toJson()
            assertEquals(0L, request.getLong("expires_at"))
            assertFalse(request.has("resume_access"))
            assertEquals(333L, request.getLong("traffic_limit_bytes"))
        }
    }

    @Test fun localPickerPreservesOtherComponentAndSendsUnixSeconds() {
        val local = ZonedDateTime.parse("2028-02-28T23:15:53+05:00[Asia/Karachi]")
        val date = GuestExpiry.selected(local, date = LocalDate.of(2028, 2, 29))
        assertEquals(local.plusDays(1).withSecond(0).toEpochSecond(), date)
        val time = GuestExpiry.selected(local, time = LocalTime.of(0, 3))!!
        assertEquals(local.withHour(0).withMinute(3).withSecond(0).toEpochSecond(), time)
        assertEquals(time, VpsGuestRequest("create", expiresAt = time).toJson().getLong("expires_at"))
        assertEquals(local.toEpochSecond(), GuestExpiry.forSave(true, local.toEpochSecond(), now))
    }

    @Test fun daylightSavingGapRejectedAndRepeatedHourPreservesOffset() {
        val spring = ZonedDateTime.parse("2028-03-26T01:15+01:00[Europe/Berlin]")
        assertNull(GuestExpiry.selected(spring, time = LocalTime.of(2, 15)))
        val fall = ZonedDateTime.parse("2028-10-29T02:15+01:00[Europe/Berlin]")
        assertEquals(fall.toEpochSecond(), GuestExpiry.selected(fall))
        assertEquals(spring.toEpochSecond() + 30 * day, GuestExpiry.extend(spring.toEpochSecond(), now))
    }

    @Test fun changingExpiryPreservesQuotaToTheByte() {
        for (bytes in listOf(0L, 1L, 42_900_007L, 1_234_567_890L, 100_000L shl 30)) {
            assertEquals(bytes, GuestQuotaInput.parse(GuestQuotaInput.format(bytes)))
        }
        assertEquals(1L shl 29, GuestQuotaInput.parse("0,5"))
        assertNull(GuestQuotaInput.parse("100000.1"))
        assertNull(GuestQuotaInput.parse("1,2.3"))
    }
}
