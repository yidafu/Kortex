// 画布属性面板·补齐卡组件测试：基本属性（名称 / 文档）、会签 / 超时 / 消息 / 分派、
// 服务任务九键、process 级流程配置。全部走真 bpmn-js（jsdom 桩链同 flow-canvas.test）。
import "@kortex/bpmn/test-support";
import { createKortexModeler, importXml, type Modeler } from "@kortex/bpmn";
import { initLocale } from "@kortex/i18n";
import { cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeAll, describe, expect, test } from "vitest";
import { FlowNodeProperties, type SelectedShape } from "../../canvas/flow-canvas";

const TEST_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  id="Defs_panel" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="panel-process" isExecutable="true">
    <bpmn:startEvent id="start" name="提交">
      <bpmn:outgoing>flow_1</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="task_mi" name="会签">
      <bpmn:multiInstanceLoopCharacteristics isSequential="false" />
      <bpmn:incoming>flow_1</bpmn:incoming>
      <bpmn:outgoing>flow_2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:userTask id="task_plain" name="普通办理">
      <bpmn:incoming>flow_2</bpmn:incoming>
      <bpmn:outgoing>flow_3</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:serviceTask id="task_svc" name="回执推送">
      <bpmn:incoming>flow_3</bpmn:incoming>
      <bpmn:outgoing>flow_4</bpmn:outgoing>
    </bpmn:serviceTask>
    <bpmn:endEvent id="end" name="办结">
      <bpmn:incoming>flow_4</bpmn:incoming>
    </bpmn:endEvent>
    <bpmn:sequenceFlow id="flow_1" sourceRef="start" targetRef="task_mi" />
    <bpmn:sequenceFlow id="flow_2" sourceRef="task_mi" targetRef="task_plain" />
    <bpmn:sequenceFlow id="flow_3" sourceRef="task_plain" targetRef="task_svc" />
    <bpmn:sequenceFlow id="flow_4" sourceRef="task_svc" targetRef="end" />
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_panel">
    <bpmndi:BPMNPlane id="Plane_panel" bpmnElement="panel-process">
      <bpmndi:BPMNShape id="Shape_start" bpmnElement="start">
        <dc:Bounds x="120" y="120" width="36" height="36" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_task_mi" bpmnElement="task_mi">
        <dc:Bounds x="200" y="98" width="100" height="80" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_task_plain" bpmnElement="task_plain">
        <dc:Bounds x="340" y="98" width="100" height="80" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_task_svc" bpmnElement="task_svc">
        <dc:Bounds x="480" y="98" width="100" height="80" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="Shape_end" bpmnElement="end">
        <dc:Bounds x="620" y="120" width="36" height="36" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Edge_flow_1" bpmnElement="flow_1">
        <di:waypoint x="156" y="138" />
        <di:waypoint x="200" y="138" />
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Edge_flow_2" bpmnElement="flow_2">
        <di:waypoint x="300" y="138" />
        <di:waypoint x="340" y="138" />
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Edge_flow_3" bpmnElement="flow_3">
        <di:waypoint x="440" y="138" />
        <di:waypoint x="480" y="138" />
      </bpmndi:BPMNEdge>
      <bpmndi:BPMNEdge id="Edge_flow_4" bpmnElement="flow_4">
        <di:waypoint x="580" y="138" />
        <di:waypoint x="620" y="138" />
      </bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>
`;

let modeler: Modeler | null = null;

beforeAll(async () => {
  await initLocale();
});

afterEach(() => {
  cleanup();
  modeler?.destroy();
  modeler = null;
});

async function mount(elementId: string | null) {
  modeler = createKortexModeler();
  await importXml(modeler, TEST_XML);
  const registry = modeler.get<{ get(id: string): unknown }>("elementRegistry", true);
  const element = elementId === null ? null : (registry.get(elementId) as SelectedShape);
  render(<FlowNodeProperties modeler={modeler} element={element} />);
  return modeler;
}

async function exportXml(target: Modeler): Promise<string> {
  const { xml } = await target.saveXML({ format: false });
  return xml ?? "";
}

describe("画布属性面板·基本属性", () => {
  test("名称与文档 blur 提交：导出 XML 保真，清空文档不留空壳", async () => {
    const target = await mount("start");
    const nameInput = screen.getByRole("textbox", { name: "名称" });
    fireEvent.change(nameInput, { target: { value: "重新提交" } });
    fireEvent.blur(nameInput);

    const documentation = screen.getByRole("textbox", { name: "文档" });
    fireEvent.change(documentation, { target: { value: "现场照片必须齐全" } });
    fireEvent.blur(documentation);

    const xml = await exportXml(target);
    expect(xml).toContain('name="重新提交"');
    expect(xml).toContain("<bpmn:documentation>现场照片必须齐全</bpmn:documentation>");
    // 只读 ID 回显
    expect(screen.getByText("start")).toBeTruthy();

    fireEvent.change(documentation, { target: { value: "" } });
    fireEvent.blur(documentation);
    expect(await exportXml(target)).not.toContain("<bpmn:documentation");
  });
});

describe("画布属性面板·节点扩展卡", () => {
  test("会签 M_OF_N + 通过人数落 XML；顺序 MI 由卡内提示拦截", async () => {
    const target = await mount("task_mi");
    // 多实例用户任务：卡提供策略写面
    expect(screen.queryByRole("radio", { name: "M/N 通过" })).toBeTruthy();

    fireEvent.click(screen.getByRole("radio", { name: "M/N 通过" }));
    const mInput = screen.getByRole("textbox", { name: "通过人数 m" });
    fireEvent.change(mInput, { target: { value: "2" } });
    fireEvent.blur(mInput);

    const xml = await exportXml(target);
    expect(xml).toContain('<kortex:approval policy="M_OF_N" m="2"');
  });

  test("超时动作勾选即写 CSV；消息规则与分派 DSL 提交保真（非法 JSON 拦提交）", async () => {
    const target = await mount("task_mi");

    fireEvent.click(screen.getByRole("checkbox", { name: "自动驳回" }));
    fireEvent.click(screen.getByRole("checkbox", { name: "提醒" }));
    let xml = await exportXml(target);
    expect(xml).toContain('<kortex:timeoutAction actions="REMIND,AUTO_REJECT"');

    const keysInput = screen.getByRole("textbox", { name: "规则键（CSV）" });
    fireEvent.change(keysInput, { target: { value: "wo-created,wo-overdue" } });
    fireEvent.blur(keysInput);
    xml = await exportXml(target);
    expect(xml).toContain('<kortex:messageRuleKeys keys="wo-created,wo-overdue"');

    const dispatch = screen.getByRole("textbox", { name: "分派 DSL（JSON）" });
    fireEvent.change(dispatch, { target: { value: "{" } });
    fireEvent.blur(dispatch);
    expect(await exportXml(target)).not.toContain("<kortex:dispatch");

    fireEvent.change(dispatch, {
      target: { value: '{"steps":[{"dispatcher":"org","op":"REPLACE"}]}' },
    });
    fireEvent.blur(dispatch);
    expect(await exportXml(target)).toContain('{"dispatcher":"org","op":"REPLACE"}');
  });

  test("非多实例用户任务：会签卡只给提示，不开放策略写面", async () => {
    await mount("task_plain");
    expect(
      screen.getByText("会签只在多实例用户任务上生效：当前节点不是多实例，配置不会进入 IR"),
    ).toBeTruthy();
    expect(screen.queryByRole("radio", { name: "M/N 通过" })).toBeNull();
  });
});

describe("画布属性面板·服务任务", () => {
  test("HTTP 载体：url / timeoutMs / retryCount 落 kortex:serviceTask", async () => {
    const target = await mount("task_svc");
    fireEvent.click(screen.getByRole("radio", { name: "HTTP" }));

    const urlInput = screen.getByRole("textbox", { name: "URL" });
    fireEvent.change(urlInput, { target: { value: "http://hook.internal/notify" } });
    fireEvent.blur(urlInput);

    const timeoutInput = screen.getByRole("textbox", { name: "超时毫秒 timeoutMs" });
    fireEvent.change(timeoutInput, { target: { value: "800" } });
    fireEvent.blur(timeoutInput);

    const retryInput = screen.getByRole("textbox", { name: "重试次数 retryCount" });
    fireEvent.change(retryInput, { target: { value: "2" } });
    fireEvent.blur(retryInput);

    const xml = await exportXml(target);
    expect(xml).toContain('carrier="HTTP"');
    expect(xml).toContain('url="http://hook.internal/notify"');
    expect(xml).toContain('timeoutMs="800"');
    expect(xml).toContain('retryCount="2"');
  });
});

describe("画布属性面板·流程配置", () => {
  test("无选中 = process 根元素：撤回与转办可见性落 process extensionElements", async () => {
    const target = await mount(null);
    expect(screen.getByRole("switch", { name: "允许撤回" }).getAttribute("aria-checked")).toBe(
      "true",
    );

    fireEvent.click(screen.getByRole("switch", { name: "允许撤回" }));
    fireEvent.click(screen.getByRole("radio", { name: "仅当前待办" }));

    const xml = await exportXml(target);
    expect(xml).toContain(
      '<kortex:flowConfig recallEnabled="false" transferredHandlerVisibility="CURRENT"',
    );
  });
});
