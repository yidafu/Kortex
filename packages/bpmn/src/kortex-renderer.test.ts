import { describe, expect, test } from "vitest";
import { createKortexModeler, importXml, type Modeler } from "./modeler";
import { createKortexViewer, viewerImportXml } from "./viewer";
import { writeFlowCondition, type FlowElementLike } from "./flow-conditions";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";
import { STD_APPROVAL_XML } from "./fixtures/std-approval";

/**
 * tiny-svg 4 把 fill/stroke 等 CSS 属性落 inline style（原生 bpmn-js 渲染同层），
 * 颜色断言经 el.style.*（jsdom 规范化为 rgb 形态）；rx/transform 等几何量为属性。
 * jsdom 无样式表 → 颜色走 THEME_DEFAULTS 字面量（= K2 tokens 亮色锚）。
 */

/** 追加网关样例（装饰断言用；MINIMAL_PROCESS 覆盖事件/任务/连线） */
const GATEWAY_XML = `<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  id="Defs_gateway" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="gateway-flow" isExecutable="true">
    <bpmn:startEvent id="Start_1" name="开始" />
    <bpmn:exclusiveGateway id="GW_1" name="金额网关" />
    <bpmn:sequenceFlow id="Flow_1" sourceRef="Start_1" targetRef="GW_1" />
  </bpmn:process>
  <bpmndi:BPMNDiagram id="Diagram_1">
    <bpmndi:BPMNPlane id="Plane_1" bpmnElement="gateway-flow">
      <bpmndi:BPMNShape id="Start_1_di" bpmnElement="Start_1">
        <dc:Bounds x="152" y="102" width="36" height="36" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNShape id="GW_1_di" bpmnElement="GW_1">
        <dc:Bounds x="302" y="92" width="50" height="50" />
      </bpmndi:BPMNShape>
      <bpmndi:BPMNEdge id="Flow_1_di" bpmnElement="Flow_1">
        <di:waypoint x="188" y="120" />
        <di:waypoint x="302" y="117" />
      </bpmndi:BPMNEdge>
    </bpmndi:BPMNPlane>
  </bpmndi:BPMNDiagram>
</bpmn:definitions>`;

interface Registry {
  get(id: string): unknown;
  getGraphics(id: string): SVGGElement | undefined;
}

async function importAndGet(
  xml: string,
  id: string,
): Promise<{ modeler: Modeler; gfx: SVGGElement }> {
  const modeler = createKortexModeler();
  const { warnings } = await importXml(modeler, xml);
  expect(warnings).toEqual([]);
  const gfx = modeler.get<Registry>("elementRegistry", true).getGraphics(id);
  expect(gfx).toBeTruthy();
  return { modeler, gfx: gfx as SVGGElement };
}

describe("KortexRenderer（画布主题装饰）", () => {
  test("开始事件：绿圈 + 对勾装饰；外部标签灰", async () => {
    const { modeler, gfx } = await importAndGet(MINIMAL_PROCESS_XML, "Start_1");
    try {
      const circle = gfx.querySelector<SVGCircleElement>("circle");
      expect(circle?.style.stroke).toBe("rgb(23, 138, 76)");
      expect(circle?.style.fill).toBe("rgb(228, 246, 236)");
      expect(circle?.style.strokeWidth).toBe("2px");

      const check = [...gfx.querySelectorAll<SVGPathElement>("path")].at(-1);
      expect(check?.getAttribute("d")).toContain("l 4.8 6 l 10.8 -12");
      expect(check?.style.stroke).toBe("rgb(23, 138, 76)");

      const label = (
        modeler.get<Registry>("elementRegistry", true).getGraphics("Start_1_label") as SVGGElement
      ).querySelector<SVGTextElement>("text");
      expect(label?.style.fill).toBe("rgb(95, 107, 128)");
    } finally {
      modeler.destroy();
    }
  });

  test("结束事件：红圈 + 实心内点", async () => {
    const { modeler, gfx } = await importAndGet(MINIMAL_PROCESS_XML, "End_1");
    try {
      const circle = gfx.querySelector<SVGCircleElement>("circle");
      expect(circle?.style.stroke).toBe("rgb(199, 60, 60)");
      expect(circle?.style.fill).toBe("rgb(253, 236, 236)");
      const dots = gfx.querySelectorAll<SVGCircleElement>("circle");
      expect(dots.length).toBe(2);
      expect(dots[1]?.getAttribute("r")).toBe("7");
      expect(dots[1]?.style.fill).toBe("rgb(199, 60, 60)");
    } finally {
      modeler.destroy();
    }
  });

  test("任务卡：圆角白卡 + 标题上移 + 副标题（派生自 kortex 扩展）；类型图标移除", async () => {
    const { modeler, gfx } = await importAndGet(MINIMAL_PROCESS_XML, "Task_1");
    try {
      const rect = gfx.querySelector<SVGRectElement>("rect");
      expect(rect?.getAttribute("rx")).toBe("8");
      expect(rect?.style.stroke).toBe("rgb(226, 230, 238)");
      expect(rect?.style.fill).toBe("rgb(255, 255, 255)");

      const label = gfx.querySelector<SVGTextElement>("text:not(.kx-bpmn-subtitle)");
      expect(label?.getAttribute("transform")).toBe("translate(0, -8)");
      expect(label?.style.fill).toBe("rgb(29, 36, 52)");

      // 副标题 = 办理人规则键（fixture: rule-area-primary）· 表单·最新
      const subtitle = gfx.querySelector<SVGTextElement>(".kx-bpmn-subtitle");
      expect(subtitle?.textContent).toBe("👤 规则 rule-area-primary · 表单·最新");
      expect(subtitle?.style.fill).toBe("rgb(95, 107, 128)");

      // 用户任务人形图标（无 data-marker 的 path）已移除；类挂在内层 djs-visual 组
      const iconPaths = [...gfx.querySelectorAll<SVGPathElement>("path")].filter(
        (p) => !p.hasAttribute("data-marker"),
      );
      expect(iconPaths).toEqual([]);
      expect(gfx.querySelector(".kx-task-card")).toBeTruthy();
    } finally {
      modeler.destroy();
    }
  });

  test("网关：白底琥珀描边，排他 X 同色；连线灰 1.6 箭头随默认灰", async () => {
    const { modeler, gfx } = await importAndGet(GATEWAY_XML, "GW_1");
    try {
      const diamond = gfx.querySelector<SVGPolygonElement>("polygon");
      expect(diamond?.style.stroke).toBe("rgb(169, 106, 8)");
      expect(diamond?.style.fill).toBe("rgb(255, 255, 255)");
      const xGlyph = [...gfx.querySelectorAll<SVGPathElement>("path")].at(-1);
      expect(xGlyph?.style.fill).toBe("rgb(169, 106, 8)");

      // 可见主 path 为 djs-visual 直接子节点（querySelector("path") 会先命中 defs 内箭头）
      const flowGfx = modeler
        .get<Registry>("elementRegistry", true)
        .getGraphics("Flow_1") as SVGGElement;
      const flow = flowGfx.querySelector<SVGPathElement>(".djs-visual > path");
      expect(flow?.style.stroke).toBe("rgb(138, 147, 163)");
      expect(flow?.style.strokeWidth).toBe("1.6px");

      // 序列流箭头 marker（连接自身 defs 内）随 defaultStrokeColor 灰
      const markerPath = flowGfx.querySelector<SVGPathElement>("defs marker path");
      expect(markerPath?.style.fill).toBe("rgb(138, 147, 163)");
    } finally {
      modeler.destroy();
    }
  });

  test("getConnectionPath 返回非空 waypoint 路径（空串会令裁剪求交 parse 出 null，append/move/导出全炸）", async () => {
    const { modeler } = await importAndGet(GATEWAY_XML, "GW_1");
    try {
      const factory = modeler.get<{
        getConnectionPath(connection: { waypoints: Array<{ x: number; y: number }> }): string;
        getShapePath(shape: { x: number; y: number; width: number; height: number }): string;
      }>("graphicsFactory", true);
      const connectionPath = factory.getConnectionPath({
        waypoints: [
          { x: 188, y: 120 },
          { x: 302, y: 117 },
        ],
      });
      // DefaultRenderer 同款格式(componentsToPath):首点 M、后续 L(可被 svg 路径求交解析)
      expect(connectionPath).toMatch(/^M[\d.]+,[\d.]+L/);
      expect(connectionPath).toContain("L302,117");
      expect(connectionPath.length).toBeGreaterThan(4);
      // 形状路径走 BpmnRenderer(活动=圆角矩形)
      const shapePath = factory.getShapePath({ x: 302, y: 92, width: 50, height: 50 });
      expect(shapePath).toMatch(/^M[\d.]+,[\d.]+/);
    } finally {
      modeler.destroy();
    }
  });

  test("subtitleProvider 可覆盖派生副标题", async () => {
    const modeler = createKortexModeler({
      theme: { subtitleProvider: () => "👤 调度中心" },
    });
    try {
      await importXml(modeler, MINIMAL_PROCESS_XML);
      const gfx = modeler
        .get<Registry>("elementRegistry", true)
        .getGraphics("Task_1") as SVGGElement;
      expect(gfx.querySelector<SVGTextElement>(".kx-bpmn-subtitle")?.textContent).toBe(
        "👤 调度中心",
      );
    } finally {
      modeler.destroy();
    }
  });
});

/**
 * 连线条件装饰（std-approval 样本）：条件流画布摘要 + 网关源菱形角标。
 * 几何锚点 = 最长段中点沿法向偏移：flow_gw_approved 折线 445,163 → 445,120 → 540,120，
 * 最长段 (445,120)-(540,120) 中点 (492.5,120)，法向朝下，有连线名「通过」再让一行（+26+3）。
 */
describe("KortexRenderer 连线条件装饰", () => {
  test("网关条件出线：摘要文本（超 28 字截断）落最长段下方，源侧补菱形角标，装饰不吃点击", async () => {
    const modeler = createKortexModeler();
    try {
      const { warnings } = await importXml(modeler, STD_APPROVAL_XML);
      expect(warnings).toEqual([]);
      const gfx = modeler
        .get<Registry>("elementRegistry", true)
        .getGraphics("flow_gw_approved") as SVGGElement;

      const cond = gfx.querySelector<SVGTextElement>(".kx-bpmn-cond");
      expect(cond?.textContent).toBe("${task.votes[0] == 'APPROVE…");
      expect(cond?.getAttribute("x")).toBe("492.5");
      expect(cond?.getAttribute("y")).toBe("149");
      expect(cond?.style.fill).toBe("rgb(95, 107, 128)");
      expect(cond?.style.fontSize).toBe("9.5px");
      // 装饰节点必须让开连线的点击热区（pointer-events 走原生属性，非 inline style）
      expect(cond?.getAttribute("pointer-events")).toBe("none");

      const mark = gfx.querySelector<SVGPathElement>(".kx-bpmn-cond-mark");
      expect(mark?.getAttribute("d")).toBe("M 445 157.5 l 5.5 5.5 l -5.5 5.5 l -5.5 -5.5 z");
      expect(mark?.getAttribute("pointer-events")).toBe("none");
    } finally {
      modeler.destroy();
    }
  });

  test("无条件出边（网关默认流）不画摘要也不画角标", async () => {
    const modeler = createKortexModeler();
    try {
      const { warnings } = await importXml(modeler, STD_APPROVAL_XML);
      expect(warnings).toEqual([]);
      const gfx = modeler
        .get<Registry>("elementRegistry", true)
        .getGraphics("flow_gw_rejected") as SVGGElement;
      expect(gfx.querySelector(".kx-bpmn-cond")).toBeNull();
      expect(gfx.querySelector(".kx-bpmn-cond-mark")).toBeNull();
    } finally {
      modeler.destroy();
    }
  });

  test("写条件后重绘：摘要与角标随命令栈更新；清空条件即摘除（不留空摘要）", async () => {
    const modeler = createKortexModeler();
    try {
      const { warnings } = await importXml(modeler, STD_APPROVAL_XML);
      expect(warnings).toEqual([]);
      const registry = modeler.get<Registry>("elementRegistry", true);
      const flow = registry.get("flow_gw_rejected") as unknown as FlowElementLike;

      writeFlowCondition(modeler, flow, "${form.amount > 1000}");
      let gfx = registry.getGraphics("flow_gw_rejected") as SVGGElement;
      expect(gfx.querySelectorAll(".kx-bpmn-cond")).toHaveLength(1);
      expect(gfx.querySelector<SVGTextElement>(".kx-bpmn-cond")?.textContent).toBe(
        "${form.amount > 1000}",
      );
      expect(gfx.querySelector(".kx-bpmn-cond-mark")).toBeTruthy();

      writeFlowCondition(modeler, flow, "");
      gfx = registry.getGraphics("flow_gw_rejected") as SVGGElement;
      expect(gfx.querySelector(".kx-bpmn-cond")).toBeNull();
      expect(gfx.querySelector(".kx-bpmn-cond-mark")).toBeNull();
    } finally {
      modeler.destroy();
    }
  });

  test("只读查看器同源：同一 XML 出同一份摘要（读面与编辑面装饰不分叉）", async () => {
    const host = document.createElement("div");
    document.body.append(host);
    const viewer = createKortexViewer({ container: host });
    try {
      const { warnings } = await viewerImportXml(viewer, STD_APPROVAL_XML);
      expect(warnings).toEqual([]);
      const gfx = viewer
        .get<Registry>("elementRegistry", true)
        .getGraphics("flow_gw_approved") as SVGGElement;
      expect(gfx.querySelector<SVGTextElement>(".kx-bpmn-cond")?.textContent).toBe(
        "${task.votes[0] == 'APPROVE…",
      );
    } finally {
      viewer.destroy();
      host.remove();
    }
  });
});
