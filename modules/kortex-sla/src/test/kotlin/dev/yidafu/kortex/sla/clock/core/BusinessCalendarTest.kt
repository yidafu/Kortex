package dev.yidafu.kortex.sla.clock.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * 业务日历矩阵全覆盖（§5.1 S1 单测行——BusinessCalendarTest 8 用例对照）：
 * 窗口解析（非法段整体回退/多段/空串）/ isWorkday（缺位回落周一~五 + dateType 两态）/
 * workingMillisBetween（跨日重叠/节假日零计时/3660 截断/from≥to=0）/ breachedByAt（自然时刻）/
 * breachedByDuration（工作时长口径）/ advanceWorking（窗口顺延/边界恰达/超 3660 null）。
 * 计时区钉 UTC（窗口本地时刻即 UTC 墙钟——矩阵确定性）。
 */
class BusinessCalendarTest {
    private val utc = ZoneOffset.UTC
    private val default = BusinessCalendar(utc)

    private fun at(
        y: Int,
        mo: Int,
        d: Int,
        h: Int,
        mi: Int = 0,
    ): Instant =
        java.time.ZonedDateTime
            .of(y, mo, d, h, mi, 0, 0, utc)
            .toInstant()

    // ============ 窗口解析 ============

    @Test
    fun `窗口解析——缺省单段与多段并列`() {
        assertEquals(listOf(LocalTime.of(9, 0) to LocalTime.of(18, 0)), BusinessCalendar.parseWindows("09:00-18:00"))
        assertEquals(
            listOf(LocalTime.of(8, 0) to LocalTime.of(12, 0), LocalTime.of(13, 0) to LocalTime.of(17, 0)),
            BusinessCalendar.parseWindows("08:00-12:00,13:00-17:00"),
        )
    }

    @Test
    fun `窗口解析——任一段非法整体回退缺省（不部分生效）`() {
        val fallback = listOf(LocalTime.of(9, 0) to LocalTime.of(18, 0))
        assertEquals(fallback, BusinessCalendar.parseWindows("09:00-18:00,broken"))
        assertEquals(fallback, BusinessCalendar.parseWindows("18:00-09:00"))
        assertEquals(fallback, BusinessCalendar.parseWindows("0900-1800"))
        assertEquals(fallback, BusinessCalendar.parseWindows(""))
        assertEquals(fallback, BusinessCalendar.parseWindows(",,"))
    }

    // ============ 工作日判定 ============

    @Test
    fun `isWorkday——契约缺位回落周一至五`() {
        // 2026-11-13 周五 / 11-14 周六
        assertTrue(default.isWorkday(LocalDate.of(2026, 11, 13)))
        assertFalse(default.isWorkday(LocalDate.of(2026, 11, 14)))
    }

    @Test
    fun `isWorkday——dateType 两态与解析异常回落`() {
        val adjusted = BusinessCalendar(utc, "09:00-18:00") { if (it.dayOfWeek.value == 6) "ADJUSTED_WORKDAY" else null }
        assertTrue(adjusted.isWorkday(LocalDate.of(2026, 11, 14)))
        val rest = BusinessCalendar(utc, "09:00-18:00") { "HOLIDAY" }
        assertFalse(rest.isWorkday(LocalDate.of(2026, 11, 13)))
        val throwing = BusinessCalendar(utc, "09:00-18:00") { error("roster down") }
        // 解析异常回落星期判定：周五仍为工作日
        assertTrue(throwing.isWorkday(LocalDate.of(2026, 11, 13)))
    }

    // ============ workingMillisBetween ============

    @Test
    fun `工作毫秒——同日窗内重叠与 from 大于等于 to 零`() {
        val from = at(2026, 11, 13, 10, 0)
        val to = at(2026, 11, 13, 11, 30)
        assertEquals(Duration.ofMinutes(90).toMillis(), default.workingMillisBetween(from, to))
        assertEquals(0L, default.workingMillisBetween(to, from))
        assertEquals(0L, default.workingMillisBetween(from, from))
    }

    @Test
    fun `工作毫秒——跨日重叠与周末零计时`() {
        // 周五 17:00 → 周一 10:00：周五 17-18 一小时 + 周末零 + 周一 09-10 一小时 = 2 小时
        val from = at(2026, 11, 13, 17, 0)
        val to = at(2026, 11, 16, 10, 0)
        assertEquals(Duration.ofHours(2).toMillis(), default.workingMillisBetween(from, to))
    }

    @Test
    fun `工作毫秒——节假日整日零计时（dateType 契约）`() {
        val holiday = BusinessCalendar(utc, "09:00-18:00") { if (it == LocalDate.of(2026, 11, 13)) "HOLIDAY" else null }
        // 周五（假期）→ 周一 10:00：只有周一 09-10 一小时
        assertEquals(
            Duration.ofHours(1).toMillis(),
            holiday.workingMillisBetween(at(2026, 11, 13, 8, 0), at(2026, 11, 16, 10, 0)),
        )
    }

    // ============ 越限判定 ============

    @Test
    fun `breachedByAt——起算日自然时刻不因日历漂移`() {
        val started = at(2026, 11, 13, 8, 0)
        assertFalse(default.breachedByAt("09:30", started, at(2026, 11, 13, 9, 29)))
        assertTrue(default.breachedByAt("09:30", started, at(2026, 11, 13, 9, 30)))
    }

    @Test
    fun `breachedByDuration——工作时长口径含跨窗与暂停移项`() {
        val started = at(2026, 11, 13, 16, 0)
        val spec =
            dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec(
                dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION,
                duration = "PT2H",
            )
        // 16:00-18:00 = 2h → 恰达阈值即越限
        assertTrue(default.breachedByDuration(spec, started, pausedTotalMs = 0L, now = at(2026, 11, 13, 18, 0)))
        // 次日 09:30（2.5h）> 2h
        assertTrue(default.breachedByDuration(spec, started, 0L, at(2026, 11, 16, 9, 30)))
        // 暂停累计 1h 移项（threshold + pausedTotalMs 代数由调用方折算——此处证 pausedTotalMs 扣减向）
        assertFalse(
            default.breachedByDuration(spec, started, pausedTotalMs = Duration.ofHours(2).toMillis(), now = at(2026, 11, 13, 18, 0)),
        )
        // 时长不可解析 = false（口径解析失败降级面）
        assertFalse(
            default.breachedByDuration(
                dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec(
                    dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION,
                    duration = "bogus",
                ),
                started,
                0L,
                at(2026, 11, 16, 9, 30),
            ),
        )
    }

    // ============ advanceWorking ============

    @Test
    fun `advanceWorking——窗口顺延与恰达边界`() {
        // 16:30 + PT1H30M = 恰达 18:00（段内余量恰足）
        assertEquals(at(2026, 11, 13, 18, 0), default.advanceWorking(at(2026, 11, 13, 16, 30), "PT1H30M"))
        // 17:00 + PT2H = 周五 1h + 次工作日（周一）09:00-10:00 1h = 周一 10:00
        assertEquals(at(2026, 11, 16, 10, 0), default.advanceWorking(at(2026, 11, 13, 17, 0), "PT2H"))
        // 零时长 = from 原值
        assertEquals(at(2026, 11, 13, 10, 0), default.advanceWorking(at(2026, 11, 13, 10, 0), "PT0S"))
        // 时长不可解析 = null
        assertNull(default.advanceWorking(at(2026, 11, 13, 10, 0), "not-a-duration"))
    }

    @Test
    fun `advanceWorking——超 3660 日 null 饱和不造远期假时刻`() {
        // 3660 自然日工作容量 ≈ 2614 工作日 × 9h ≈ 23,526h——PT30000H 超容量即 null 饱和
        assertNull(default.advanceWorking(at(2026, 11, 13, 10, 0), "PT30000H"))
    }

    @Test
    fun `日历件——缺省窗口单段与 AT 解析失败降级与缺省暂停参`() {
        assertEquals(1, default.windows.size)
        // AT 时刻解析失败 = 不越限（降级面）与 atOnDate null
        assertFalse(default.breachedByAt("bad", at(2026, 11, 13, 8, 0), at(2026, 11, 13, 10, 0)))
        assertNull(default.atOnDate("9:30", at(2026, 11, 13, 8, 0)))
        // 缺省暂停参（pausedTotalMs=0 默认合成位）
        val spec =
            dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec(
                dev.yidafu.kortex.sla.policy.domain.table.ClockType.DURATION,
                duration = "PT30M",
            )
        assertTrue(default.breachedByDuration(spec, at(2026, 11, 13, 9, 0), now = at(2026, 11, 13, 9, 30)))
    }

    // ============ 口径可计算性 ============

    @Test
    fun `resolvable——DURATION 需时长 AT 需时刻 ABSOLUTE 恒真`() {
        val t =
            dev.yidafu.kortex.sla.policy.domain.table.ClockType.entries
                .toTypedArray()
        assertTrue(
            default.resolvable(
                dev.yidafu.kortex.sla.policy.domain.table
                    .SlaClockSpec(t[0], duration = "PT2H"),
            ),
        )
        assertFalse(
            default.resolvable(
                dev.yidafu.kortex.sla.policy.domain.table
                    .SlaClockSpec(t[0], duration = null),
            ),
        )
        assertTrue(
            default.resolvable(
                dev.yidafu.kortex.sla.policy.domain.table
                    .SlaClockSpec(t[1], at = "09:30"),
            ),
        )
        assertFalse(
            default.resolvable(
                dev.yidafu.kortex.sla.policy.domain.table
                    .SlaClockSpec(t[1], at = "9:30"),
            ),
        )
        assertTrue(
            default.resolvable(
                dev.yidafu.kortex.sla.policy.domain.table
                    .SlaClockSpec(t[2]),
            ),
        )
    }
}
