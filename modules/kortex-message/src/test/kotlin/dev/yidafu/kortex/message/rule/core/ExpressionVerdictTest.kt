package dev.yidafu.kortex.message.rule.core

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue

/*
 * 条件求值结果判别单测（fail-closed 语义——null/异常形态缺省不匹配）。
 */
class ExpressionVerdictTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("Boolean 直读") {
            ExpressionVerdict.normalize(true).shouldBeTrue()
            ExpressionVerdict.normalize(false).shouldBeFalse()
        }

        test("数字非零判真") {
            ExpressionVerdict.normalize(1.0).shouldBeTrue()
            ExpressionVerdict.normalize(-2.5).shouldBeTrue()
            ExpressionVerdict.normalize(0.0).shouldBeFalse()
        }

        test("字符串宽容 true 与 1") {
            ExpressionVerdict.normalize("true").shouldBeTrue()
            ExpressionVerdict.normalize("TRUE").shouldBeTrue()
            ExpressionVerdict.normalize("1").shouldBeTrue()
            ExpressionVerdict.normalize("false").shouldBeFalse()
            ExpressionVerdict.normalize("yes").shouldBeFalse()
            ExpressionVerdict.normalize("").shouldBeFalse()
        }

        test("null 与未知形态缺省不匹配（fail-closed 缺省臂）") {
            ExpressionVerdict.normalize(null).shouldBeFalse()
            ExpressionVerdict.normalize(listOf("a")).shouldBeFalse()
            ExpressionVerdict.normalize(Unit).shouldBeFalse()
        }
    })
