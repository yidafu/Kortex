import { describe, expect, test } from "vitest";
import {
  applyFlowBranchKind,
  declarationIndexOf,
  isDefaultFlow,
  isExclusiveGateway,
  outgoingFlows,
  readDefaultFlowId,
  readFlowCondition,
  readFlowName,
  resolveFlowTarget,
  setDefaultFlow,
  writeFlowCondition,
  writeFlowName,
  type FlowElementLike,
} from "./flow-conditions";
import { createKortexModeler, exportXml, importXml, type Modeler } from "./modeler";
import { STD_APPROVAL_XML } from "./fixtures/std-approval";

/**
 * 连线条件表达式 golden：读写全经建模器命令栈（可撤销 + 标脏），导出 XML 形状与语料同形
 * （`xsi:type="bpmn:tFormalExpression"`、不写 language）；默认流写 `exclusiveGateway@default`。
 * 样本 = std-approval（网关两条出边：通过带条件、驳回是默认流）。
 */

interface Registry {
  get(id: string): FlowElementLike | undefined;
}

interface CommandStack {
  undo(): void;
}

function elementOf(modeler: Modeler, id: string): FlowElementLike {
  const element = modeler.get<Registry>("elementRegistry", true).get(id);
  if (element === undefined) throw new Error(`${id} 未注册`);
  return element;
}

async function withDiagram(work: (modeler: Modeler) => Promise<void> | void): Promise<void> {
  const modeler = createKortexModeler();
  try {
    const { warnings } = await importXml(modeler, STD_APPROVAL_XML);
    expect(warnings).toEqual([]);
    await work(modeler);
  } finally {
    modeler.destroy();
  }
}

describe("flow-conditions（连线条件表达式读写）", () => {
  test("读回显：条件正文 / 默认流 / 声明序 / 出线集合", () =>
    withDiagram((modeler) => {
      const approved = elementOf(modeler, "flow_gw_approved");
      expect(readFlowCondition(approved.businessObject)).toBe("${task.votes[0] == 'APPROVE'}");
      expect(readFlowName(approved.businessObject)).toBe("通过");

      const gateway = elementOf(modeler, "gw");
      expect(isExclusiveGateway(gateway)).toBe(true);
      expect(readDefaultFlowId(gateway.businessObject)).toBe("flow_gw_rejected");
      expect(isDefaultFlow(gateway.businessObject, approved.businessObject)).toBe(false);
      expect(
        isDefaultFlow(
          gateway.businessObject,
          elementOf(modeler, "flow_gw_rejected").businessObject,
        ),
      ).toBe(true);
      // 非排他网关（开始事件）源无从谈默认流
      const start = elementOf(modeler, "start");
      expect(
        isDefaultFlow(
          start.businessObject,
          elementOf(modeler, "flow_start_approve").businessObject,
        ),
      ).toBe(false);

      // 出线集合 + 声明序（= 引擎求值序，取 flowElements 数组序；非网关出边也占位）
      expect(outgoingFlows(gateway).map((flow) => flow.id)).toEqual([
        "flow_gw_approved",
        "flow_gw_rejected",
      ]);
      expect(declarationIndexOf(elementOf(modeler, "flow_start_approve"))).toBe(0);
      expect(declarationIndexOf(approved)).toBe(2);
      expect(declarationIndexOf(elementOf(modeler, "flow_gw_rejected"))).toBe(3);
    }));

  test("点选连线名（label 元素）归一到连线本体", () =>
    withDiagram((modeler) => {
      const label = elementOf(modeler, "flow_gw_approved_label");
      const target = resolveFlowTarget(label);
      expect(target.id).toBe("flow_gw_approved");
      expect(target).not.toBe(label);
    }));

  test("写条件：形状与语料同形（xsi:type=tFormalExpression、无 language）；空体整体摘除", async () =>
    await withDiagram(async (modeler) => {
      const flow = elementOf(modeler, "flow_gw_rejected");
      writeFlowCondition(modeler, flow, "  ${form.amount > 1000 && task.votes[0] == 'REJECT'}  ");
      let xml = await exportXml(modeler);
      expect(xml).toContain(
        "<bpmn:conditionExpression xsi:type=\"bpmn:tFormalExpression\">${form.amount &gt; 1000 &amp;&amp; task.votes[0] == 'REJECT'}</bpmn:conditionExpression>",
      );
      // 不写 language：缺省即 uel，写非 uel 会被发布档 V4_LANGUAGE 拦
      expect(xml).not.toContain("language=");

      // 清空 = 摘除元素（不留 <conditionExpression/> 空壳）；两条带条件的边都清才见全局空
      writeFlowCondition(modeler, flow, "   ");
      writeFlowCondition(modeler, elementOf(modeler, "flow_gw_approved"), "");
      xml = await exportXml(modeler);
      expect(xml).not.toContain("conditionExpression");
    }));

  test("连线名写入经命令栈级联外部标签；撤销回到原名", async () =>
    await withDiagram(async (modeler) => {
      const flow = elementOf(modeler, "flow_start_approve");
      const registry = modeler.get<Registry>("elementRegistry", true);
      // 无名连线不建外部标签（UpdateLabelHandler 只在正文非空时建 `<boId>_label`）
      expect(registry.get("flow_start_approve_label")).toBeUndefined();

      writeFlowName(modeler, flow, "提交");
      expect(registry.get("flow_start_approve_label")).toBeDefined();
      expect(await exportXml(modeler)).toContain('name="提交"');

      modeler.get<CommandStack>("commandStack", true).undo();
      expect(readFlowName(flow.businessObject)).toBe("");
    }));

  test("默认流写入与撤销：default 属性随命令栈回退", async () =>
    await withDiagram(async (modeler) => {
      const gateway = elementOf(modeler, "gw");
      const approved = elementOf(modeler, "flow_gw_approved");
      setDefaultFlow(modeler, gateway, approved);
      expect(readDefaultFlowId(gateway.businessObject)).toBe("flow_gw_approved");
      expect(await exportXml(modeler)).toContain('default="flow_gw_approved"');

      modeler.get<CommandStack>("commandStack", true).undo();
      expect(readDefaultFlowId(gateway.businessObject)).toBe("flow_gw_rejected");
    }));

  test("形态切换 = 条件⇄默认互斥（设默认清条件、切条件摘默认）", async () =>
    await withDiagram(async (modeler) => {
      const gateway = elementOf(modeler, "gw");
      const approved = elementOf(modeler, "flow_gw_approved");
      applyFlowBranchKind(modeler, approved, "default");
      expect(readDefaultFlowId(gateway.businessObject)).toBe("flow_gw_approved");
      expect(readFlowCondition(approved.businessObject)).toBe("");
      let xml = await exportXml(modeler);
      expect(xml).toContain('default="flow_gw_approved"');
      expect(xml).not.toContain("conditionExpression");

      applyFlowBranchKind(modeler, approved, "condition");
      expect(readDefaultFlowId(gateway.businessObject)).toBeNull();
      xml = await exportXml(modeler);
      expect(xml).not.toContain('default="');
    }));

  test("非网关源连线不可设默认流（条件仍可写：语法保留，不参与路由）", () =>
    withDiagram((modeler) => {
      const flow = elementOf(modeler, "flow_start_approve");
      applyFlowBranchKind(modeler, flow, "default");
      writeFlowCondition(modeler, flow, "${env.actor == 'demo-alice'}");
      expect(readFlowCondition(flow.businessObject)).toBe("${env.actor == 'demo-alice'}");
      expect(readDefaultFlowId(elementOf(modeler, "start").businessObject)).toBeNull();
    }));
});
