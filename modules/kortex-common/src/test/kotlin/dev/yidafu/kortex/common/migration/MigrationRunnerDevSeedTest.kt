package dev.yidafu.kortex.common.migration

import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/*
 * dev 种子门控判定单测（W4 门控——V13 文件名约定 dev_seed_ 描述段；门控关 = 整体跳过不记历史表，
 * 真库应用面由 kortex-app DevSeedBootIT/ScaffoldBootIT 双面互补实证）。
 */
class MigrationRunnerDevSeedTest {
    @Test
    fun `dev_seed_ 描述段判定——种子脚本命中与普通迁移不误伤`() {
        assertTrue(isDevSeedScript("V13__dev_seed_workforce_demo.sql"))
        assertFalse(isDevSeedScript("V12__workforce_role_proxy.sql"))
        assertFalse(isDevSeedScript("V10__workforce_core.sql"))
    }

    @Test
    fun `无版本段文件——描述段取空串保底不命中`() {
        assertFalse(isDevSeedScript("no-version-segment.sql"))
    }
}
