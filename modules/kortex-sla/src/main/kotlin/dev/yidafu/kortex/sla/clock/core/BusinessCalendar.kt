package dev.yidafu.kortex.sla.clock.core

import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/*
 * 业务日历纯函数（§2.4.2 / §2.5.7-⑤——BusinessCalendarTest 8 用例对照）：
 * 窗口解析（任一段非法整体回退缺省 09:00-18:00，不部分生效）/ 工作日判定（dateType ∈ {WORKDAY,
 * ADJUSTED_WORKDAY}；契约缺席或调用异常回落周一~五）/ workingMillisBetween（[from, to) 逐日迭代
 * × 每日各窗口重叠毫秒求和；3660 自然日截断饱和）/ breachedByDuration / breachedByAt（自然时刻，
 * 不因日历漂移）/ advanceWorking（沿日历前推达阈值；超 3660 日 null 饱和不造远期假时刻）。
 *
 * 仅 DURATION 口径走日历；AT 口径、TTR 绝对时点、停留阈值均自然时间（§1.2-2）。
 * 计时区 = 构造注入 ZoneId（SLA 唯一时区语义载体，测试注入点，不设配置键）。
 */
class BusinessCalendar(
    private val zone: ZoneId = ZoneId.systemDefault(),
    windowSpec: String = DEFAULT_WINDOW_SPEC,
    /** dateType 解析缝（kotlinx 侧 RosterViewApi 桥装由提供方封装；null/异常 = 回落周一~五） */
    private val dateTypeResolver: ((LocalDate) -> String?)? = null,
) {
    val windows: List<Pair<LocalTime, LocalTime>> = parseWindows(windowSpec)

    /** 工作日判定：WORKDAY/ADJUSTED_WORKDAY 为工作日；解析缝缺位或异常回落星期判定（runCatching） */
    fun isWorkday(date: LocalDate): Boolean {
        val declared =
            dateTypeResolver?.let { resolver ->
                runCatching { resolver(date) }.getOrNull()
            }
        if (declared != null) {
            return declared == "WORKDAY" || declared == "ADJUSTED_WORKDAY"
        }
        val dow = date.dayOfWeek.value
        return dow <= FRIDAY_DAY_OF_WEEK
    }

    /** [from, to) 工作毫秒和：逐日迭代 × 每日各窗口重叠求和；from ≥ to = 0；3660 自然日截断饱和 */
    fun workingMillisBetween(
        from: Instant,
        to: Instant,
    ): Long {
        if (!from.isBefore(to)) return 0L
        var total = 0L
        var day = from.atZone(zone).toLocalDate()
        val endDate = to.atZone(zone).toLocalDate()
        var days = 0
        while (!day.isAfter(endDate) && days < MAX_CALENDAR_DAYS) {
            if (isWorkday(day)) {
                for ((start, end) in windows) {
                    val winStart = ZonedDateTime.of(day, start, zone).toInstant()
                    val winEnd = ZonedDateTime.of(day, end, zone).toInstant()
                    val lo = if (from.isAfter(winStart)) from else winStart
                    val hi = if (to.isBefore(winEnd)) to else winEnd
                    if (lo.isBefore(hi)) total += Duration.between(lo, hi).toMillis()
                }
            }
            day = day.plusDays(1)
            days++
        }
        return total
    }

    /** DURATION 越限判定：elapsed 工作毫秒 − 暂停累计 ≥ 阈值；时长解析失败 = false（调用方口径解析降级面） */
    fun breachedByDuration(
        spec: SlaClockSpec,
        startedAt: Instant,
        pausedTotalMs: Long = 0L,
        now: Instant,
    ): Boolean {
        val duration = parseDuration(spec.duration) ?: return false
        val elapsed = workingMillisBetween(startedAt, now) - pausedTotalMs
        return elapsed >= duration.toMillis()
    }

    /** AT 越限判定：起算日 HH:mm 自然时刻（不因日历漂移——BusinessCalendar.breachedByAt :98-112 对齐） */
    fun breachedByAt(
        at: String,
        startedAt: Instant,
        now: Instant,
    ): Boolean {
        val threshold = atOnDate(at, startedAt) ?: return false
        return !now.isBefore(threshold)
    }

    /** AT 口径截止时刻 = 起算日 HH:mm（解析失败 null——R11 首响与 TTO-AT 共用） */
    fun atOnDate(
        at: String,
        on: Instant,
    ): Instant? {
        val time = parseAtTime(at) ?: return null
        return ZonedDateTime.of(on.atZone(zone).toLocalDate(), time, zone).toInstant()
    }

    /** DURATION 口径截止时刻前推投影（next_due_at 反解——§2.5.7-⑦）：沿日历累计达阈值时刻；超 3660 日 null 饱和 */
    fun advanceWorking(
        from: Instant,
        durationSpec: String?,
    ): Instant? {
        val duration = parseDuration(durationSpec) ?: return null
        var remaining = duration.toMillis()
        if (remaining <= 0L) return from
        var day = from.atZone(zone).toLocalDate()
        var cursor = from
        var days = 0
        while (days < MAX_CALENDAR_DAYS) {
            if (isWorkday(day)) {
                for ((start, end) in windows) {
                    val winStart = ZonedDateTime.of(day, start, zone).toInstant()
                    val winEnd = ZonedDateTime.of(day, end, zone).toInstant()
                    val segStart = if (cursor.isAfter(winStart)) cursor else winStart
                    if (!segStart.isBefore(winEnd)) continue
                    val segMillis = Duration.between(segStart, winEnd).toMillis()
                    if (segMillis >= remaining) {
                        return segStart.plusMillis(remaining)
                    }
                    remaining -= segMillis
                    cursor = winEnd
                }
            }
            day = day.plusDays(1)
            days++
            cursor = ZonedDateTime.of(day, LocalTime.MIN, zone).toInstant()
        }
        return null
    }

    /** 口径可计算性判定（扫描器页内 specOf 降级面：DURATION 需可解析时长 / AT 需可解析时刻） */
    fun resolvable(spec: SlaClockSpec): Boolean =
        when (spec.type) {
            ClockType.DURATION -> parseDuration(spec.duration) != null
            ClockType.AT -> parseAtTime(spec.at) != null
            ClockType.ABSOLUTE -> true
        }

    companion object {
        const val DEFAULT_WINDOW_SPEC = "09:00-18:00"

        /** 逐日迭代截断上限（3660 自然日防死循环——原仓 :59/:135-164 对齐） */
        const val MAX_CALENDAR_DAYS = 3660

        private const val FRIDAY_DAY_OF_WEEK = 5

        /**
         * 窗口解析：`HH:mm-HH:mm` 多段逗号分隔；任一段非法（段数 0 / 起 ≥ 止 / 格式不合法）整体回退缺省
         * （parseWindows 不部分生效——原仓 :172-186 对齐）
         */
        fun parseWindows(spec: String): List<Pair<LocalTime, LocalTime>> {
            val parsed =
                spec
                    .split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .mapNotNull { seg ->
                        seg.split('-').takeIf { it.size == 2 }?.let { parts ->
                            runCatching {
                                val start = LocalTime.parse(parts[0].trim())
                                val end = LocalTime.parse(parts[1].trim())
                                if (start.isBefore(end)) start to end else null
                            }.getOrNull()
                        }
                    }
            return if (parsed.isEmpty()) {
                listOf(LocalTime.of(9, 0) to LocalTime.of(18, 0))
            } else {
                parsed
            }
        }

        /** ISO-8601 时长解析（PT2H 形；null = 口径解析失败降级不计时） */
        fun parseDuration(raw: String?): Duration? = raw?.let { runCatching { Duration.parse(it) }.getOrNull() }

        /** HH:mm 时刻解析（严格两位分节；null = 口径解析失败降级） */
        fun parseAtTime(raw: String?): LocalTime? = raw?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
    }
}
