package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.requireInst
import dev.yidafu.kortex.flow.core.kernel.command.handlers.requireTask
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * 内核命令 handler 的行装载守卫（CommandHandler.kt）——直接测生产 internal 函数。
 *
 * 旧实现经 `src/test` 下自建的 MsgProbe / ProbeBridge 转发层调用，且把期望值从同一个 fake
 * 里取回（`tasks.keys.single()`），属于「测自己造的桥」；探针 object 与 MicroProbeTest 已删除。
 * 现在四个用例分别钉住 requireTask / requireInst 的命中臂与缺失臂，并校验错误码与消息内容。
 */
class CommandHandlerGuardsTest {
    private fun ctxOf(
        h: Harness,
        command: FlowCommand,
    ): CommandContext =
        CommandContext(
            command,
            h.ir,
            1,
            ExecutionAggregate(h.store.loadInstance("BK-1"), TestRowIds()),
            h.deps,
        )

    @Test
    fun `requireTask 行缺失抛内核防御码 50001 且消息带 taskId`() {
        val h = Harness(linearIr())
        h.start()
        val e =
            assertFailsWith<KortexException> {
                requireTask(ctxOf(h, FlowCommand.Claim(9999, "alice", null)), 9999)
            }
        assertEquals(50001, e.errorCode.code)
        assertTrue(e.message?.contains("任务行缺失") == true, "消息应指向任务行缺失")
        assertTrue(e.message?.contains("9999") == true, "消息应带缺失的 taskId")
    }

    @Test
    fun `requireTask 命中返回聚合内对应任务行`() {
        val h = Harness(linearIr())
        h.start()
        val task = h.store.singleTask("BK-1")
        val row = requireTask(ctxOf(h, FlowCommand.Claim(task.id, "alice", null)), task.id)
        assertEquals(task.id, row.id)
        assertEquals(task.nodeKey, row.nodeKey)
        assertEquals(task.businessKey, row.businessKey)
    }

    @Test
    fun `requireInst 行缺失抛内核防御码 50001 且消息带 instId`() {
        val h = Harness(linearIr())
        h.start()
        val e =
            assertFailsWith<KortexException> {
                requireInst(ctxOf(h, FlowCommand.Claim(9999, "alice", null)), 9999)
            }
        assertEquals(50001, e.errorCode.code)
        assertTrue(e.message?.contains("活动实例行缺失") == true, "消息应指向活动实例行缺失")
        assertTrue(e.message?.contains("9999") == true, "消息应带缺失的 instId")
    }

    @Test
    fun `requireInst 命中返回聚合内对应活动实例`() {
        val h = Harness(linearIr())
        h.start()
        val instId =
            h.store
                .instance("BK-1")
                .activityInsts.keys
                .first()
        val row = requireInst(ctxOf(h, FlowCommand.Claim(1, "alice", null)), instId)
        assertEquals(instId, row.id)
        assertEquals("BK-1", row.instanceId)
    }
}
