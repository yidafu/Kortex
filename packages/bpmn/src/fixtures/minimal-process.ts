/**
 * K2 扩展族最小流程样例（覆盖编译器白名单全族：formBinding / assignee / approval /
 * timeoutAction / messageRuleKeys / operations / dispatch〔DSL 文本〕/ serviceTask〔T1〕/
 * flowConfig〔流程级〕），供 moddle 解析与建模器导入的往返校验。golden 样例集（全族 × 缺省组合）随发布校验补齐。
 */
export const MINIMAL_PROCESS_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  id="Defs_fault_repair" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="fault-repair" isExecutable="true">
    <bpmn:extensionElements>
      <kortex:flowConfig recallEnabled="false" transferredHandlerVisibility="CURRENT" />
    </bpmn:extensionElements>
    <bpmn:startEvent id="Start_1" name="报修">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="fault-report" versionPolicy="FIXED" fixedVersion="2" blocks="apply-info" />
      </bpmn:extensionElements>
      <bpmn:outgoing>Flow_1</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="Task_1" name="派单确认">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="fault-report" versionPolicy="FOLLOW_LATEST" blocks="apply-info,approval-opinion" editableBlocks="approval-opinion" />
        <kortex:assignee ruleKey="rule-area-primary" fixedUsers="wang-wei,zhao-liu" role="HANDLER" />
        <kortex:approval policy="ALL" />
        <kortex:timeoutAction actions="REMIND,AUTO_REJECT" />
        <kortex:messageRuleKeys keys="wo-created,wo-overdue" />
        <kortex:operations rejectEnabled="false" transferEnabled="true" rejectMode="TERMINATE" rejectToNodes="Task_approve,Task_finance" />
        <kortex:dispatch>{"steps":[{"dispatcher":"org","op":"REPLACE"}]}</kortex:dispatch>
      </bpmn:extensionElements>
      <bpmn:incoming>Flow_1</bpmn:incoming>
      <bpmn:outgoing>Flow_2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:serviceTask id="ServiceTask_1" name="回执推送">
      <bpmn:extensionElements>
        <kortex:serviceTask carrier="HTTP" url="http://hook.internal/notify" method="PUT" timeoutMs="800" retryCount="2" failureMode="CONTINUE" />
      </bpmn:extensionElements>
      <bpmn:incoming>Flow_2</bpmn:incoming>
      <bpmn:outgoing>Flow_3</bpmn:outgoing>
    </bpmn:serviceTask>
    <bpmn:endEvent id="End_1" name="办结">
      <bpmn:incoming>Flow_3</bpmn:incoming>
    </bpmn:endEvent>
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="Task_1" />
    <bpmn:sequenceFlow id="Flow_2" sourceRef="Task_1" targetRef="ServiceTask_1" />
    <bpmn:sequenceFlow id="Flow_3" sourceRef="ServiceTask_1" targetRef="End_1" />
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="fault-repair">
      <bpmndi:BPMNShape id="Start_1_di" bpmnElement="Start_1">
        <dc:Bounds x="152" y="102" width="36" height="36" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Task_1_di" bpmnElement="Task_1">
        <dc:Bounds x="240" y="80" width="100" height="80" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="ServiceTask_1_di" bpmnElement="ServiceTask_1">
        <dc:Bounds x="392" y="80" width="100" height="80" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="End_1_di" bpmnElement="End_1">
        <dc:Bounds x="544" y="102" width="36" height="36" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1">
        <di:waypoint x="188" y="120" />
        <di:waypoint x="240" y="120" />
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Flow_2_di" bpmnElement="Flow_2">
        <di:waypoint x="340" y="120" />
        <di:waypoint x="392" y="120" />
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Flow_3_di" bpmnElement="Flow_3">
        <di:waypoint x="492" y="120" />
        <di:waypoint x="544" y="120" />
      </bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>
`;
