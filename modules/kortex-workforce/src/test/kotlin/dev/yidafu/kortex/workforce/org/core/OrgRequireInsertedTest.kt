package dev.yidafu.kortex.workforce.org.core

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 行为域：人员组织 requireInserted 提取算子双臂（行在库直返 / 缺行 error 显式可辨）。
 * 原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。
 */
class OrgRequireInsertedTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("requireInserted 双臂（行在库直返·缺行 error 显式可辨）") {
            requireInserted("row", 1L) shouldBe "row"
            val ex = shouldThrow<IllegalStateException> { requireInserted<String>(null, 2L) }
            ex.message shouldBe "inserted org missing: 2"
        }
    })
