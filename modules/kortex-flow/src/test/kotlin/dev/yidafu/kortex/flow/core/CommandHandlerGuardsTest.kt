package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.command.CommandContext
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.handlers.requireInst
import dev.yidafu.kortex.flow.core.kernel.command.handlers.requireTask
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 内核命令 handler 的行装载守卫（CommandHandler.kt）——直接测生产 internal 函数。
 *
 * 旧实现经 `src/test` 下自建的 MsgProbe / ProbeBridge 转发层调用，且把期望值从同一个 fake
 * 里取回（`tasks.keys.single()`），属于「测自己造的桥」；探针 object 与 MicroProbeTest 已删除。
 * 现在四个用例分别钉住 requireTask / requireInst 的命中臂与缺失臂，并校验错误码与消息内容。
 */
class CommandHandlerGuardsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun ctxOf(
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

        test("requireTask 行缺失抛内核防御码 50001 且消息带 taskId") {
            val h = Harness(linearIr())
            h.start()
            val e =
                shouldThrow<KortexException> {
                    requireTask(ctxOf(h, FlowCommand.Claim(9999, "alice", null)), 9999)
                }
            e.errorCode.code shouldBe 50001
            (e.message?.contains("任务行缺失") == true) shouldBe true
            (e.message?.contains("9999") == true) shouldBe true
        }

        test("requireTask 命中返回聚合内对应任务行") {
            val h = Harness(linearIr())
            h.start()
            val task = h.store.singleTask("BK-1")
            val row = requireTask(ctxOf(h, FlowCommand.Claim(task.id, "alice", null)), task.id)
            row.id shouldBe task.id
            // 原 :54-55 拿替身行的同名字段比替身行（loadInstance 是 copy 恒等映射，Field-by-Field 必等）
            // = 恒等自证。改钉生产创行时写入的值：nodeKey = 挂接活动实例的活动键、businessKey = 实例标识单源
            // （ExecutionAggregate.kt:155-156），linearIr 停靠节点键 t1、h.start() 缺省业务键 BK-1。
            row.nodeKey shouldBe "t1"
            row.businessKey shouldBe "BK-1"
        }

        test("requireInst 行缺失抛内核防御码 50001 且消息带 instId") {
            val h = Harness(linearIr())
            h.start()
            val e =
                shouldThrow<KortexException> {
                    requireInst(ctxOf(h, FlowCommand.Claim(9999, "alice", null)), 9999)
                }
            e.errorCode.code shouldBe 50001
            (e.message?.contains("活动实例行缺失") == true) shouldBe true
            (e.message?.contains("9999") == true) shouldBe true
        }

        test("requireInst 命中返回聚合内对应活动实例") {
            val h = Harness(linearIr())
            h.start()
            val instId =
                h.store
                    .instance("BK-1")
                    .activityInsts.keys
                    .first()
            val row = requireInst(ctxOf(h, FlowCommand.Claim(1, "alice", null)), instId)
            row.id shouldBe instId
            // 活动键 / 实例标识取生产创行单源：newActivityInst(exec, node.key, now) 的 activityId = 停靠节点键
            // （NodeBehaviors.kt:127 → ExecutionAggregate.kt:135），instanceId = 执行行实例标识（ExecutionAggregate.kt:133）。
            row.activityId shouldBe "t1"
            row.instanceId shouldBe "BK-1"
        }
    })
