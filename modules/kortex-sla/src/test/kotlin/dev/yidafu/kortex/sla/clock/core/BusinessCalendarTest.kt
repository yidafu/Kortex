package dev.yidafu.kortex.sla.clock.core

import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

/*
 * 业务日历矩阵全覆盖（S1 单测行——BusinessCalendarTest 8 用例对照）：
 * 窗口解析（非法段整体回退/多段/空串）/ isWorkday（缺位回落周一~五 + dateType 两态）/
 * workingMillisBetween（跨日重叠/节假日零计时/3660 截断/from≥to=0）/ breachedByAt（自然时刻）/
 * breachedByDuration（工作时长口径）/ advanceWorking（窗口顺延/边界恰达/超 3660 null）。
 * 计时区钉 UTC（窗口本地时刻即 UTC 墙钟——矩阵确定性）。
 */
class BusinessCalendarTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val utc = ZoneOffset.UTC
        val default = BusinessCalendar(utc)

        fun at(
            y: Int,
            mo: Int,
            d: Int,
            h: Int,
            mi: Int = 0,
        ): Instant =
            ZonedDateTime
                .of(y, mo, d, h, mi, 0, 0, utc)
                .toInstant()

        // ============ 窗口解析 ============

        test("窗口解析——缺省单段与多段并列") {
            BusinessCalendar.parseWindows("09:00-18:00") shouldBe listOf(LocalTime.of(9, 0) to LocalTime.of(18, 0))
            BusinessCalendar.parseWindows("08:00-12:00,13:00-17:00") shouldBe
                listOf(
                    LocalTime.of(8, 0) to LocalTime.of(12, 0),
                    LocalTime.of(13, 0) to LocalTime.of(17, 0),
                )
        }

        test("窗口解析——任一段非法整体回退缺省（不部分生效）") {
            val fallback = listOf(LocalTime.of(9, 0) to LocalTime.of(18, 0))
            BusinessCalendar.parseWindows("09:00-18:00,broken") shouldBe fallback
            BusinessCalendar.parseWindows("18:00-09:00") shouldBe fallback
            BusinessCalendar.parseWindows("0900-1800") shouldBe fallback
            BusinessCalendar.parseWindows("") shouldBe fallback
            BusinessCalendar.parseWindows(",,") shouldBe fallback
        }

        // ============ 工作日判定 ============

        test("isWorkday——契约缺位回落周一至五") {
            // 2026-11-13 周五 / 11-14 周六
            default.isWorkday(LocalDate.of(2026, 11, 13)).shouldBeTrue()
            default.isWorkday(LocalDate.of(2026, 11, 14)).shouldBeFalse()
        }

        test("isWorkday——dateType 两态与解析异常回落") {
            val adjusted = BusinessCalendar(utc, "09:00-18:00") { if (it.dayOfWeek.value == 6) "ADJUSTED_WORKDAY" else null }
            adjusted.isWorkday(LocalDate.of(2026, 11, 14)).shouldBeTrue()
            val rest = BusinessCalendar(utc, "09:00-18:00") { "HOLIDAY" }
            rest.isWorkday(LocalDate.of(2026, 11, 13)).shouldBeFalse()
            val throwing = BusinessCalendar(utc, "09:00-18:00") { error("roster down") }
            // 解析异常回落星期判定：周五仍为工作日
            throwing.isWorkday(LocalDate.of(2026, 11, 13)).shouldBeTrue()
        }

        // ============ workingMillisBetween ============

        test("工作毫秒——同日窗内重叠与 from 大于等于 to 零") {
            val from = at(2026, 11, 13, 10, 0)
            val to = at(2026, 11, 13, 11, 30)
            default.workingMillisBetween(from, to) shouldBe Duration.ofMinutes(90).toMillis()
            default.workingMillisBetween(to, from) shouldBe 0L
            default.workingMillisBetween(from, from) shouldBe 0L
        }

        test("工作毫秒——跨日重叠与周末零计时") {
            // 周五 17:00 → 周一 10:00：周五 17-18 一小时 + 周末零 + 周一 09-10 一小时 = 2 小时
            val from = at(2026, 11, 13, 17, 0)
            val to = at(2026, 11, 16, 10, 0)
            default.workingMillisBetween(from, to) shouldBe Duration.ofHours(2).toMillis()
        }

        test("工作毫秒——节假日整日零计时（dateType 契约）") {
            val holiday = BusinessCalendar(utc, "09:00-18:00") { if (it == LocalDate.of(2026, 11, 13)) "HOLIDAY" else null }
            // 周五（假期）→ 周一 10:00：只有周一 09-10 一小时
            holiday.workingMillisBetween(at(2026, 11, 13, 8, 0), at(2026, 11, 16, 10, 0)) shouldBe
                Duration.ofHours(1).toMillis()
        }

        // ============ 越限判定 ============

        test("breachedByAt——起算日自然时刻不因日历漂移") {
            val started = at(2026, 11, 13, 8, 0)
            default.breachedByAt("09:30", started, at(2026, 11, 13, 9, 29)).shouldBeFalse()
            default.breachedByAt("09:30", started, at(2026, 11, 13, 9, 30)).shouldBeTrue()
        }

        test("breachedByDuration——工作时长口径含跨窗与暂停移项") {
            val started = at(2026, 11, 13, 16, 0)
            val spec =
                SlaClockSpec(
                    ClockType.DURATION,
                    duration = "PT2H",
                )
            // 16:00-18:00 = 2h → 恰达阈值即越限
            default
                .breachedByDuration(spec, started, pausedTotalMs = 0L, now = at(2026, 11, 13, 18, 0)) shouldBe true
            // 次日 09:30（2.5h）> 2h
            default.breachedByDuration(spec, started, 0L, at(2026, 11, 16, 9, 30)).shouldBeTrue()
            // 暂停累计 1h 移项（threshold + pausedTotalMs 代数由调用方折算——此处证 pausedTotalMs 扣减向）
            default
                .breachedByDuration(
                    spec,
                    started,
                    pausedTotalMs = Duration.ofHours(2).toMillis(),
                    now = at(2026, 11, 13, 18, 0),
                ).shouldBeFalse()
            // 时长不可解析 = false（口径解析失败降级面）
            default
                .breachedByDuration(
                    SlaClockSpec(
                        ClockType.DURATION,
                        duration = "bogus",
                    ),
                    started,
                    0L,
                    at(2026, 11, 16, 9, 30),
                ).shouldBeFalse()
        }

        // ============ advanceWorking ============

        test("advanceWorking——窗口顺延与恰达边界") {
            // 16:30 + PT1H30M = 恰达 18:00（段内余量恰足）
            default.advanceWorking(at(2026, 11, 13, 16, 30), "PT1H30M") shouldBe at(2026, 11, 13, 18, 0)
            // 17:00 + PT2H = 周五 1h + 次工作日（周一）09:00-10:00 1h = 周一 10:00
            default.advanceWorking(at(2026, 11, 13, 17, 0), "PT2H") shouldBe at(2026, 11, 16, 10, 0)
            // 零时长 = from 原值
            default.advanceWorking(at(2026, 11, 13, 10, 0), "PT0S") shouldBe at(2026, 11, 13, 10, 0)
            // 时长不可解析 = null
            default.advanceWorking(at(2026, 11, 13, 10, 0), "not-a-duration").shouldBeNull()
        }

        test("advanceWorking——超 3660 日 null 饱和不造远期假时刻") {
            // 3660 自然日工作容量 ≈ 2614 工作日 × 9h ≈ 23,526h——PT30000H 超容量即 null 饱和
            default.advanceWorking(at(2026, 11, 13, 10, 0), "PT30000H").shouldBeNull()
        }

        test("日历件——缺省窗口单段与 AT 解析失败降级与缺省暂停参") {
            default.windows.size shouldBe 1
            // AT 时刻解析失败 = 不越限（降级面）与 atOnDate null
            default.breachedByAt("bad", at(2026, 11, 13, 8, 0), at(2026, 11, 13, 10, 0)).shouldBeFalse()
            default.atOnDate("9:30", at(2026, 11, 13, 8, 0)).shouldBeNull()
            // 缺省暂停参（pausedTotalMs=0 默认合成位）
            val spec =
                SlaClockSpec(
                    ClockType.DURATION,
                    duration = "PT30M",
                )
            default
                .breachedByDuration(spec, at(2026, 11, 13, 9, 0), now = at(2026, 11, 13, 9, 30)) shouldBe true
        }

        // ============ 口径可计算性 ============

        test("resolvable——DURATION 需时长 AT 需时刻 ABSOLUTE 恒真") {
            val t = ClockType.entries.toTypedArray()
            default
                .resolvable(
                    SlaClockSpec(t[0], duration = "PT2H"),
                ).shouldBeTrue()
            default
                .resolvable(
                    SlaClockSpec(t[0], duration = null),
                ).shouldBeFalse()
            default
                .resolvable(
                    SlaClockSpec(t[1], at = "09:30"),
                ).shouldBeTrue()
            default
                .resolvable(
                    SlaClockSpec(t[1], at = "9:30"),
                ).shouldBeFalse()
            default
                .resolvable(
                    SlaClockSpec(t[2]),
                ).shouldBeTrue()
        }
    })
