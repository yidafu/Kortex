package dev.yidafu.kortex.flow.core.facade

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.Harness
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionQueryService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.scheduler.FlowDeadJobService
import dev.yidafu.kortex.flow.core.task.FlowInstanceQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.RejectMode
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.core.twoTaskIr
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.it.FakeDirectory
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.datasource.DriverManagerDataSource

/*
 * 门面自持语义的内存单测（命令链由内核单测面钉，门面只钉「它自己决定的事」）：
 * 一、加签目标取 assignees 首元素，空集合在门面内分码 400——不构造命令、不碰仓；
 * 二、强终变体的授权判定与意见必填都发生在派发与回读之前（越权者不该知道缺哪个字段）。
 *
 * 全链路真库行为由 FlowFacadeIT 承载；本档刻意不碰库（仓与 DataSource 只是构造占位，路径不触达）。
 */
class FlowFacadeTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val harness = Harness(twoTaskIr())

        /** 门面装配（无库路径：定义/任务/实例服务只构造；作业仓的 DataSource 是永不连接的占位） */
        fun facade(access: FlowOperationsAccess): FlowFacade {
            val repo = ProcessDefinitionRepository()
            val directory = FakeDirectory()
            return FlowFacadeService(
                definitions =
                    FlowDefinitionService(
                        repo,
                        BpmnCompiler,
                        directory,
                        PublishBindingValidator(directory),
                        FIXED_CLOCK,
                        harness.deps.tx,
                    ),
                definitionQuery = FlowDefinitionQueryService(repo, harness.deps.tx),
                drafts = ProcessDraftService(repo, BpmnCompiler, harness.deps.tx),
                tasks = FlowTaskService(harness.dispatcher, FlowTaskQueryRepository(), harness.store, harness.deps.tx, access),
                taskQuery = FlowTaskQueryService(FlowTaskQueryRepository(), harness.store, harness.deps.tx),
                instances = FlowInstanceQueryService(harness.store, repo, harness.deps.tx),
                deadJobs = FlowDeadJobService(harness.dispatcher, FlowJobOpsRepository(DriverManagerDataSource()), harness.deps.tx),
            )
        }

        val admin = FlowOperationsAccess { true }
        val outsider = FlowOperationsAccess { false }

        test("加签空集合在门面内分码 400——不构造命令、不碰仓") {
            val e =
                shouldThrow<KortexException> {
                    facade(admin).addSignTask(taskId = 1L, actor = "alice", assignees = emptyList(), idemKey = null)
                }

            e.errorCode shouldBe ErrorCodes.BAD_REQUEST
            e.message shouldBe "加签目标处理人必填（assignees 空）"
        }

        test("强终变体：非管理员在派发与回读之前被挡（40965/IDENTITY）") {
            val e =
                shouldThrow<KortexException> {
                    facade(outsider).completeTask(
                        TaskActionCommand(
                            taskId = 999L,
                            actor = "eve",
                            vote = "REJECT",
                            comment = "关停",
                            rejectMode = RejectMode.TERMINATE,
                        ),
                    )
                }

            e.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            e.issues?.single()?.message shouldBe "IDENTITY"
        }

        test("强终变体：管理员缺驳回意见 = 400，同样在回转读之前") {
            val e =
                shouldThrow<KortexException> {
                    facade(admin).completeTask(
                        TaskActionCommand(
                            taskId = 999L,
                            actor = "admin",
                            vote = "REJECT",
                            rejectMode = RejectMode.TERMINATE,
                        ),
                    )
                }

            e.errorCode shouldBe ErrorCodes.BAD_REQUEST
            e.message shouldBe "驳回意见必填（8.2 强制项）"
        }
    })
