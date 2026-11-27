package com.nur.quran.ui.viewmodels

import com.nur.quran.data.db.entities.ReadingSessionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class HomeStatsCalculatorTest {

    @Test
    fun `sessions near midnight UTC are bucketed into device-local day`() {
        // 2026-11-27 23:30:00 in UTC+2 is 2026-11-27 21:30:00 UTC (same UTC day),
        // while 2026-11-27 23:30:00 in UTC-5 is 2026-11-28 04:30:00 UTC (next UTC day!).
        val zoneMinus5 = ZoneId.of("America/New_York")
        val localMidnightMinus5 = ZonedDateTime.of(2026, 11, 27, 23, 30, 0, 0, zoneMinus5)
        val session = ReadingSessionEntity(
            date = "2026-11-28", // stored as UTC date key
            duration = 600L,
            timestamp = localMidnightMinus5.toInstant().toEpochMilli()
        )

        val stats = HomeStatsCalculator.compute(
            sessions = listOf(session),
            today = LocalDate.of(2026, 11, 27),
            zone = zoneMinus5
        )

        assertEquals(10, stats.todayMinutes)
        assertEquals(1, stats.streak)
        assertEquals(10, stats.week.last().mins)
        assertTrue(stats.week.last().isToday)
    }

    @Test
    fun `short 15s session retains seconds even when minutes round to 0`() {
        val zone = ZoneId.of("UTC")
        val ts = ZonedDateTime.of(2026, 11, 27, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val session = ReadingSessionEntity(
            date = "2026-11-27",
            duration = 15L,
            timestamp = ts
        )

        val stats = HomeStatsCalculator.compute(
            sessions = listOf(session),
            today = LocalDate.of(2026, 11, 27),
            zone = zone
        )

        assertEquals(0, stats.week.last().mins)
        assertEquals(15L, stats.week.last().seconds)
    }
}
