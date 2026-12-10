package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.SlaDocumentProjection
import dev.yidafu.kortex.runtime.formdata.core.query.DataQueryGuards
import dev.yidafu.kortex.runtime.formdata.core.query.DataQueryLimits
import dev.yidafu.kortex.runtime.formdata.core.query.DeadlineMarkComposer
import dev.yidafu.kortex.runtime.formdata.core.query.DocumentListQuery
import dev.yidafu.kortex.runtime.formdata.core.query.ListPredicates
import dev.yidafu.kortex.runtime.formdata.core.query.RowCondition
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.AndOp
import org.jetbrains.exposed.v1.core.Between
import org.jetbrains.exposed.v1.core.EqOp
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.OrOp

/*
 * WB 读面纯 JVM 单测（WB1 行「纯 JVM：路由谓词构造单测 + mark 合成纯函数」
 * + WB4 算子矩阵/熔断守卫——零数据库依赖；Op 渲染经 QueryBuilder(false) 参数化形）。
 */
class WorkbenchReadPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now: OffsetDateTime = OffsetDateTime.parse("2026-01-10T10:00:00+00:00")

        // ------------------------------------------------------------ 类型双列形态路由

        test("类型路由——一级 AA0000 走前缀闭区间谓词（Between 形）") {
            val op = ListPredicates.typePredicate("030000", null)
            (op is Between).shouldBe(true, "一级码 = Between 形")
        }

        test("类型路由——二级 AABB00 走 wo_type_code 等值（Eq 形）") {
            val op = ListPredicates.typePredicate("030100", null)
            (op is EqOp).shouldBe(true, "二级码 = 等值形")
        }

        test("类型路由——携 subCode 优先走 sub_code（与主列 AND 收窄）") {
            val op = ListPredicates.typePredicate("030100", "030102")
            (op is AndOp).shouldBe(true, "双列收窄 = AND 形")
        }

        test("类型路由——仅 subCode 单列等值") {
            val op = ListPredicates.typePredicate(null, "030102")
            (op is EqOp).shouldBe(true, "单 subCode = 等值形")
        }

        test("类型路由——三级码双列 OR 直判") {
            val op = ListPredicates.typePredicate("030102", null)
            (op is OrOp).shouldBe(true, "三级码 = OR 双列形")
        }

        test("类型路由——空入参返回 null") {
            ListPredicates.typePredicate(null, null).shouldBeNull()
        }

        // ------------------------------------------------------------ keyword 两路与 deadlineFilter 三档

        test("keyword——business_key 等值 OR title 左前缀（Or 形）") {
            val op = ListPredicates.keywordPredicate("水表")
            (op is OrOp).shouldBe(true, "keyword 两路 = OR 形")
        }

        test("keyword——空白返回 null（无谓词）") {
            ListPredicates.keywordPredicate("  ").shouldBeNull()
            ListPredicates.keywordPredicate(null).shouldBeNull()
        }

        test("keyword——LIKE 通配转义") {
            ListPredicates.escapeLike("50%_x") shouldBe "50\\%\\_x"
        }

        test("deadlineFilter——UPCOMING 与 OVERDUE 同形复合 AND（形态面；SQL 谓词面由 WorkbenchReadIT 承载）") {
            // 两档在 ListPredicates.kt:101-113 各产三条子句的复合 AND——Exposed Op 树在此不暴露子句枚举面，
            // 纯 JVM 面只能鉴别「形 = AndOp」，两臂不可互相鉴别；故合为一例不再宣称档位差异。
            // 窗口边界（now 至 now+24h 含等端）与终态排除子句（:112 notInList TERMINAL_STATUSES）的 SQL 行为面
            // 由 WorkbenchReadIT:675-685（UPCOMING 含等端 / OVERDUE 主表直判）与下方 isOverdue 终态恒否承载。
            val upcoming = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "UPCOMING", now = now)
            (ListPredicates.deadlinePredicate(upcoming, null) is AndOp).shouldBe(true, "UPCOMING = 复合 AND 形")
            val overdue = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "OVERDUE", now = now)
            (ListPredicates.deadlinePredicate(overdue, null) is AndOp).shouldBe(true, "OVERDUE = 复合 AND 形")
        }

        test("deadlineFilter——BREACHED 投影键集 IN 与空集恒空") {
            val q = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "BREACHED", now = now)
            (ListPredicates.deadlinePredicate(q, emptySet()) === Op.FALSE) shouldBe true
            (ListPredicates.deadlinePredicate(q, null) === Op.FALSE) shouldBe true
            val withKeys = ListPredicates.deadlinePredicate(q, setOf("BK1"))
            (withKeys !== null && withKeys !== Op.FALSE) shouldBe true
        }

        test("deadlineFilter——未知枚举返回 null（词表校验在 service）") {
            val q = DocumentListQuery(scope = "MINE", actor = "a", deadlineFilter = "WRONG", now = now)
            ListPredicates.deadlinePredicate(q, null).shouldBeNull()
        }

        test("主表直判超期——含等端边界与终态排除") {
            val at = OffsetDateTime.parse("2026-01-10T09:00:00+00:00")
            ListPredicates.isOverdue(at, "PROCESSING", now) shouldBe true
            // 等端未超
            ListPredicates.isOverdue(now, "PROCESSING", now) shouldBe false
            // 终态恒否
            ListPredicates.isOverdue(at, "CLOSED", now) shouldBe false
            ListPredicates.isOverdue(null, "PROCESSING", now) shouldBe false
        }

        // ------------------------------------------------------------ deadlineMark 合成

        test("mark 合成——EXTENSION_PENDING 优先级最高") {
            val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
            val mark =
                DeadlineMarkComposer.compose(
                    at,
                    pendingExtension = true,
                    projection = SlaDocumentProjection(mark = "URGED"),
                    degraded = false,
                    now = now,
                )
            mark shouldBe DeadlineMarkComposer.EXTENSION_PENDING
        }

        test("mark 合成——投影标记在场采信 SLA 权威") {
            val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
            DeadlineMarkComposer.compose(at, false, SlaDocumentProjection(mark = "URGED"), false, now) shouldBe
                DeadlineMarkComposer.URGED
            DeadlineMarkComposer.compose(at, false, SlaDocumentProjection(mark = "OVERDUE"), false, now) shouldBe
                DeadlineMarkComposer.OVERDUE
        }

        test("mark 合成——投影缺位不造 URGED 只 NONE") {
            val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
            DeadlineMarkComposer.compose(at, false, null, false, now) shouldBe DeadlineMarkComposer.NONE
        }

        test("mark 合成——降级三态 OVERDUE 主表直判") {
            val past = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
            val future = OffsetDateTime.parse("2026-01-11T00:00:00+00:00")
            DeadlineMarkComposer.compose(past, false, null, true, now) shouldBe DeadlineMarkComposer.OVERDUE
            DeadlineMarkComposer.compose(future, false, null, true, now) shouldBe DeadlineMarkComposer.NONE
            DeadlineMarkComposer.compose(past, true, null, true, now) shouldBe DeadlineMarkComposer.EXTENSION_PENDING
        }

        test("mark 合成——投影伪标记（URGED 或 OVERDUE 之外）不采信") {
            val at = OffsetDateTime.parse("2026-01-09T00:00:00+00:00")
            DeadlineMarkComposer.compose(at, false, SlaDocumentProjection(mark = "WEIRD"), false, now) shouldBe
                DeadlineMarkComposer.NONE
        }

        // ------------------------------------------------------------ WB4 守卫族

        val columnTypes =
            mapOf(
                "name" to "character varying",
                "amount" to "numeric",
                "ok" to "boolean",
                "due_at" to "timestamp with time zone",
            )

        test("conditions 双闸——Gateway 20 条上限 42201") {
            val conditions = (1..DataQueryLimits.MAX_CONDITIONS + 1).map { RowCondition("name", "EQ", listOf("v$it")) }
            val ex =
                shouldThrow<KortexException> {
                    DataQueryGuards.requireWellFormed(conditions, columnTypes)
                }
            ex.errorCode.code shouldBe 42201
        }

        test("值基数——BETWEEN 恰二 IN 一到一百 其余恰一空值拒") {
            // 拒绝臂逐点钉 42201 = ErrorCodes.VALIDATION_FAILED（DataQueryGuards.kt:78-94 单臂单码）
            shouldThrow<KortexException> {
                DataQueryGuards.requireCardinality(RowCondition("name", "BETWEEN", listOf("a")))
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireCardinality(RowCondition("name", "BETWEEN", listOf("a", "b", "c")))
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireCardinality(RowCondition("name", "IN", emptyList()))
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireCardinality(RowCondition("name", "IN", (1..101).map { "$it" }))
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireCardinality(RowCondition("name", "EQ", listOf(" ")))
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireCardinality(RowCondition("name", "EQ", listOf("a", "b")))
            }.errorCode.code shouldBe 42201
            // 放行臂：合法基数不抛（IN 上限内 / HAS_ANY 多值）
            shouldNotThrowAny { DataQueryGuards.requireCardinality(RowCondition("name", "IN", (1..100).map { "$it" })) }
            shouldNotThrowAny { DataQueryGuards.requireCardinality(RowCondition("name", "HAS_ANY", listOf("a", "b"))) }
        }

        test("算子矩阵——序关系拒非可排序列 文本算子拒非文本列") {
            // 拒绝臂逐点钉 42201（DataQueryGuards.kt:102-130 三臂同码 VALIDATION_FAILED）
            shouldThrow<KortexException> {
                DataQueryGuards.requireOpTypeMatch("GT", "character varying")
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireOpTypeMatch("CONTAINS", "numeric")
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireOpTypeMatch("HAS_ANY", "boolean")
            }.errorCode.code shouldBe 42201
            shouldThrow<KortexException> {
                DataQueryGuards.requireOpTypeMatch("BETWEEN", "boolean")
            }.errorCode.code shouldBe 42201
            // 放行臂：矩阵允许组合不抛
            shouldNotThrowAny { DataQueryGuards.requireOpTypeMatch("GT", "timestamp with time zone") }
            shouldNotThrowAny { DataQueryGuards.requireOpTypeMatch("GE", "numeric") }
            shouldNotThrowAny { DataQueryGuards.requireOpTypeMatch("CONTAINS", "character varying") }
            shouldNotThrowAny { DataQueryGuards.requireOpTypeMatch("CONTAINS", "text") }
            // EQ/NE/IN 不限
            shouldNotThrowAny { DataQueryGuards.requireOpTypeMatch("EQ", "boolean") }
        }

        test("CONTAINS 检索串下限——单字符拒") {
            val ex =
                shouldThrow<KortexException> {
                    DataQueryGuards.requireWellFormed(listOf(RowCondition("name", "CONTAINS", listOf("a"))), columnTypes)
                }
            ex.errorCode.code shouldBe 42201
            // 放行臂：两字符检索串达下限不抛
            shouldNotThrowAny {
                DataQueryGuards.requireWellFormed(listOf(RowCondition("name", "CONTAINS", listOf("ab"))), columnTypes)
            }
        }

        test("白名单外列 42201") {
            val ex =
                shouldThrow<KortexException> {
                    DataQueryGuards.requireWellFormed(listOf(RowCondition("ghost_col", "EQ", listOf("x"))), columnTypes)
                }
            ex.errorCode.code shouldBe 42201
        }

        test("date-only 串绑 timestamp——单值午夜 BETWEEN 末日展开") {
            DataQueryGuards.bindValueFor("2026-01-05", isTimestamp = true, endOfDay = false) shouldBe "2026-01-05T00:00:00"
            DataQueryGuards.bindValueFor("2026-01-06", isTimestamp = true, endOfDay = true) shouldBe "2026-01-06T23:59:59.999999"
            DataQueryGuards.bindValueFor("2026-01-05", isTimestamp = false, endOfDay = false) shouldBe "2026-01-05"
            DataQueryGuards.bindValueFor("2026-01-05T10:00", isTimestamp = true, endOfDay = false) shouldBe "2026-01-05T10:00"
        }

        test("模糊算子判定与 LIKE 转义") {
            DataQueryGuards.isFuzzy("CONTAINS") shouldBe true
            DataQueryGuards.isFuzzy("HAS_ANY") shouldBe true
            DataQueryGuards.isFuzzy("EQ") shouldBe false
            DataQueryGuards.escapeLike("a%b_c\\") shouldBe "a\\%b\\_c\\\\"
        }
    })
