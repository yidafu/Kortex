import { describe, expect, test } from "vitest";
import {
  readElementDocumentation,
  readElementId,
  readElementName,
  writeElementDocumentation,
  writeElementName,
} from "./basic-properties";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";
import { createKortexModeler, importXml } from "./modeler";

interface RegistryElement {
  id: string;
  businessObject: Parameters<typeof readElementName>[0];
}

/** 标准 BPMN 属性写通道 golden：name 属性 / documentation 子元素往返保真，清空不落脏壳 */
describe("basic-properties（name / documentation 读写助手）", () => {
  async function setup() {
    const modeler = createKortexModeler();
    await importXml(modeler, MINIMAL_PROCESS_XML);
    const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
    return { modeler, registry };
  }

  test("图元名读写：改名导出保真，清空摘除 name 属性", async () => {
    const { modeler, registry } = await setup();
    try {
      const task = registry.get("Task_1");
      expect(readElementId(task.businessObject)).toBe("Task_1");
      expect(readElementName(task.businessObject)).toBe("派单确认");

      writeElementName(modeler, task, "  现场核实  ");
      expect(readElementName(task.businessObject)).toBe("现场核实");
      const renamed = await modeler.saveXML({ format: false });
      expect(renamed.xml).toContain('name="现场核实"');
      expect(renamed.xml).not.toContain('name="派单确认"');

      writeElementName(modeler, task, "");
      expect(readElementName(task.businessObject)).toBe("");
      const cleared = await modeler.saveXML({ format: false });
      expect(cleared.xml).toMatch(/<bpmn:userTask id="Task_1"(?! name=)/);
    } finally {
      modeler.destroy();
    }
  });

  test("文档读写：新建 documentation 子元素，改首段与清空均不留空壳", async () => {
    const { modeler, registry } = await setup();
    try {
      const task = registry.get("Task_1");
      expect(readElementDocumentation(task.businessObject)).toBe("");

      writeElementDocumentation(modeler, task, "现场确认后再派单");
      expect(readElementDocumentation(task.businessObject)).toBe("现场确认后再派单");
      const created = await modeler.saveXML({ format: false });
      expect(created.xml).toContain("<bpmn:documentation>现场确认后再派单</bpmn:documentation>");

      writeElementDocumentation(modeler, task, "改为复核后派单");
      const updated = await modeler.saveXML({ format: false });
      expect(updated.xml).toContain("<bpmn:documentation>改为复核后派单</bpmn:documentation>");
      expect(updated.xml).not.toContain("现场确认后再派单");

      writeElementDocumentation(modeler, task, "");
      expect(readElementDocumentation(task.businessObject)).toBe("");
      const cleared = await modeler.saveXML({ format: false });
      expect(cleared.xml).not.toContain("<bpmn:documentation");
    } finally {
      modeler.destroy();
    }
  });

  test("流程根元素（process）：name / documentation 经同一助手写入并往返", async () => {
    const { modeler } = await setup();
    try {
      const root = modeler
        .get<{ getRootElement(): RegistryElement }>("canvas", true)
        .getRootElement();
      writeElementName(modeler, root, "故障报修流程");
      writeElementDocumentation(modeler, root, "流程级说明");

      const exported = await modeler.saveXML({ format: false });
      expect(exported.xml).toContain('process id="fault-repair" name="故障报修流程"');
      expect(exported.xml).toContain("<bpmn:documentation>流程级说明</bpmn:documentation>");
    } finally {
      modeler.destroy();
    }
  });
});
