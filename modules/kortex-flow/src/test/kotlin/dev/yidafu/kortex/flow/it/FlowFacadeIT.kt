package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.approvalAll
import dev.yidafu.kortex.flow.core.boundaryIr
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.DefinitionListQuery
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionQueryService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.facade.FlowFacade
import dev.yidafu.kortex.flow.core.facade.FlowFacadeService
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.miIr
import dev.yidafu.kortex.flow.core.scheduler.FlowDeadJobService
import dev.yidafu.kortex.flow.core.task.CompletionOutcome
import dev.yidafu.kortex.flow.core.task.FlowInstanceQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.InstanceOperationCommand
import dev.yidafu.kortex.flow.core.task.InstanceOperationKind
import dev.yidafu.kortex.flow.core.task.RejectMode
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.core.task.TaskListQuery
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/*
 * 流程域单一门面（FlowFacade）真库 IT。
 *
 * 门面本身是纯组合（零状态 / 零事务 / 零仓库），所以这里不重复逐服务的命令语义——那由任务面、
 * 发布面、死信面的既有 IT 钉住。本档要证的三件事：
 *   1. 每个用例都能只经门面走通真库（接口不是服务的别名，调用方不需要第二个入口）；
 *   2. 门面负责的用例语义真的成立：动作后回读（发起 / 运维 / 死信 / 状态变更）、加签首元素的
 *      载荷缺项分码、强终同一次返回实例视图；
 *   3. 定义资产域与运行面的组合顺序（先建定义再发布，再发起实例）在真库上闭合。
 */

/** 定义面用例语料（V1/DI 齐备：发起节点 + 审批节点各绑同一表单，网关双出口） */
private fun facadeBpmnOf(defKey: String): String =
    """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  id="Defs_facade_it" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="$defKey" isExecutable="true">
    <bpmn:startEvent id="start">
      <bpmn:extensionElements><kortex:formBinding formKey="seed-approval-sheet" versionPolicy="FOLLOW_LATEST" blocks="apply-info,approval-opinion"/></bpmn:extensionElements>
      <bpmn:outgoing>f1</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="approve" name="审批">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="seed-approval-sheet" versionPolicy="FOLLOW_LATEST" blocks="apply-info,approval-opinion" editableBlocks="approval-opinion"/>
        <kortex:assignee fixedUsers="alice"/>
      </bpmn:extensionElements>
      <bpmn:incoming>f1</bpmn:incoming><bpmn:outgoing>f2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:exclusiveGateway id="gw" default="f4">
      <bpmn:incoming>f2</bpmn:incoming><bpmn:outgoing>f3</bpmn:outgoing><bpmn:outgoing>f4</bpmn:outgoing>
    </bpmn:exclusiveGateway>
    <bpmn:endEvent id="end_approved"><bpmn:incoming>f3</bpmn:incoming></bpmn:endEvent>
    <bpmn:endEvent id="end_rejected"><bpmn:incoming>f4</bpmn:incoming></bpmn:endEvent>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="approve"/>
    <bpmn:sequenceFlow id="f2" sourceRef="approve" targetRef="gw"/>
    <bpmn:sequenceFlow id="f3" sourceRef="gw" targetRef="end_approved">
      <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression">${'$'}{task.votes[0] == 'APPROVE'}</bpmn:conditionExpression>
    </bpmn:sequenceFlow>
    <bpmn:sequenceFlow id="f4" sourceRef="gw" targetRef="end_rejected"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="D1"><bpmndi:BPMNPlane id="P1" bpmnElement="$defKey">
    <bpmndi:BPMNShape id="S_start" bpmnElement="start"><dc:Bounds x="0" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_approve" bpmnElement="approve"><dc:Bounds x="100" y="0" width="100" height="80"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_gw" bpmnElement="gw"><dc:Bounds x="260" y="10" width="50" height="50"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_ea" bpmnElement="end_approved"><dc:Bounds x="380" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_er" bpmnElement="end_rejected"><dc:Bounds x="380" y="90" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="E1" bpmnElement="f1"><di:waypoint x="36" y="18"/><di:waypoint x="100" y="18"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E2" bpmnElement="f2"><di:waypoint x="200" y="40"/><di:waypoint x="260" y="35"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E3" bpmnElement="f3"><di:waypoint x="310" y="35"/><di:waypoint x="380" y="18"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E4" bpmnElement="f4"><di:waypoint x="310" y="60"/><di:waypoint x="380" y="108"/></bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>"""

class FlowFacadeIT :
    FunSpec({
        val store = PgHarness.boot()
        val defRepo = ProcessDefinitionRepository()

        /** 表单目录（发布校验 V2 + 实例视图的结构读面共用同一替身） */
        val directory =
            FakeDirectory().apply {
                register(
                    "seed-approval-sheet",
                    FakeDirectory.FormEntry(
                        version = 1,
                        blocks = listOf("apply-info", "approval-opinion"),
                        fieldsByBlock =
                            mapOf(
                                "apply-info" to listOf("apply-title", "apply-reason"),
                                "approval-opinion" to listOf("approval-opinion"),
                            ),
                        tableVersions = mapOf("t_apply" to 3),
                    ),
                )
            }

        /**
         * 门面装配（同一用例可只拿门面）：定义服务与任务面服务共享同一真库 store / 仓，
         * dispatcher 按 IR + defKey 建（FakeDefinitions 只替代定义快照读取，其余全真身）。
         */
        class Wired(
            val harness: PgHarness,
            val facade: FlowFacade,
        )

        fun wired(
            ir: ProcessIr = approvalChainIr(),
            defKey: String = "proc-approval",
        ): Wired {
            val harness = PgHarness(ir, defKey = defKey, store = store, operationsAccess = AdminOpsAccess)
            val facade =
                FlowFacadeService(
                    definitions =
                        FlowDefinitionService(
                            defRepo,
                            BpmnCompiler,
                            directory,
                            PublishBindingValidator(directory),
                            FIXED_CLOCK,
                            ExposedTx,
                        ),
                    definitionQuery = FlowDefinitionQueryService(defRepo, ExposedTx),
                    drafts = ProcessDraftService(defRepo, BpmnCompiler, ExposedTx),
                    tasks = FlowTaskService(harness.dispatcher, FlowTaskQueryRepository(), store, ExposedTx, AdminOpsAccess),
                    taskQuery = FlowTaskQueryService(FlowTaskQueryRepository(), store, ExposedTx),
                    instances = FlowInstanceQueryService(store, defRepo, ExposedTx),
                    deadJobs = FlowDeadJobService(harness.dispatcher, FlowJobOpsRepository(FlowPgInfra.dataSource), ExposedTx),
                )
            return Wired(harness, facade)
        }

        beforeTest {
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        test("定义面用例全链——创建 / 校验 / 发布 / 读面 / 草稿 / 挂起启用只经门面") {
            val flow = wired().facade

            val created = flow.createDefinition("facade-def", "门面定义", null, "CUSTOM", "sys:it")
            created.defKey shouldBe "facade-def"
            created.latestVersion.shouldBeNull()

            val xml = facadeBpmnOf("facade-def")
            flow.validateDefinition("facade-def", xml).none { it.level == CompileIssueLevel.ERROR } shouldBe true

            val published = flow.publishDefinition("facade-def", xml, "sys:it")
            published.version shouldBe 1
            published.irHash.shouldNotBeNull()

            flow.definition("facade-def").latestVersion shouldBe 1
            flow.definitionPage(DefinitionListQuery()).rows.map { it.defKey } shouldBe listOf("facade-def")
            flow
                .definitionVersions("facade-def", 1, 20)
                .rows
                .single()
                .version shouldBe 1
            flow.definitionVersion("facade-def", 1).irHash shouldBe published.irHash

            flow.saveDraft("facade-def", xml, 0, "sys:it") shouldBe 1

            val suspended = flow.suspendDefinition("facade-def", "sys:it")
            suspended.status shouldBe "SUSPENDED"
            // 回读的是动作后的当前态，不是请求值冒充
            flow.definition("facade-def").status shouldBe "SUSPENDED"
            flow.activateDefinition("facade-def", "sys:it").status shouldBe "PUBLISHED"
        }

        test("运行面用例全链——发起 / 待办 / 签收 / 转派 / 加签守卫 / 办理 / 已办 / 实例 / 轨迹") {
            val flow = wired().facade

            val started = flow.startInstance("BK-FACADE", "proc-approval", "alice", null)
            started.state shouldBe "RUNNING"
            started.businessKey shouldBe "BK-FACADE"
            flow.instance("BK-FACADE").instanceId shouldBe started.instanceId

            flow.todoTasks("alice", "ALL", TaskListQuery()).rows.size shouldBe 1
            val task = inTx { store.loadInstance("BK-FACADE") }!!.tasks.single()

            flow.claimTask(task.id, "alice", null).state shouldBe "CLAIMED"
            flow.transferTask(task.id, "alice", "bob", null).assignee shouldBe "bob"

            // 加签载荷：空集合在门面/派发前分码 400；非 MI 任务由内核守卫拒 40950
            val emptyTargets =
                shouldThrow<KortexException> {
                    flow.addSignTask(task.id, "bob", emptyList(), null)
                }
            emptyTargets.errorCode shouldBe ErrorCodes.BAD_REQUEST
            emptyTargets.message shouldBe "加签目标处理人必填（assignees 空）"
            shouldThrow<KortexException> {
                flow.addSignTask(task.id, "bob", listOf("carol"), null)
            }.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED

            val completion = flow.completeTask(TaskActionCommand(taskId = task.id, actor = "bob", vote = "APPROVE"))
            completion.outcome.shouldBeInstanceOf<CompletionOutcome.Completed>()
            completion.instance.state shouldBe "RUNNING"

            flow.doneTasks("bob", TaskListQuery()).rows.isNotEmpty() shouldBe true
            // 网关出口的下一个用户任务由分配端口给缺省处理人 alice——已办在 bob 名下，新待办回到 alice
            flow.todoTasks("alice", "ALL", TaskListQuery()).rows.isNotEmpty() shouldBe true
            flow.timeline("BK-FACADE", null, 1, 20).rows.isNotEmpty() shouldBe true
        }

        test("加签正臂——MI 任务经门面加签并回读被加签任务本身") {
            val flow = wired(miIr(approvalAll()), "proc-misign").facade
            flow.startInstance("BK-MISIGN", "proc-misign", "alice", null)
            val task = inTx { store.loadInstance("BK-MISIGN") }!!.tasks.single()

            val view = flow.addSignTask(task.id, "alice", listOf("carol"), null)

            view.taskId shouldBe task.id
            val after = inTx { store.loadInstance("BK-MISIGN") }!!
            after.tasks.size shouldBe 2
            after.tasks.count { "carol" in it.candidateUsers } shouldBe 1
        }

        test("办理强终变体——结论与实例视图同一次返回") {
            val flow = wired().facade
            flow.startInstance("BK-TERM", "proc-approval", "alice", null)
            val task = inTx { store.loadInstance("BK-TERM") }!!.tasks.single()

            val completion =
                flow.completeTask(
                    TaskActionCommand(
                        taskId = task.id,
                        actor = "admin",
                        vote = "REJECT",
                        comment = "违规单关停",
                        rejectMode = RejectMode.TERMINATE,
                    ),
                )

            completion.outcome.shouldBeInstanceOf<CompletionOutcome.Terminated>()
            completion.outcome.businessKey shouldBe "BK-TERM"
            completion.instance.state shouldBe "TERMINATED"
        }

        test("实例运维用例族——挂起 / 恢复 / 跳步 / 强终 / 撤回都返回动作后实例视图") {
            val flow = wired().facade
            flow.startInstance("BK-OPS", "proc-approval", "alice", null)

            flow
                .operateInstance(
                    InstanceOperationCommand("BK-OPS", InstanceOperationKind.SUSPEND, "admin", reason = "上游停摆暂缓"),
                ).state shouldBe
                "SUSPENDED"
            flow
                .operateInstance(
                    InstanceOperationCommand("BK-OPS", InstanceOperationKind.RESUME, "admin", reason = "上游恢复续办"),
                ).state shouldBe
                "RUNNING"
            flow
                .operateInstance(
                    InstanceOperationCommand("BK-OPS", InstanceOperationKind.SKIP, "admin", target = "tA", reason = "人工跳过审批"),
                ).state shouldBe "RUNNING"
            flow
                .operateInstance(
                    InstanceOperationCommand("BK-OPS", InstanceOperationKind.FORCE_TERMINATE, "admin", reason = "工单撤销"),
                ).state shouldBe
                "TERMINATED"

            flow.startInstance("BK-RECALL", "proc-approval", "alice", null)
            flow
                .operateInstance(
                    InstanceOperationCommand("BK-RECALL", InstanceOperationKind.RECALL, "alice", reason = "发起人撤回"),
                ).state shouldBe
                "TERMINATED"
        }

        test("死信运维用例——重放与丢弃都经门面回读真库作业态") {
            val wired = wired(boundaryIr(), "proc-boundary")
            val flow = wired.facade

            wired.harness.start("BK-DEAD-REPLAY")
            rawUpdate(
                "UPDATE kx_flow_job SET state = 'DEAD', retry_count = 3, lock_owner = 'stale-owner', " +
                    "due_at = due_at - interval '1 hour', rev = rev + 1 " +
                    "WHERE business_key = 'BK-DEAD-REPLAY' AND job_type = 'TIMER'",
            ) shouldBe 1
            val replayId = jobIdOf("BK-DEAD-REPLAY")
            val replayed = flow.replayDeadJob(replayId, "ops-admin", null)
            replayed.state shouldBe "READY"
            replayed.businessKey shouldBe "BK-DEAD-REPLAY"
            replayed.retryCount shouldBe 3

            wired.harness.start("BK-DEAD-DISCARD")
            rawUpdate(
                "UPDATE kx_flow_job SET state = 'DEAD', lock_owner = 'stale-owner', rev = rev + 1 " +
                    "WHERE business_key = 'BK-DEAD-DISCARD' AND job_type = 'TIMER'",
            ) shouldBe 1
            val discarded = flow.discardDeadJob(jobIdOf("BK-DEAD-DISCARD"), "ops-admin", null)
            discarded.state shouldBe "DONE"
        }

        test("门面读面边界——不存在的实例 / 定义 / 版本分码由门面背后单源给出") {
            val flow = wired().facade

            shouldThrow<KortexException> { flow.instance("BK-GHOST") }.errorCode shouldBe FlowErrorCodes.INSTANCE_NOT_FOUND
            shouldThrow<KortexException> { flow.definition("ghost-def") }.errorCode shouldBe FlowErrorCodes.DEF_NOT_FOUND
            shouldThrow<KortexException> { flow.definitionVersions("ghost-def", 1, 20) }.errorCode shouldBe FlowErrorCodes.DEF_NOT_FOUND
            shouldThrow<KortexException> { flow.definitionVersion("ghost-def", 1) }.errorCode shouldBe FlowErrorCodes.DEF_NOT_FOUND
        }
    })

/** 作业主键反查（死信种子行——按业务号 + 作业型唯一定位） */
private fun jobIdOf(businessKey: String): Long =
    FlowPgInfra.dataSource.connection.use { conn ->
        conn
            .prepareStatement("SELECT id FROM kx_flow_job WHERE business_key = ? AND job_type = 'TIMER'")
            .use { ps ->
                ps.setString(1, businessKey)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getLong(1)
                }
            }
    }
