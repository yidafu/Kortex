package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime

/*
 * F1 发布管线真库 IT（校验管线 + 三元快照——编译器本地族 + 发布管线 V2 跨域族 +
 * 快照 INSERT-only 三元锁定 + 定义态守卫）：编译失败 42271/42304 不落任何行；
 * formVersion 发布回填（FOLLOW_LATEST 钉最新已发布 form_version）。
 */
class FlowPublishIT :
    FunSpec({
        val repo = ProcessDefinitionRepository()
        val taskRepo = FlowTaskQueryRepository()

        val directory =
            FakeDirectory().apply {
                register(
                    "seed-approval-sheet",
                    FakeDirectory.FormEntry(
                        version = 1,
                        blocks = listOf("apply-info", "approval-opinion"),
                        fieldsByBlock = mapOf("apply-info" to listOf("apply-title"), "approval-opinion" to listOf("approval-opinion")),
                        tableVersions = mapOf("t_apply" to 3),
                    ),
                )
            }

        val service =
            FlowDefinitionService(
                repo,
                BpmnCompiler,
                directory,
                PublishBindingValidator(directory),
                FIXED_CLOCK,
                ExposedTx,
            )

        beforeTest {
            PgHarness.boot() // 容器 + V9 流程迁移段先决（类字母序先跑时 truncate 前必须建表）
            truncateFlowTables()
        }

        afterTest {
            truncateFlowTables()
        }

        // ------------------------------------------------------------ BPMN 构造（V1/DI 齐备形态）

        fun bpmnOf(
            formKey: String = "seed-approval-sheet",
            blocks: String = "apply-info,approval-opinion",
            startBinding: Boolean = true,
            withDi: Boolean = true,
            defKey: String = "std-it",
        ): String {
            val startBindingXml =
                if (startBinding) {
                    """<bpmn:extensionElements><kortex:formBinding formKey="$formKey" versionPolicy="FOLLOW_LATEST" blocks="$blocks"/></bpmn:extensionElements>"""
                } else {
                    ""
                }
            val di =
                if (withDi) {
                    """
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
                    </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>"""
                } else {
                    ""
                }
            return """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  id="Defs_std_it" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="$defKey" isExecutable="true">
    <bpmn:startEvent id="start">$startBindingXml<bpmn:outgoing>f1</bpmn:outgoing></bpmn:startEvent>
    <bpmn:userTask id="approve" name="审批">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="$formKey" versionPolicy="FOLLOW_LATEST" blocks="$blocks" editableBlocks="approval-opinion"/>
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
  $di
</bpmn:definitions>"""
        }

        test("发布成功——版本行与三元快照落库且 formVersion 发布回填") {
            service.createDefinition("std-approval", "标准审批", actor = "sys:it")
            val result =
                service.publish(
                    "std-approval",
                    bpmnOf(blocks = "apply-info,approval-opinion", defKey = "std-approval"),
                    BpmnCompiler.COMPILER_VERSION,
                    "sys:it",
                )
            result.version shouldBe 1
            result.irHash.shouldNotBeNull()
            val def = inTx { repo.findDef("std-approval") }.shouldNotBeNull()
            def.status shouldBe "PUBLISHED"
            val versionRow = inTx { repo.latestPublishedVersion("std-approval") }.shouldNotBeNull()
            versionRow.version shouldBe 1
            versionRow.ir.nodes
                .first { it.key == "approve" }
                .formBinding
                ?.formVersion shouldBe 1
            versionRow.ir.nodes
                .first { it.key == "start" }
                .formBinding
                ?.formVersion shouldBe 1
            countOf("kx_process_publish_snapshot", "process_def_key", "std-approval") shouldBe 1
            // 快照三元：snapshot_json 携节点绑定（R6 formVersion + 表结构版本集）
            countOf("kx_process_publish_snapshot", "ir_hash", result.irHash) shouldBe 1
        }

        test("发布档编译校验只读——成功与 PARSE 失败都不落行") {
            service.createDefinition("vc-def", "x", actor = "sys:it")
            val ok = inTx { service.validateCompile("vc-def", bpmnOf(defKey = "vc-def")) }
            withClue(ok.toString()) { ok.none { it.severity == "ERROR" } shouldBe true }
            countOf("kx_process_version", "process_def_key", "vc-def") shouldBe 0
            val parseFailed =
                inTx {
                    service.validateCompile(
                        "vc-def",
                        """<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"/>""",
                    )
                }
            withClue(parseFailed.toString()) { parseFailed.any { it.checkId.startsWith("PARSE") } shouldBe true }
            countOf("kx_process_publish_snapshot", "process_def_key", "vc-def") shouldBe 0
        }

        test("草稿原文列不回落已发布版本，定义缺席为空") {
            val drafts = ProcessDraftService(repo, BpmnCompiler, ExposedTx)
            service.createDefinition("draft-def", "x", actor = "sys:it")
            drafts.draftXmlRaw("draft-def").shouldBeNull()
            drafts.saveDraft("draft-def", bpmnOf(defKey = "draft-def"), 0, "sys:it")
            drafts.draftXmlRaw("draft-def").shouldNotBeNull()
            drafts.draftXmlRaw("ghost-def").shouldBeNull()
        }

        test("FIXED 版策略按声明版本回填且不取最新") {
            service.createDefinition("fixed-def", "x", actor = "sys:it")
            service.publish(
                "fixed-def",
                bpmnOf(defKey = "fixed-def").replace("versionPolicy=\"FOLLOW_LATEST\"", "versionPolicy=\"FIXED\" fixedVersion=\"1\""),
                BpmnCompiler.COMPILER_VERSION,
                "sys:it",
            )
            val versionRow = inTx { repo.latestPublishedVersion("fixed-def") }.shouldNotBeNull()
            versionRow.ir.nodes
                .first { it.key == "approve" }
                .formBinding
                ?.formVersion shouldBe 1
        }

        test("定义键冲突——createDefinition 已存在键 40901") {
            service.createDefinition("dup-def", "x", actor = "sys:it")
            val ex =
                shouldThrow<KortexException> { service.createDefinition("dup-def", "y", actor = "sys:it") }
            ex.errorCode.code shouldBe 40901
        }

        test("V1 拦截——缺 DI 齐 备发布 ERROR 42271 且不落任何行") {
            service.createDefinition("v1-def", "x", actor = "sys:it")
            val ex =
                shouldThrow<KortexException> {
                    service.publish("v1-def", bpmnOf(withDi = false, defKey = "v1-def"), BpmnCompiler.COMPILER_VERSION, "sys:it")
                }
            ex.errorCode.code shouldBe 42271
            inTx { repo.latestPublishedVersion("v1-def") }.shouldBeNull()
        }

        test("PARSE 拦截——DOCTYPE 拒收 42304") {
            service.createDefinition("parse-def", "x", actor = "sys:it")
            val xml =
                """<?xml version="1.0"?><!DOCTYPE definitions SYSTEM "x.dtd"><definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" id="d"/>"""
            val ex = shouldThrow<KortexException> { service.publish("parse-def", xml, BpmnCompiler.COMPILER_VERSION, "sys:it") }
            ex.errorCode.code shouldBe 42304
        }

        test("V2 拦截族——发起节点未绑与块引用不存在与表单缺失与停用表单") {
            service.createDefinition("v2-a", "x", actor = "sys:it")
            val exStart =
                shouldThrow<KortexException> {
                    service.publish("v2-a", bpmnOf(startBinding = false, defKey = "v2-a"), BpmnCompiler.COMPILER_VERSION, "sys:it")
                }
            exStart.errorCode.code shouldBe 42271
            exStart.issues.orEmpty().any { it.field.startsWith("V2_START_BINDING") } shouldBe true

            service.createDefinition("v2-b", "x", actor = "sys:it")
            // 登记（作弊审查）：本臂断言面 = 紧邻行的 issues 字段前缀；异常类型可再钉码 42271（与 :173 同码——
            // FlowDefinitionService.kt:252/255 publishFailed 单源），it/ 目录不改断言 → 待 IT 复跑批落码钉
            val exBlock =
                shouldThrow<KortexException> {
                    service.publish(
                        "v2-b",
                        bpmnOf(blocks = "apply-info,ghost-block", defKey = "v2-b"),
                        BpmnCompiler.COMPILER_VERSION,
                        "sys:it",
                    )
                }
            exBlock.issues.orEmpty().any { it.field.startsWith("V2_BLOCK_MISSING") } shouldBe true

            service.createDefinition("v2-c", "x", actor = "sys:it")
            // 登记（作弊审查）：同 v2-b 臂（:177）——面 = issues 前缀 V2_FORM_MISSING（FlowDefinitionService.kt:101），
            // 码 42271 同源 publishFailed（同文件 :252/255），it/ 不改断言 → 待 IT 复跑批落码钉
            val exMissing =
                shouldThrow<KortexException> {
                    service.publish("v2-c", bpmnOf(formKey = "no-such-form", defKey = "v2-c"), BpmnCompiler.COMPILER_VERSION, "sys:it")
                }
            exMissing.issues.orEmpty().any { it.field.startsWith("V2_FORM_MISSING") } shouldBe true

            directory.register("disabled-form", FakeDirectory.FormEntry(version = 1, disabled = true, blocks = listOf("apply-info")))
            service.createDefinition("v2-d", "x", actor = "sys:it")
            // 登记（作弊审查）：同上臂——面 = issues 前缀 V2_FORM_DISABLED（FlowDefinitionService.kt:105），
            // 码 42271 同源 publishFailed（同文件 :252/255），it/ 不改断言 → 待 IT 复跑批落码钉
            val exDisabled =
                shouldThrow<KortexException> {
                    service.publish("v2-d", bpmnOf(formKey = "disabled-form", defKey = "v2-d"), BpmnCompiler.COMPILER_VERSION, "sys:it")
                }
            exDisabled.issues.orEmpty().any { it.field.startsWith("V2_FORM_DISABLED") } shouldBe true
        }

        test("定义挂起与激活——M4① 仅阻新发起面（快照端口 suspended 透出）") {
            service.createDefinition("m4-def", "x", actor = "sys:it")
            service.publish("m4-def", bpmnOf(defKey = "m4-def"), BpmnCompiler.COMPILER_VERSION, "sys:it")
            val port = FlowDefinitionSnapshotPort(repo, FlowFormReleaseRepository())
            inTx { port.latestPublished("m4-def") }.shouldNotBeNull().suspended shouldBe false
            // 意图方法 = 状态端点真正调用的那两个（定义态词表映射在 core，协议层不再持态值常量）
            service.suspendDefinition("m4-def", "sys:it")
            inTx { port.latestPublished("m4-def") }.shouldNotBeNull().suspended shouldBe true
            val def = inTx { repo.findDef("m4-def") }.shouldNotBeNull()
            // CAS 通道：旧 versionNo 再挂 = 冲突 false 面（幂等出口随调用方）
            inTx { repo.casStatus("m4-def", def.versionNo - 1, "ACTIVATED", "sys:it", OffsetDateTime.now()) } shouldBe false
            service.activateDefinition("m4-def", "sys:it")
            inTx { port.latestPublished("m4-def") }.shouldNotBeNull().suspended shouldBe false
            // 激活落 PUBLISHED（不是回到 EDITING）——ACTIVATE 的态值映射单源在 core，端点只给意图
            inTx { repo.findDef("m4-def") }.shouldNotBeNull().status shouldBe "PUBLISHED"
        }

        test("发布未知定义——40412") {
            val ex =
                shouldThrow<KortexException> { service.publish("ghost-def", bpmnOf(), BpmnCompiler.COMPILER_VERSION, "sys:it") }
            ex.errorCode.code shouldBe 40412
        }

        // ------------------------------------------------------------ 发布回执两条事实 + 编译器版本真值

        fun dispatcherOf(
            ir: ProcessIr,
            defKey: String,
        ): CommandDispatcher =
            CommandDispatcher(
                KernelDeps(
                    store = PgHarness.boot(),
                    definitions = FakeDefinitions(defKey, ir),
                    clock = FIXED_CLOCK,
                    evaluator = VOTE_EVALUATOR,
                    assignment = FakeAssignment(default = listOf("alice")),
                    snapshotPort = TEST_SNAPSHOT_PORT,
                    publisher = RecordingPublisher(),
                    ids = SeqRowIds,
                    idempotency = FakeIdempotency(),
                    tx = ExposedTx,
                ),
            )

        /** 把实例办到终值：逐个在办任务认领 +  APPROVE（approvalChain 两任务链，第二轮起无在办即收手） */
        fun settle(
            dispatcher: CommandDispatcher,
            businessKey: String,
        ) {
            repeat(4) {
                val pending =
                    inTx { taskRepo.tasksOfBusiness(businessKey) }
                        .filter { row -> row.state == "CREATED" || row.state == "CLAIMED" }
                if (pending.isEmpty()) {
                    return
                }
                val task = pending.first()
                dispatcher.dispatch(FlowCommand.Claim(taskId = task.taskId, actor = "alice"))
                dispatcher.dispatch(FlowCommand.TaskComplete(taskId = task.taskId, vote = Vote.APPROVE, actor = "alice"))
            }
        }

        test("发布回执两条事实取真值——首发 = 此前零版本行、在途 = 根执行行未落终值；编译器版本取实现自报") {
            val defKey = "truth-def"
            service.createDefinition(defKey, "真值面", actor = "sys:it")

            // compilerVersion 形参留缺省：真值 = 编译器自报（调用方不报版本号）
            val first = service.publish(defKey, bpmnOf(defKey = defKey), actor = "sys:it")

            first.version shouldBe 1
            first.firstPublish shouldBe true
            first.hasInFlightInstances shouldBe false
            inTx { repo.findVersion(defKey, 1) }.shouldNotBeNull().compilerVersion shouldBe BpmnCompiler.COMPILER_VERSION

            val dispatcher = dispatcherOf(approvalChainIr(), defKey)
            dispatcher.dispatch(FlowCommand.Start("BK-TRUTH-1", defKey, "alice"))

            val second = service.publish(defKey, bpmnOf(defKey = defKey), actor = "sys:it")

            second.version shouldBe 2
            // 本轮自己写下的版本行不改写「发布前有没有版本行」；在途那句直读执行树根行
            second.firstPublish shouldBe false
            second.hasInFlightInstances shouldBe true

            settle(dispatcher, "BK-TRUTH-1")
            inTx { PgHarness.boot().loadInstance("BK-TRUTH-1") }
                .shouldNotBeNull()
                .root()
                .state.isFinal shouldBe true

            service.publish(defKey, bpmnOf(defKey = defKey), actor = "sys:it").hasInFlightInstances shouldBe false
        }
    })
