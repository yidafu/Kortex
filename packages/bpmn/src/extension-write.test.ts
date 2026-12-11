import { describe, expect, test } from "vitest";
import { readKortexExtension, readKortexExtensions } from "./kortex-extensions";
import { createKortexModeler, importXml } from "./modeler";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";
import { removeKortexExtension, writeKortexExtension } from "./extension-write";

interface RegistryElement {
  businessObject: NonNullable<Parameters<typeof readKortexExtension>[0]>;
}

/** 扩展元素写入助手 golden：upsert / 移除均经 modeling.updateProperties 落盘并可导出回读 */
describe("extension-write（kortex: 扩展写入助手）", () => {
  test("writeKortexExtension upsert：新写与覆盖同型元素，导出 XML 含新值", async () => {
    const modeler = createKortexModeler();
    try {
      await importXml(modeler, MINIMAL_PROCESS_XML);
      const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
      const element = registry.get("Task_1");
      if (!element?.businessObject) throw new Error("Task_1 未注册");

      // 覆盖：Assignee 已存在 → 替换为角色指定
      writeKortexExtension(modeler, element, "kortex:Assignee", {
        ruleKey: "rule-workload-backup",
        fixedUsers: "",
        role: "SUPERVISOR",
        expression: "",
      });
      expect(readKortexExtension(element.businessObject, "kortex:Assignee")).toMatchObject({
        ruleKey: "rule-workload-backup",
        role: "SUPERVISOR",
      });

      // 新增：Approval 节点级不存在 → 追加（元素数不重复）
      writeKortexExtension(modeler, element, "kortex:Approval", { policy: "ANY" });
      const values = readKortexExtensions(element.businessObject);
      expect(values.filter((v) => v.$type === "kortex:Approval")).toHaveLength(1);

      const exported = await modeler.saveXML({ format: false });
      expect(exported.xml).toContain('ruleKey="rule-workload-backup"');
      expect(exported.xml).toContain('policy="ANY"');
    } finally {
      modeler.destroy();
    }
  });

  test("process 根元素：flowConfig upsert 落 process extensionElements 并往返保真", async () => {
    const modeler = createKortexModeler();
    try {
      await importXml(modeler, MINIMAL_PROCESS_XML);
      const root = modeler
        .get<{ getRootElement(): RegistryElement }>("canvas", true)
        .getRootElement();
      if (!root?.businessObject) throw new Error("process 根元素未就绪");

      writeKortexExtension(modeler, root, "kortex:FlowConfig", {
        recallEnabled: false,
        transferredHandlerVisibility: "CURRENT",
      });
      expect(readKortexExtension(root.businessObject, "kortex:FlowConfig")).toMatchObject({
        recallEnabled: false,
        transferredHandlerVisibility: "CURRENT",
      });

      const exported = await modeler.saveXML({ format: false });
      const xml = exported.xml ?? "";
      expect(xml).toContain(
        '<kortex:flowConfig recallEnabled="false" transferredHandlerVisibility="CURRENT"',
      );
      // process 级扩展至多一份（upsert 不重复追加）
      expect(xml.match(/<kortex:flowConfig/g) ?? []).toHaveLength(1);
    } finally {
      modeler.destroy();
    }
  });

  test("removeKortexExtension：按型摘除，其余扩展保留；清空后容器一并移除", async () => {
    const modeler = createKortexModeler();
    try {
      await importXml(modeler, MINIMAL_PROCESS_XML);
      const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
      const element = registry.get("Task_1");
      if (!element?.businessObject) throw new Error("Task_1 未注册");

      removeKortexExtension(modeler, element, "kortex:Assignee");
      expect(readKortexExtension(element.businessObject, "kortex:Assignee")).toBeUndefined();
      // 其余扩展元素不受影响
      expect(readKortexExtension(element.businessObject, "kortex:FormBinding")).toBeTruthy();

      // 逐个清空后 extensionElements 容器移除
      for (const type of [
        "kortex:FormBinding",
        "kortex:Approval",
        "kortex:TimeoutAction",
        "kortex:MessageRuleKeys",
        "kortex:Operations",
        "kortex:Dispatch",
      ]) {
        removeKortexExtension(modeler, element, type);
      }
      expect(element.businessObject.extensionElements).toBeUndefined();
    } finally {
      modeler.destroy();
    }
  });
});
