package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.CompilerOptions
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/*
 * R13 块绑定词表发射（IrEmitter toBlockRefs——切片 D）：moddle 属性两类 CSV（blocks 展示态 /
 * editableBlocks 编辑态）；编辑蕴含展示（editable-only 键并入展示态发射 editable=true）；
 * 属性缺席 = 空集（零绑定块）。
 */
class BlockBindingEmitTest {
    private fun bpmn(formBindingAttrs: String): String =
        """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  id="Defs_1" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="p1" isExecutable="true">
    <bpmn:startEvent id="start"><bpmn:outgoing>f1</bpmn:outgoing></bpmn:startEvent>
    <bpmn:userTask id="t1">
      <bpmn:extensionElements>$formBindingAttrs</bpmn:extensionElements>
      <bpmn:incoming>f1</bpmn:incoming><bpmn:outgoing>f2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:endEvent id="end"><bpmn:incoming>f2</bpmn:incoming></bpmn:endEvent>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="t1"/>
    <bpmn:sequenceFlow id="f2" sourceRef="t1" targetRef="end"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="D"><bpmndi:BPMNPlane id="P" bpmnElement="p1">
    <bpmndi:BPMNShape id="S1" bpmnElement="start"><dc:Bounds x="0" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S2" bpmnElement="t1"><dc:Bounds x="100" y="0" width="80" height="60"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S3" bpmnElement="end"><dc:Bounds x="240" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="E1" bpmnElement="f1"><di:waypoint x="36" y="18"/><di:waypoint x="100" y="18"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E2" bpmnElement="f2"><di:waypoint x="180" y="18"/><di:waypoint x="240" y="18"/></bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>"""

    @Test
    fun `blocks 与 editableBlocks 两态发射——编辑蕴含展示`() {
        val outcome =
            BpmnCompiler.compile(
                bpmn(
                    """<kortex:formBinding formKey="f1" versionPolicy="FOLLOW_LATEST" blocks="apply-info,approval-opinion" editableBlocks="approval-opinion"/>""",
                ),
                CompilerOptions(),
            )
        assertTrue(outcome.success)
        val binding =
            outcome.ir!!
                .nodes
                .first { it.type == NodeType.USER_TASK }
                .formBinding!!
        assertEquals(
            listOf(
                dev.yidafu.kortex.flow.core.definition.ir
                    .BlockRefIr("apply-info"),
                dev.yidafu.kortex.flow.core.definition.ir
                    .BlockRefIr("approval-opinion", editable = true),
            ),
            binding.blocks,
        )
        assertEquals(VersionPolicyIr.FOLLOW_LATEST, binding.versionPolicy)
    }

    @Test
    fun `editable-only 键并入展示态发射 editable 为真`() {
        val outcome =
            BpmnCompiler.compile(
                bpmn("""<kortex:formBinding formKey="f1" blocks="a" editableBlocks="b"/>"""),
                CompilerOptions(),
            )
        assertTrue(outcome.success)
        val binding =
            outcome.ir!!
                .nodes
                .first { it.type == NodeType.USER_TASK }
                .formBinding!!
        assertEquals(
            listOf(
                dev.yidafu.kortex.flow.core.definition.ir
                    .BlockRefIr("a"),
                dev.yidafu.kortex.flow.core.definition.ir
                    .BlockRefIr("b", editable = true),
            ),
            binding.blocks,
        )
    }

    @Test
    fun `blocks 属性缺席——空集且零新增 issue`() {
        val outcome =
            BpmnCompiler.compile(
                bpmn("""<kortex:formBinding formKey="f1"/>"""),
                CompilerOptions(),
            )
        assertTrue(outcome.success)
        val binding =
            outcome.ir!!
                .nodes
                .first { it.type == NodeType.USER_TASK }
                .formBinding!!
        assertEquals(emptyList(), binding.blocks)
        assertTrue(outcome.issues.none { it.level == CompileIssueLevel.ERROR })
    }
}
