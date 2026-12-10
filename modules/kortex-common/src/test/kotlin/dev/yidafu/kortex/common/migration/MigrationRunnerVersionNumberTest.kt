package dev.yidafu.kortex.common.migration

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * 版本号提取纯函数单测（数值序排序键——2026-11-13 C2 批字典序缺陷修复的排序键面锚；
 * 执行序行为锚 = MigrationRunnerOrderIT 真库回归）。
 */
class MigrationRunnerVersionNumberTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("双位数版本号解析——数值序排序键正确") {
            versionNumberOf("V1__a.sql") shouldBe 1
            versionNumberOf("V2__b.sql") shouldBe 2
            versionNumberOf("V10__c.sql") shouldBe 10
            versionNumberOf("V15__d.sql") shouldBe 15
        }

        test("无版本段文件——LongMAX_VALUE 保底殿后按文件名字典序") {
            (versionNumberOf("no-version-segment.sql") > versionNumberOf("V99__late.sql")) shouldBe true
            versionNumberOf("no-version-segment.sql") shouldBe Long.MAX_VALUE
        }
    })
