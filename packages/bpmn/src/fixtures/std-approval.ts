/**
 * std-approval 审批模板样例（V17 dev 门控种子 kortex-app/src/main/resources/seed/flow/
 * std-approval.bpmn.xml 的对齐副本——画布加载/编辑/保存往返验证样本）。
 * 注意：条件表达式中 `${...}` 在模板串内须转义（UEL 原文，非 JS 插值）。
 */
export const STD_APPROVAL_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  id="Defs_std_approval"
                  targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="std-approval" isExecutable="true">
    <bpmn:startEvent id="start" name="提交申请">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="seed-approval-sheet" versionPolicy="FOLLOW_LATEST"
                            blocks="apply-info"/>
      </bpmn:extensionElements>
      <bpmn:outgoing>flow_start_approve</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="approve" name="审批">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="seed-approval-sheet" versionPolicy="FOLLOW_LATEST"
                            blocks="apply-info,approval-opinion"
                            editableBlocks="approval-opinion"/>
        <kortex:assignee fixedUsers="demo-alice"/>
        <kortex:operations rejectEnabled="false" transferEnabled="false"/>
      </bpmn:extensionElements>
      <bpmn:incoming>flow_start_approve</bpmn:incoming>
      <bpmn:outgoing>flow_approve_gw</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:exclusiveGateway id="gw" name="审批结果" default="flow_gw_rejected">
      <bpmn:incoming>flow_approve_gw</bpmn:incoming>
      <bpmn:outgoing>flow_gw_approved</bpmn:outgoing>
      <bpmn:outgoing>flow_gw_rejected</bpmn:outgoing>
    </bpmn:exclusiveGateway>
    <bpmn:endEvent id="end_approved" name="审批通过">
      <bpmn:incoming>flow_gw_approved</bpmn:incoming>
    </bpmn:endEvent>
    <bpmn:endEvent id="end_rejected" name="审批驳回">
      <bpmn:incoming>flow_gw_rejected</bpmn:incoming>
    </bpmn:endEvent>
    <bpmn:sequenceFlow id="flow_start_approve" sourceRef="start" targetRef="approve"/>
    <bpmn:sequenceFlow id="flow_approve_gw" sourceRef="approve" targetRef="gw"/>
    <bpmn:sequenceFlow id="flow_gw_approved" name="通过" sourceRef="gw" targetRef="end_approved">
      <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression">\${task.votes[0] == 'APPROVE'}</bpmn:conditionExpression>
    </bpmn:sequenceFlow>
    <bpmn:sequenceFlow id="flow_gw_rejected" name="驳回" sourceRef="gw" targetRef="end_rejected"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_std_approval">
    <bpmndi:BPMNPlane id="Plane_std_approval" bpmnElement="std-approval">
      <bpmndi:BPMNShape id="Shape_start" bpmnElement="start">
        <dc:Bounds x="160" y="180" width="36" height="36"/>
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_approve" bpmnElement="approve">
        <dc:Bounds x="260" y="158" width="100" height="80"/>
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_gw" bpmnElement="gw" isMarkerVisible="true">
        <dc:Bounds x="420" y="163" width="50" height="50"/>
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_end_approved" bpmnElement="end_approved">
        <dc:Bounds x="540" y="102" width="36" height="36"/>
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_end_rejected" bpmnElement="end_rejected">
        <dc:Bounds x="540" y="232" width="36" height="36"/>
      </bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Edge_flow_start_approve" bpmnElement="flow_start_approve">
        <di:waypoint x="196" y="198"/>
        <di:waypoint x="260" y="198"/>
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Edge_flow_approve_gw" bpmnElement="flow_approve_gw">
        <di:waypoint x="360" y="198"/>
        <di:waypoint x="420" y="188"/>
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Edge_flow_gw_approved" bpmnElement="flow_gw_approved">
        <di:waypoint x="445" y="163"/>
        <di:waypoint x="445" y="120"/>
        <di:waypoint x="540" y="120"/>
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Edge_flow_gw_rejected" bpmnElement="flow_gw_rejected">
        <di:waypoint x="445" y="213"/>
        <di:waypoint x="445" y="250"/>
        <di:waypoint x="540" y="250"/>
      </bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>
`;
