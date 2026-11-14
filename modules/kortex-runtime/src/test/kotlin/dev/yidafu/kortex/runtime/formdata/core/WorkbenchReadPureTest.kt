package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.SlaDocumentProjection
import dev.yidafu.kortex.runtime.formdata.core.query.DataQueryGuards
import dev.yidafu.kortex.runtime.formdata.core.query.DataQueryLimits
import dev.yidafu.kortex.runtime.formdata.core.query.DeadlineMarkComposer
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentListQuery
import dev.yidafu.kortex.runtime.formdata.core.query.ListPredicates
import dev.yidafu.kortex.runtime.formdata.core.query.RowCondition
import java.time.OffsetDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/*
 * WB 读面纯 JVM 单测（工单工作台读面核心设计 §5-1 WB1 行「纯 JVM：路由谓词构造单测 + mark 合成纯函数」
 * + WB4 算子矩阵/熔断守卫——零数据库依赖；Op 渲染经 QueryBuilder(false) 参数化形）。
 */
class WorkbenchReadPureTest {
    private val now: OffsetDateTime = OffsetDateTime.parse("2026-01-10T10:00:00+00:00")

    // ------------------------------------------------------------ 类型双列形态路由（§2-11-②）

    @Test
    fun `类型路由——一级 AA0000 走前缀闭区间谓词（Between 形）`() {
        val op = ListPredicates.typePredicate("030000", null)
        assertTrue(op is org.jetbrains.exposed.v1.core.Between, "一级码 = Between 形")
    }

    @Test
    fun `类型路由——二级 AABB00 走 wo_type_code 等值（Eq 形）`() {
        val op = ListPredicates.typePredicate("030100", null)
        assertTrue(op is org.jetbrains.exposed.v1.core.EqOp, "二级码 = 等值形")
    }

    @Test
    fun `类型路由——携 subCode 优先走 sub_code（与主列 AND 收窄）`() {
        val op = ListPredicates.typePredicate("030100", "030102")
        assertTrue(op is org.jetbrains.exposed.v1.core.AndOp, "双列收窄 = AND 形")
    }

    @Test
    fun `类型路由——仅 subCode 单列等值`() {
        val op = ListPredicates.typePredicate(null, "030102")
        assertTrue(op is org.jetbrains.exposed.v1.core.EqOp, "单 subCode = 等值形")
    }

    @Test
    fun `类型路由——三级码双列 OR 直判`() {
        val op = ListPredicates.typePredicate("030102", null)
        assertTrue(op is org.jetbrains.exposed.v1.core.OrOp, "三级码 = OR 双列形")
    }

    @Test
    fun `类型路由——空入参返回 null`() {
        assertNull(ListPredicates.typePredicate(null, null))
    }

    // ------------------------------------------------------------ keyword 两路与 deadlineFilter 三档

    @Test
    fun `keyword——business_key 等值 OR title 左前缀（Or 形）`() {
        val op = ListPredicates.keywordPredicate("水表")
        assertTrue(op is org.jetbrains.exposed.v1.core.OrOp, "keyword 两路 = OR 形")
    }

    @Test
    fun `keyword——空白返回 null（无谓词）`() {
        assertNull(ListPredicates.keywordPredicate("  "))
        assertNull(ListPredicates.keywordPredicate(null))
    }

    @Test
    fun `keyword——LIKE 通配转义`() {
        assertEquals("50\\%\\_x", ListPredicates.escapeLike("50%_x"))
    }

    @Test
    fun `deadlineFilter——UPCOMING 主表窗口谓词（And 形非空）`() {
        val q = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "UPCOMING", now = now)
        assertTrue(ListPredicates.deadlinePredicate(q, null) is org.jetbrains.exposed.v1.core.AndOp)
    }

    @Test
    fun `deadlineFilter——OVERDUE 主表直判（And 形非空）`() {
        val q = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "OVERDUE", now = now)
        assertTrue(ListPredicates.deadlinePredicate(q, null) is org.jetbrains.exposed.v1.core.AndOp)
    }

    @Test
    fun `deadlineFilter——BREACHED 投影键集 IN 与空集恒空`() {
        val q = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "BREACHED", now = now)
        assertTrue(ListPredicates.deadlinePredicate(q, emptySet()) === org.jetbrains.exposed.v1.core.Op.FALSE)
        assertTrue(ListPredicates.deadlinePredicate(q, null) === org.jetbrains.exposed.v1.core.Op.FALSE)
        val withKeys = ListPredicates.deadlinePredicate(q, setOf("BK1"))
        assertTrue(withKeys !== null && withKeys !== org.jetbrains.exposed.v1.core.Op.FALSE)
    }

    @Test
    fun `deadlineFilter——未知枚举返回 null（词表校验在 service）`() {
        val q = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "WRONG", now = now)
        assertNull(ListPredicates.deadlinePredicate(q, null))
    }

    @Test
    fun `主表直判超期——含等端边界与终态排除`() {
        val at = OffsetDateTime.parse("2026-01-10T09:00:00+00:00")
        assertTrue(ListPredicates.isOverdue(at, "PROCESSING", now))
        assertFalse(ListPredicates.isOverdue(now, "PROCESSING", now)) // 等端未超
        assertFalse(ListPredicates.isOverdue(at, "CLOSED", now)) // 终态恒否
        assertFalse(ListPredicates.isOverdue(null, "PROCESSING", now))
    }

    // ------------------------------------------------------------ deadlineMark 合成（§2-11-④）

    @Test
    fun `mark 合成——EXTENSION_PENDING 优先级最高`() {
        val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
        val mark =
            DeadlineMarkComposer.compose(
                at,
                pendingExtension = true,
                projection = SlaDocumentProjection(mark = "URGED"),
                degraded = false,
                now = now,
            )
        assertEquals(DeadlineMarkComposer.EXTENSION_PENDING, mark)
    }

    @Test
    fun `mark 合成——投影标记在场采信 SLA 权威`() {
        val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
        assertEquals(
            DeadlineMarkComposer.URGED,
            DeadlineMarkComposer.compose(at, false, SlaDocumentProjection(mark = "URGED"), false, now),
        )
        assertEquals(
            DeadlineMarkComposer.OVERDUE,
            DeadlineMarkComposer.compose(at, false, SlaDocumentProjection(mark = "OVERDUE"), false, now),
        )
    }

    @Test
    fun `mark 合成——投影缺位不造 URGED 只 NONE`() {
        val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
        assertEquals(DeadlineMarkComposer.NONE, DeadlineMarkComposer.compose(at, false, null, false, now))
    }

    @Test
    fun `mark 合成——降级三态 OVERDUE 主表直判`() {
        val past = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
        val future = OffsetDateTime.parse("2026-01-11T00:00:00+00:00")
        assertEquals(DeadlineMarkComposer.OVERDUE, DeadlineMarkComposer.compose(past, false, null, true, now))
        assertEquals(DeadlineMarkComposer.NONE, DeadlineMarkComposer.compose(future, false, null, true, now))
        assertEquals(
            DeadlineMarkComposer.EXTENSION_PENDING,
            DeadlineMarkComposer.compose(past, true, null, true, now),
        )
    }

    @Test
    fun `mark 合成——投影伪标记（URGED 或 OVERDUE 之外）不采信`() {
        val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
        assertEquals(
            DeadlineMarkComposer.NONE,
            DeadlineMarkComposer.compose(at, false, SlaDocumentProjection(mark = "WEIRD"), false, now),
        )
    }

    // ------------------------------------------------------------ WB4 守卫族（§2-6-2）

    private val columnTypes =
        mapOf(
            "name" to "character varying",
            "amount" to "numeric",
            "ok" to "boolean",
            "due_at" to "timestamp with time zone",
        )

    @Test
    fun `conditions 双闸——Gateway 20 条上限 42201`() {
        val conditions =
            (1..DataQueryLimits.MAX_CONDITIONS + 1).map { RowCondition("name", "EQ", listOf("v$it")) }
        val ex =
            assertThrows<KortexException> {
                DataQueryGuards.requireWellFormed(conditions, columnTypes)
            }
        assertEquals(42201, ex.errorCode.code)
    }

    @Test
    fun `值基数——BETWEEN 恰二 IN 一到一百 其余恰一空值拒`() {
        assertThrows<KortexException> { DataQueryGuards.requireCardinality(RowCondition("name", "BETWEEN", listOf("a"))) }
        assertThrows<KortexException> { DataQueryGuards.requireCardinality(RowCondition("name", "BETWEEN", listOf("a", "b", "c"))) }
        assertThrows<KortexException> { DataQueryGuards.requireCardinality(RowCondition("name", "IN", emptyList())) }
        assertThrows<KortexException> { DataQueryGuards.requireCardinality(RowCondition("name", "IN", (1..101).map { "$it" })) }
        assertThrows<KortexException> { DataQueryGuards.requireCardinality(RowCondition("name", "EQ", listOf(" "))) }
        assertThrows<KortexException> { DataQueryGuards.requireCardinality(RowCondition("name", "EQ", listOf("a", "b"))) }
        DataQueryGuards.requireCardinality(RowCondition("name", "IN", (1..100).map { "$it" }))
        DataQueryGuards.requireCardinality(RowCondition("name", "HAS_ANY", listOf("a", "b")))
    }

    @Test
    fun `算子矩阵——序关系拒非可排序列 文本算子拒非文本列`() {
        assertThrows<KortexException> { DataQueryGuards.requireOpTypeMatch("GT", "character varying") }
        assertThrows<KortexException> { DataQueryGuards.requireOpTypeMatch("CONTAINS", "numeric") }
        assertThrows<KortexException> { DataQueryGuards.requireOpTypeMatch("HAS_ANY", "boolean") }
        assertThrows<KortexException> { DataQueryGuards.requireOpTypeMatch("BETWEEN", "boolean") }
        DataQueryGuards.requireOpTypeMatch("GT", "timestamp with time zone")
        DataQueryGuards.requireOpTypeMatch("GE", "numeric")
        DataQueryGuards.requireOpTypeMatch("CONTAINS", "character varying")
        DataQueryGuards.requireOpTypeMatch("CONTAINS", "text")
        DataQueryGuards.requireOpTypeMatch("EQ", "boolean") // EQ/NE/IN 不限
    }

    @Test
    fun `CONTAINS 检索串下限——单字符拒`() {
        val ex =
            assertThrows<KortexException> {
                DataQueryGuards.requireWellFormed(listOf(RowCondition("name", "CONTAINS", listOf("a"))), columnTypes)
            }
        assertEquals(42201, ex.errorCode.code)
        DataQueryGuards.requireWellFormed(listOf(RowCondition("name", "CONTAINS", listOf("ab"))), columnTypes)
    }

    @Test
    fun `白名单外列 42201`() {
        val ex =
            assertThrows<KortexException> {
                DataQueryGuards.requireWellFormed(listOf(RowCondition("ghost_col", "EQ", listOf("x"))), columnTypes)
            }
        assertEquals(42201, ex.errorCode.code)
    }

    @Test
    fun `date-only 串绑 timestamp——单值午夜 BETWEEN 末日展开`() {
        assertEquals("2026-01-05T00:00:00", DataQueryGuards.bindValueFor("2026-01-05", isTimestamp = true, endOfDay = false))
        assertEquals("2026-01-06T23:59:59.999999", DataQueryGuards.bindValueFor("2026-01-06", isTimestamp = true, endOfDay = true))
        assertEquals("2026-01-05", DataQueryGuards.bindValueFor("2026-01-05", isTimestamp = false, endOfDay = false))
        assertEquals("2026-01-05T10:00", DataQueryGuards.bindValueFor("2026-01-05T10:00", isTimestamp = true, endOfDay = false))
    }

    @Test
    fun `模糊算子判定与 LIKE 转义`() {
        assertTrue(DataQueryGuards.isFuzzy("CONTAINS"))
        assertTrue(DataQueryGuards.isFuzzy("HAS_ANY"))
        assertFalse(DataQueryGuards.isFuzzy("EQ"))
        assertEquals("a\\%b\\_c\\\\", DataQueryGuards.escapeLike("a%b_c\\"))
    }

    @Test
    fun `JSON 树脚本上下文基线——纯对象形状稳定（渲染段求值输入同构锚）`() {
        val tree =
            buildJsonObject {
                put("amount", 10.5)
                put("note", "首单")
            }
        assertEquals(2, tree.size)
        assertEquals("首单", tree["note"].toString().trim('"'))
    }
}
