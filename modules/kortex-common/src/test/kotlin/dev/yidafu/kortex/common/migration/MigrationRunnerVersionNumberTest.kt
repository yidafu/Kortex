package dev.yidafu.kortex.common.migration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/*
 * 版本号提取纯函数单测（数值序排序键——2026-11-13 C2 批字典序缺陷修复的排序键面锚；
 * 执行序行为锚 = MigrationRunnerOrderIT 真库回归）。
 */
class MigrationRunnerVersionNumberTest {
    @Test
    fun `双位数版本号解析——数值序排序键正确`() {
        assertEquals(1, versionNumberOf("V1__a.sql"))
        assertEquals(2, versionNumberOf("V2__b.sql"))
        assertEquals(10, versionNumberOf("V10__c.sql"))
        assertEquals(15, versionNumberOf("V15__d.sql"))
    }

    @Test
    fun `无版本段文件——LongMAX_VALUE 保底殿后按文件名字典序`() {
        assertTrue(versionNumberOf("no-version-segment.sql") > versionNumberOf("V99__late.sql"))
        assertEquals(Long.MAX_VALUE, versionNumberOf("no-version-segment.sql"))
    }
}
