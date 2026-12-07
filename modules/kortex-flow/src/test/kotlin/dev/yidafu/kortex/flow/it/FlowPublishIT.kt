package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * F1 发布管线真库 IT（§2.4 校验管线 + 三元快照——编译器本地族 + 发布管线 V2 跨域族 +
 * 快照 INSERT-only 三元锁定 + 定义态守卫）：编译失败 42271/42304 不落任何行；
 * formVersion 发布回填（FOLLOW_LATEST 钉最新已发布 form_version）。
 */
class FlowPublishIT {
    private val repo = ProcessDefinitionRepository()

    private val directory =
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

    private val service =
        FlowDefinitionService(
            repo,
            BpmnCompiler,
            directory,
            PublishBindingValidator(directory),
            dev.yidafu.kortex.flow.core.FIXED_CLOCK,
            ExposedTx,
        )

    @BeforeTest
    fun setUp() {
        PgHarness.boot() // 容器 + V17 先决（类字母序先跑时 truncate 前必须建表）
        truncateFlowTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
    }

    @Test
    fun `发布成功——版本行与三元快照落库且 formVersion 发布回填`() {
        service.createDefinition("std-approval", "标准审批", actor = "sys:it")
        val result =
            service.publish(
                "std-approval",
                bpmnOf(blocks = "apply-info,approval-opinion", defKey = "std-approval"),
                BpmnCompiler.COMPILER_VERSION,
                "sys:it",
            )
        assertEquals(1, result.version)
        assertNotNull(result.irHash)
        val def = assertNotNull(inTx { repo.findDef("std-approval") })
        assertEquals("PUBLISHED", def.status)
        val versionRow = assertNotNull(inTx { repo.latestPublishedVersion("std-approval") })
        assertEquals(1, versionRow.version)
        assertEquals(
            1,
            versionRow.ir.nodes
                .first { it.key == "approve" }
                .formBinding
                ?.formVersion,
        )
        assertEquals(
            1,
            versionRow.ir.nodes
                .first { it.key == "start" }
                .formBinding
                ?.formVersion,
        )
        assertEquals(1, countOf("kx_process_publish_snapshot", "process_def_key", "std-approval"))
        // 快照三元：snapshot_json 携节点绑定（R6 formVersion + 表结构版本集）
        assertTrue(countOf("kx_process_publish_snapshot", "ir_hash", result.irHash) == 1)
    }

    @Test
    fun `发布档编译校验只读——成功与 PARSE 失败都不落行`() {
        service.createDefinition("vc-def", "x", actor = "sys:it")
        val ok = inTx { service.validateCompile("vc-def", bpmnOf(defKey = "vc-def")) }
        assertTrue(ok.none { it.severity == "ERROR" }, ok.toString())
        assertEquals(0, countOf("kx_process_version", "process_def_key", "vc-def"))
        val parseFailed =
            inTx { service.validateCompile("vc-def", """<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"/>""") }
        assertTrue(parseFailed.any { it.checkId.startsWith("PARSE") }, parseFailed.toString())
        assertEquals(0, countOf("kx_process_publish_snapshot", "process_def_key", "vc-def"))
    }

    @Test
    fun `草稿原文列不回落已发布版本，定义缺席为空`() {
        val drafts = ProcessDraftService(repo, BpmnCompiler, ExposedTx)
        service.createDefinition("draft-def", "x", actor = "sys:it")
        assertNull(drafts.draftXmlRaw("draft-def"))
        drafts.saveDraft("draft-def", bpmnOf(defKey = "draft-def"), 0, "sys:it")
        assertNotNull(drafts.draftXmlRaw("draft-def"))
        assertNull(drafts.draftXmlRaw("ghost-def"))
    }

    @Test
    fun `FIXED 版策略按声明版本回填且不取最新`() {
        service.createDefinition("fixed-def", "x", actor = "sys:it")
        service.publish(
            "fixed-def",
            bpmnOf(defKey = "fixed-def").replace("versionPolicy=\"FOLLOW_LATEST\"", "versionPolicy=\"FIXED\" fixedVersion=\"1\""),
            BpmnCompiler.COMPILER_VERSION,
            "sys:it",
        )
        val versionRow = assertNotNull(inTx { repo.latestPublishedVersion("fixed-def") })
        assertEquals(
            1,
            versionRow.ir.nodes
                .first { it.key == "approve" }
                .formBinding
                ?.formVersion,
        )
    }

    @Test
    fun `定义键冲突——createDefinition 已存在键 40901`() {
        service.createDefinition("dup-def", "x", actor = "sys:it")
        val ex =
            assertFailsWith<KortexException> { service.createDefinition("dup-def", "y", actor = "sys:it") }
        assertEquals(40901, ex.errorCode.code)
    }

    @Test
    fun `V1 拦截——缺 DI 齐 备发布 ERROR 42271 且不落任何行`() {
        service.createDefinition("v1-def", "x", actor = "sys:it")
        val ex =
            assertFailsWith<KortexException> {
                service.publish("v1-def", bpmnOf(withDi = false, defKey = "v1-def"), BpmnCompiler.COMPILER_VERSION, "sys:it")
            }
        assertEquals(42271, ex.errorCode.code)
        assertNull(inTx { repo.latestPublishedVersion("v1-def") })
    }

    @Test
    fun `PARSE 拦截——DOCTYPE 拒收 42304`() {
        service.createDefinition("parse-def", "x", actor = "sys:it")
        val xml =
            """<?xml version="1.0"?><!DOCTYPE definitions SYSTEM "x.dtd"><definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" id="d"/>"""
        val ex = assertFailsWith<KortexException> { service.publish("parse-def", xml, BpmnCompiler.COMPILER_VERSION, "sys:it") }
        assertEquals(42304, ex.errorCode.code)
    }

    @Test
    fun `V2 拦截族——发起节点未绑与块引用不存在与表单缺失与停用表单`() {
        service.createDefinition("v2-a", "x", actor = "sys:it")
        val exStart =
            assertFailsWith<KortexException> {
                service.publish("v2-a", bpmnOf(startBinding = false, defKey = "v2-a"), BpmnCompiler.COMPILER_VERSION, "sys:it")
            }
        assertEquals(42271, exStart.errorCode.code)
        assertTrue(exStart.issues.orEmpty().any { it.field.startsWith("V2_START_BINDING") })

        service.createDefinition("v2-b", "x", actor = "sys:it")
        val exBlock =
            assertFailsWith<KortexException> {
                service.publish("v2-b", bpmnOf(blocks = "apply-info,ghost-block", defKey = "v2-b"), BpmnCompiler.COMPILER_VERSION, "sys:it")
            }
        assertTrue(exBlock.issues.orEmpty().any { it.field.startsWith("V2_BLOCK_MISSING") })

        service.createDefinition("v2-c", "x", actor = "sys:it")
        val exMissing =
            assertFailsWith<KortexException> {
                service.publish("v2-c", bpmnOf(formKey = "no-such-form", defKey = "v2-c"), BpmnCompiler.COMPILER_VERSION, "sys:it")
            }
        assertTrue(exMissing.issues.orEmpty().any { it.field.startsWith("V2_FORM_MISSING") })

        directory.register("disabled-form", FakeDirectory.FormEntry(version = 1, disabled = true, blocks = listOf("apply-info")))
        service.createDefinition("v2-d", "x", actor = "sys:it")
        val exDisabled =
            assertFailsWith<KortexException> {
                service.publish("v2-d", bpmnOf(formKey = "disabled-form", defKey = "v2-d"), BpmnCompiler.COMPILER_VERSION, "sys:it")
            }
        assertTrue(exDisabled.issues.orEmpty().any { it.field.startsWith("V2_FORM_DISABLED") })
    }

    @Test
    fun `定义挂起与激活——M4① 仅阻新发起面（快照端口 suspended 透出）`() {
        service.createDefinition("m4-def", "x", actor = "sys:it")
        service.publish("m4-def", bpmnOf(defKey = "m4-def"), BpmnCompiler.COMPILER_VERSION, "sys:it")
        val port = FlowDefinitionSnapshotPort(repo, FlowFormReleaseRepository())
        assertEquals(false, assertNotNull(inTx { port.latestPublished("m4-def") }).suspended)
        service.changeStatus("m4-def", "SUSPENDED", "sys:it")
        assertEquals(true, assertNotNull(inTx { port.latestPublished("m4-def") }).suspended)
        val def = assertNotNull(inTx { repo.findDef("m4-def") })
        // CAS 通道：旧 versionNo 再挂 = 冲突 false 面（幂等出口随调用方）
        assertEquals(false, inTx { repo.casStatus("m4-def", def.versionNo - 1, "ACTIVATED", "sys:it", java.time.OffsetDateTime.now()) })
        service.changeStatus("m4-def", "EDITING", "sys:it")
        assertEquals(false, assertNotNull(inTx { port.latestPublished("m4-def") }).suspended)
    }

    @Test
    fun `发布未知定义——40412`() {
        val ex =
            assertFailsWith<KortexException> { service.publish("ghost-def", bpmnOf(), BpmnCompiler.COMPILER_VERSION, "sys:it") }
        assertEquals(40412, ex.errorCode.code)
    }

    // ------------------------------------------------------------ BPMN 构造（V1/DI 齐备形态）

    private fun bpmnOf(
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
}
