package dev.yidafu.kortex.message.outbox.core

import kotlin.test.Test
import kotlin.test.assertEquals

/*
 * 退避纯函数与常量族单测（§5.1 N1 ④ 的序列断言底稿：60/120/240/480/960/封顶 1800）。
 */
class OutboxModelsTest {
    @Test
    fun `退避序列 60s 起步指数翻倍封顶 30min`() {
        assertEquals(60L, OutboxModels.backoffSeconds(0))
        assertEquals(120L, OutboxModels.backoffSeconds(1))
        assertEquals(240L, OutboxModels.backoffSeconds(2))
        assertEquals(480L, OutboxModels.backoffSeconds(3))
        assertEquals(960L, OutboxModels.backoffSeconds(4))
        // 60 shl 5 = 1920 → 封顶 1800；n 继续放大恒 1800
        assertEquals(1800L, OutboxModels.backoffSeconds(5))
        assertEquals(1800L, OutboxModels.backoffSeconds(6))
        assertEquals(1800L, OutboxModels.backoffSeconds(7))
        assertEquals(1800L, OutboxModels.backoffSeconds(100))
    }

    @Test
    fun `零计数起步基期 60s`() {
        assertEquals(60L, OutboxModels.backoffSeconds(0))
    }

    @Test
    fun `批常量对齐设计口径`() {
        assertEquals(100, OutboxModels.MATCH_BATCH)
        assertEquals(8, OutboxModels.MATCH_RETRY_MAX)
    }
}
