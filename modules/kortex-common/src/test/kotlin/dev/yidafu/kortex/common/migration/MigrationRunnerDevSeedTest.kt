package dev.yidafu.kortex.common.migration

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * dev 种子门控判定单测（W4 门控——V900+ 号段文件名约定 dev_seed_ 描述段；门控关 = 整体跳过不记历史表，
 * 真库应用面由 kortex-app DevSeedBootIT/ScaffoldBootIT 双面互补实证）。
 */
class MigrationRunnerDevSeedTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("dev_seed_ 描述段判定——种子脚本命中与普通迁移不误伤") {
            isDevSeedScript("V900__dev_seed_workforce_demo.sql") shouldBe true
            isDevSeedScript("V901__dev_seed_demo_forms.sql") shouldBe true
            isDevSeedScript("V7__workforce.sql") shouldBe false
            isDevSeedScript("V201__uwoc_grid.sql") shouldBe false
        }

        test("无版本段文件——描述段取空串保底不命中") {
            isDevSeedScript("no-version-segment.sql") shouldBe false
        }
    })
