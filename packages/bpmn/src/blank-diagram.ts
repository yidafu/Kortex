import { KORTEX_NAMESPACE_URI } from "./descriptor";

/**
 * 可执行空白流程模板（palette 引导画布底稿）。
 * 不可用 bpmn-js createDiagram 自带模板替代：其 isExecutable=false + process id 恒为
 * Process_1——前者保存草稿即被发布校验拒（引擎只执行可执行流程），后者发布部署按
 * processDefinitionKey(defKey) 查不到引擎定义（引擎键 = XML 内 process id）。
 * 引导模板必须 isExecutable=true 且 process id 与平台 defKey 对齐（defKey 已按平台规则
 * kebab-case 校验，可直接作 XML NCName）。
 *
 * @param defKey 流程定义键（process id / BPMNPlane 引用）
 * @param formKey 发起表单键——给定时把 `kortex:formBinding` 落**发起节点**（V2_START_BINDING：
 *   发起节点未绑发起表单为发布 ERROR——画布引导底稿预置绑定，草稿保存即可过 V2 首关）。
 */
export function blankProcessXml(defKey = "Process_1", formKey?: string): string {
  const kortexNs = formKey ? ` xmlns:kortex="${KORTEX_NAMESPACE_URI}"` : "";
  const startEvent = formKey
    ? `<bpmn:startEvent id="StartEvent_1">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="${escapeXmlAttr(formKey)}" />
      </bpmn:extensionElements>
    </bpmn:startEvent>`
    : `<bpmn:startEvent id="StartEvent_1" />`;
  return `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"${kortexNs} id="Definitions_1" targetNamespace="http://bpmn.io/schema/bpmn">
  <bpmn:process id="${defKey}" isExecutable="true">
    ${startEvent}
  </bpmn:process>
  <bpmndi:BPMNDiagram id="BPMNDiagram_1">
    <bpmndi:BPMNPlane id="BPMNPlane_1" bpmnElement="${defKey}">
      <bpmndi:BPMNShape id="StartEvent_1_di" bpmnElement="StartEvent_1">
        <dc:Bounds x="182" y="182" width="36" height="36" />
      </bpmndi:BPMNShape>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>
`;
}

/** XML 属性值转义（formKey 受平台键规则约束，转义仅作纵深防御） */
function escapeXmlAttr(value: string): string {
  return value
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}
