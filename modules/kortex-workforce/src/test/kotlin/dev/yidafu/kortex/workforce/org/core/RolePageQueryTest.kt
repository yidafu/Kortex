package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.api.KortexException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe

/*
 * 角色分页 DSL 解析单测（filter 白名单 name/status；sort 白名单 name/status/createTime）。
 */
class RolePageQueryTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /**
         * 拒绝臂统一校验 42201 + 字段级明细，避免只断言异常类型。
         * 留作 spec 体内局部函数：同名同签名 helper 在 PersonPageQueryTest 内也声明，
         * 提到文件级私有顶层函数会同包重声明（Redeclaration）。
         */
        fun assertRejected(
            vararg fragments: String,
            block: () -> Unit,
        ) {
            val ex = shouldThrow<KortexException> { block() }
            ex.errorCode.code shouldBe 42201
            val text = ex.issues.orEmpty().joinToString { it.message }
            fragments.forEach { withClue("实际：$text") { text.contains(it).shouldBeTrue() } }
        }

        test("合法 filter 与 sort 解析") {
            val q = RolePageQuery.parse(2, 50, "name,asc;createTime,desc", "status:eq:ENABLED;name:contains:调度")
            q.page shouldBe 2
            q.size shouldBe 50
            q.sorts shouldBe listOf("name" to true, "createTime" to false)
            q.filters.size shouldBe 2
            q.filters[0].field shouldBe "status"
            q.filters[1].field shouldBe "name"
        }

        test("缺省序——无 sort 无 filter") {
            val q = RolePageQuery.parse(0, 500, null, null)
            q.page shouldBe 1
            q.size shouldBe 200
            q.sorts.size shouldBe 0
            q.filters.size shouldBe 0
        }

        test("白名单外字段拒绝") {
            assertRejected("不可排序字段：roleKey") {
                RolePageQuery.parse(1, 20, "roleKey,asc", null)
            }
            assertRejected("不可过滤字段：description") {
                RolePageQuery.parse(1, 20, null, "description:contains:x")
            }
        }

        test("非法排序方向与缺失过滤值拒绝") {
            assertRejected("排序方向仅支持 asc/desc：up") {
                RolePageQuery.parse(1, 20, "name,up", null)
            }
            assertRejected("过滤值不可为空：status") {
                RolePageQuery.parse(1, 20, null, "status:eq:")
            }
        }

        test("不支持算子拒绝（仅 eq 与 contains）") {
            assertRejected("过滤操作符仅支持 eq/contains") {
                RolePageQuery.parse(1, 20, null, "status:in:A,B")
            }
        }
    })
