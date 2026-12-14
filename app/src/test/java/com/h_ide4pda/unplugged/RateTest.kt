package com.h_ide4pda.unplugged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class RateTest {
    private val hour = 3_600_000L

    private fun <T> english(block: () -> T): T {
        val old = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            return block()
        } finally {
            Locale.setDefault(old)
        }
    }

    @Test fun rateComesFromMahWhenTheSystemSaysZeroPercent() = english {
        // 17 mAh in an hour of 5798 mAh is 0.29 %/h, although the system counts 0%.
        assertEquals("0.3", Calc.rateText(Calc.perHour(17.0, 0.0, hour, 5798.0)!!))
        assertEquals("<0.1", Calc.rateText(Calc.perHour(17.0, 0.0, 10 * hour, 5798.0)!!))
        assertEquals("0.0", Calc.rateText(Calc.perHour(0.0, 0.0, hour, 5798.0)!!))
        assertEquals("2.0", Calc.rateText(Calc.perHour(116.0, 2.0, hour, 5800.0)!!))
        // Without a capacity the percent is used.
        assertEquals("1.5", Calc.rateText(Calc.perHour(100.0, 3.0, 2 * hour, null)!!))
        assertNull(Calc.perHour(17.0, 0.0, 0, 5798.0))
    }

    @Test fun cardCountsFromTheUnplugMoment() {
        val own = Stats(
            startClock = "", onBatteryMs = 111 * 60_000L, screenOnMs = 0, screenOffMs = 0, dischargeMah = 500.0,
            screenOnDischargeMah = 0.0, screenOffDischargeMah = 0.0, amountUpper = 9, amountScreenOn = 0,
            amountScreenOff = 0, capacityMah = null, computedDrainMah = 0.0, apps = emptyList(),
            startLevel = 80, startEpochMs = 1_000L,
        )
        // The phone was off for 3 minutes and lost a percent the system did not count.
        assertEquals(114 * 60_000L to 10, Calc.sinceUnplug(own, 70, false, 1_000L + 114 * 60_000L))
        // Topped up in the session: the level says less than was really spent.
        assertEquals(9, Calc.sinceUnplug(own, 78, false, 2_000L).second)
        assertEquals(111 * 60_000L to 9, Calc.sinceUnplug(own, 70, true, 2_000L))
        assertEquals(111 * 60_000L to 9, Calc.sinceUnplug(own.copy(startLevel = null), 70, false, 2_000L))
    }

    @Test fun spentPercentUnderOne() {
        assertEquals("<1", Calc.spentText(0, 17.0))
        english {
            assertEquals("0.0", Calc.spentText(0, 0.0))
            assertEquals("3.0", Calc.spentText(3, 170.0))
            assertEquals("12", Calc.spentText(12, 700.0))
            assertEquals("4.0", pct(4.0))
            assertEquals("2.9", pct(2.94))
            assertEquals("10", pct(9.96))
            assertEquals("<0.1", pct(0.01))
        }
    }
}
