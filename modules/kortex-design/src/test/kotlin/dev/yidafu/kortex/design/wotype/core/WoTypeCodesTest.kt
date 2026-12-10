package dev.yidafu.kortex.design.wotype.core

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/** AABBCC 三级路径码规则（行为对齐原仓 WoTypeCodeRulesTest） */

class WoTypeCodesTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("层级判定") {
            WoTypeCodes.levelOf("010000") shouldBe 1
            WoTypeCodes.levelOf("010200") shouldBe 2
            WoTypeCodes.levelOf("010203") shouldBe 3
            WoTypeCodes.levelOf("010003").shouldBeNull()
            WoTypeCodes.levelOf("000000").shouldBeNull()
            WoTypeCodes.levelOf("01").shouldBeNull()
        }
        test("父码前缀派生") {
            WoTypeCodes.parentOf("010000") shouldBe ""
            WoTypeCodes.parentOf("010200") shouldBe "010000"
            WoTypeCodes.parentOf("010203") shouldBe "010200"
            WoTypeCodes.parentOf("非法码") shouldBe ""
        }
        test("六位数字形态") {
            WoTypeCodes.isDigits6("010203") shouldBe true
            WoTypeCodes.isDigits6("01020") shouldBe false
            WoTypeCodes.isDigits6("01020a") shouldBe false
        }
    })
