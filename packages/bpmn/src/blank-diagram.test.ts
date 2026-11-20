import { describe, expect, test } from "vitest";
import { blankProcessXml } from "./blank-diagram";

describe("@kortex/bpmn blankProcessXml（可执行空白流程模板）", () => {
  test("defKey 对齐：process id 与 BPMNPlane 引用同为 defKey，isExecutable=true", () => {
    const xml = blankProcessXml("fault-repair");
    expect(xml).toContain('<bpmn:process id="fault-repair" isExecutable="true">');
    expect(xml).toContain('<bpmndi:BPMNPlane id="BPMNPlane_1" bpmnElement="fault-repair">');
    // 起始事件 + 图形坐标：palette 创建手势与可见引导依赖 root plane + DI
    expect(xml).toContain('<bpmn:startEvent id="StartEvent_1" />');
    expect(xml).toContain('bpmnElement="StartEvent_1"');
    expect(xml).toContain("<dc:Bounds");
  });

  test("缺省 defKey 回落 Process_1（无平台上下文的通用空画布）", () => {
    expect(blankProcessXml()).toContain('<bpmn:process id="Process_1" isExecutable="true">');
    // 无表单键 = 纯空白模板：不声明 kortex 命名空间、不起 extensionElements
    expect(blankProcessXml()).not.toContain("kortex");
  });

  test("带发起表单键：kortex:formBinding 落发起节点 + 声明 kortex 命名空间（V2_START_BINDING 预置）", () => {
    const xml = blankProcessXml("proc-1", "review-test");
    expect(xml).toContain('xmlns:kortex="http://kortex.dev/bpmn"');
    expect(xml).toContain('<kortex:formBinding formKey="review-test" />');
    // 绑定必须落在发起节点内（V2 发起表单绑定的自然载体）
    expect(xml.indexOf("<bpmn:startEvent")).toBeLessThan(xml.indexOf("kortex:formBinding"));
    expect(xml.indexOf("kortex:formBinding")).toBeLessThan(xml.indexOf("</bpmn:startEvent>"));
  });

  test("表单键属性转义（纵深防御，键规则本身已限制字符集）", () => {
    expect(blankProcessXml("proc-1", 'a"b&c')).toContain('formKey="a&quot;b&amp;c"');
  });
});
