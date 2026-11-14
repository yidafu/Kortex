package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * 发布管线边界面 IT（切片 D 补口）：FIXED 版本锚定两臂 / 未发布 WARN 发布保形 / 缺省事务执行器构造面。
 */
class FlowPublishEdgeIT {
    private val repo = ProcessDefinitionRepository()

    private val directory =
        FormDirectoryStub().apply {
            register(
                "fixed-form",
                version = 2,
                blocks = listOf("b1"),
                fieldsByBlock = mapOf("b1" to listOf("f1")),
            )
            register("unpublished-form", version = null, blocks = listOf("b1"))
            register("absent-version-form", version = null, blocks = listOf("b1"))
        }

    private fun serviceWithTx() =
        FlowDefinitionService(repo, BpmnCompiler, directory, PublishBindingValidator(directory), FIXED_CLOCK, ExposedTx)

    /** 缺省事务执行器构造面（app 恒传 Spring tx 桥——缺省 no-op 形为测试/嵌入场景容位） */
    private val serviceDefaultTx =
        FlowDefinitionService(repo, BpmnCompiler, directory, PublishBindingValidator(directory), FIXED_CLOCK)

    @BeforeTest
    fun setUp() {
        PgHarness.boot()
        truncateFlowTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
    }

    private fun bpmn(
        defKey: String,
        policyAttrs: String,
    ): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  id="Defs_1" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="$defKey" isExecutable="true">
    <bpmn:startEvent id="start">
      <bpmn:extensionElements><kortex:formBinding formKey="fixed-form" versionPolicy="FOLLOW_LATEST" blocks="b1"/></bpmn:extensionElements>
      <bpmn:outgoing>f1</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="t1">
      <bpmn:extensionElements><kortex:formBinding $policyAttrs/></bpmn:extensionElements>
      <bpmn:incoming>f1</bpmn:incoming><bpmn:outgoing>f2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:endEvent id="end"><bpmn:incoming>f2</bpmn:incoming></bpmn:endEvent>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="t1"/>
    <bpmn:sequenceFlow id="f2" sourceRef="t1" targetRef="end"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="D"><bpmndi:BPMNPlane id="P" bpmnElement="$defKey">
    <bpmndi:BPMNShape id="S1" bpmnElement="start"><dc:Bounds x="0" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S2" bpmnElement="t1"><dc:Bounds x="100" y="0" width="80" height="60"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S3" bpmnElement="end"><dc:Bounds x="240" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="E1" bpmnElement="f1"><di:waypoint x="36" y="18"/><di:waypoint x="100" y="18"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E2" bpmnElement="f2"><di:waypoint x="180" y="18"/><di:waypoint x="240" y="18"/></bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>"""

    @Test
    fun `FIXED 版本锚定——发布回填钉 fixedVersion 且版本行块目录校验通过`() {
        serviceWithTx().createDefinition("fx-ok", "x", actor = "sys:it")
        val result =
            serviceWithTx().publish(
                "fx-ok",
                bpmn("fx-ok", """formKey="fixed-form" versionPolicy="FIXED" fixedVersion="2" blocks="b1" """.trim()),
                BpmnCompiler.COMPILER_VERSION,
                "sys:it",
            )
        assertEquals(1, result.version)
        val row = assertNotNull(inTx { repo.latestPublishedVersion("fx-ok") })
        assertEquals(
            2,
            row.ir.nodes
                .first { it.key == "t1" }
                .formBinding
                ?.formVersion,
        )
    }

    @Test
    fun `FIXED 锚定版本不存在——V2_FORM_VERSION_MISSING ERROR`() {
        serviceWithTx().createDefinition("fx-bad", "x", actor = "sys:it")
        val ex =
            assertFailsWith<KortexException> {
                serviceWithTx().publish(
                    "fx-bad",
                    bpmn("fx-bad", """formKey="fixed-form" versionPolicy="FIXED" fixedVersion="99" blocks="b1" """.trim()),
                    BpmnCompiler.COMPILER_VERSION,
                    "sys:it",
                )
            }
        assertTrue(ex.issues.orEmpty().any { it.field.startsWith("V2_FORM_VERSION_MISSING") })
    }

    @Test
    fun `未发布 WARN——发布保形通过且快照节点段缺位（formVersion null）`() {
        serviceWithTx().createDefinition("warn-pub", "x", actor = "sys:it")
        val result =
            serviceWithTx().publish(
                "warn-pub",
                bpmn("warn-pub", """formKey="unpublished-form" versionPolicy="FOLLOW_LATEST" blocks="b1" """.trim()),
                BpmnCompiler.COMPILER_VERSION,
                "sys:it",
            )
        assertEquals(1, result.version)
        val row = assertNotNull(inTx { repo.latestPublishedVersion("warn-pub") })
        assertEquals(
            null,
            row.ir.nodes
                .first { it.key == "t1" }
                .formBinding
                ?.formVersion,
        )
    }

    @Test
    fun `缺省事务执行器构造面——create 全链可跑（no-op tx 嵌入宿主须自带事务）`() {
        inTx { serviceDefaultTx.createDefinition("default-tx", "x", actor = "sys:it") }
        val def = assertNotNull(inTx { repo.findDef("default-tx") })
        assertEquals("EDITING", def.status)
    }
}
