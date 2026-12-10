package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.api.KortexException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/*
 * 人员分页 DSL 解析单测（filter 白名单 name/status/employeeNo/username/orgId eq + contains；
 * sort 白名单 name/status/employeeNo/createTime——白名单外字段/算子 42201 载体）。
 */
class PersonPageQueryTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /**
         * 拒绝臂统一校验 42201 + 字段级明细，避免只断言异常类型。
         * 留作 spec 体内局部函数：同名同签名 helper 在 RolePageQueryTest 内也声明，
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
            val q = PersonPageQuery.parse(1, 20, "name,asc;createTime,desc", "status:eq:ACTIVE;name:contains:张")
            q.page shouldBe 1
            q.size shouldBe 20
            q.sorts shouldBe listOf("name" to true, "createTime" to false)
            q.filters.size shouldBe 2
            q.filters[0].field shouldBe "status"
            q.filters[1].field shouldBe "name"
        }

        test("orgId 仅支持 eq") {
            val ok = PersonPageQuery.parse(1, 20, null, "orgId:eq:42")
            ok.filters[0].field shouldBe "orgId"
            assertRejected("orgId 仅支持 eq") {
                PersonPageQuery.parse(1, 20, null, "orgId:contains:4")
            }
        }

        test("白名单外字段拒绝") {
            assertRejected("不可排序字段：password") {
                PersonPageQuery.parse(1, 20, "password,asc", null)
            }
            assertRejected("不可过滤字段：mobile") {
                PersonPageQuery.parse(1, 20, null, "mobile:eq:138")
            }
        }

        test("非法排序方向与缺失过滤值拒绝") {
            assertRejected("排序方向仅支持 asc/desc：up") {
                PersonPageQuery.parse(1, 20, "name,up", null)
            }
            assertRejected("过滤值缺失：status") {
                PersonPageQuery.parse(1, 20, null, "status:eq:")
            }
        }

        test("不支持算子拒绝（仅 eq 与 contains）") {
            assertRejected("人员列表不支持该过滤算子：in") {
                PersonPageQuery.parse(1, 20, null, "status:in:A,B")
            }
            assertRejected("人员列表不支持该过滤算子：between") {
                PersonPageQuery.parse(1, 20, null, "status:between:A,B")
            }
        }

        test("空入参回落缺省并钳制页参") {
            val q = PersonPageQuery.parse(0, 999, null, null)
            q.page shouldBe 1
            (q.size <= PersonPageQuery.MAX_PAGE_SIZE).shouldBeTrue()
            q.size shouldBe PersonPageQuery.MAX_PAGE_SIZE
            q.sorts.shouldBeEmpty()
            q.filters.shouldBeEmpty()
        }

        test("空白字符串入参等同未携带") {
            val q = PersonPageQuery.parse(1, 20, "  ", " ")
            q.sorts.shouldBeEmpty()
            q.filters.shouldBeEmpty()
        }

        test("sort 单字段缺方向回落 asc，空字段拒绝") {
            val bare = PersonPageQuery.parse(1, 20, "name", null)
            bare.sorts shouldBe listOf("name" to true)
            assertRejected("不可排序字段：") {
                PersonPageQuery.parse(1, 20, ",asc", null)
            }
        }

        test("filter 空字段与缺值段拒绝") {
            assertRejected("不可过滤字段：") {
                PersonPageQuery.parse(1, 20, null, ":eq:v")
            }
            assertRejected("过滤值缺失：status") {
                PersonPageQuery.parse(1, 20, null, "status:eq")
            }
            // 裸字段（无冒号单段——op/value 双缺）同走缺值拒绝臂
            assertRejected("过滤值缺失：status") {
                PersonPageQuery.parse(1, 20, null, "status")
            }
        }
    })
