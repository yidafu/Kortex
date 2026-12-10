package dev.yidafu.kortex.design.dict.core

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * 字典父链算子单测（悬空码缺省止链防御位——直驱双臂；IT 承载业务面）。
 */
class DictChainWalkTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val chain =
            mapOf(
                "c" to "b",
                "b" to "a",
                "a" to "",
            )

        test("父链深算与悬空止链") {
            DictAdminService.parentChainDepth(chain, "c") shouldBe 3
            DictAdminService.parentChainDepth(chain, "") shouldBe 0
            DictAdminService.parentChainDepth(chain, "dangling") shouldBe 1 // 悬空码缺省空串止链
        }

        test("父链包含判定与悬空止链") {
            DictAdminService.parentChainContains(chain, "c", "a") shouldBe true
            DictAdminService.parentChainContains(chain, "b", "b") shouldBe true
            DictAdminService.parentChainContains(chain, "c", "x") shouldBe false
            DictAdminService.parentChainContains(chain, "dangling", "a") shouldBe false // 悬空码止链不误报
        }
    })
