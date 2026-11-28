package com.panel.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class CronNextRunTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Calendar =
        Calendar.getInstance().apply {
            set(year, month - 1, day, hour, minute, second)
            set(Calendar.MILLISECOND, 0)
        }

    @Test
    fun `every minute returns next minute boundary`() {
        val now = at(2026, 1, 1, 10, 0, 30)
        val next = CronNextRun.computeNextMillis("* * * * *", now)
        assertEquals(at(2026, 1, 1, 10, 1).timeInMillis, next)
    }

    @Test
    fun `daily expression picks next day when time passed`() {
        val now = at(2026, 1, 1, 4, 0)
        val next = CronNextRun.computeNextMillis("0 3 * * *", now)
        assertEquals(at(2026, 1, 2, 3, 0).timeInMillis, next)
    }

    @Test
    fun `six field expression drops seconds`() {
        // 青龙 6 域（秒 分 时 日 月 周）→ 取最后 5 域 "12 10 * * *"
        val now = at(2026, 1, 1, 9, 0)
        val next = CronNextRun.computeNextMillis("10 12 10 * * *", now)
        assertEquals(at(2026, 1, 1, 10, 12).timeInMillis, next)
    }

    @Test
    fun `invalid expression returns null`() {
        assertNull(CronNextRun.computeNextMillis("not a cron", at(2026, 1, 1, 0, 0)))
    }
}
