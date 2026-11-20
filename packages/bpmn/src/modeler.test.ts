import { describe, expect, test } from "vitest";
import { readFileSync } from "node:fs";
import { KORTEX_PREFIX } from "./descriptor";
import { readKortexExtension, readKortexExtensions } from "./kortex-extensions";
import { createKortexModeler, exportXml, importXml } from "./modeler";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";
import { STD_APPROVAL_XML } from "./fixtures/std-approval";

/** V17 dev 种子原文（真资产直读——往返验证不对齐副本；路径 = 仓库根相对本测试文件） */
const SEED_PATH = new URL(
  "../../../kortex-app/src/main/resources/seed/flow/std-approval.bpmn.xml",
  import.meta.url,
);
function seedApprovalXml(): string | null {
  try {
    return readFileSync(SEED_PATH, "utf8");
  } catch {
    return null; // 单测环境缺种子文件（如包被独立检出）时降级 fixture，不误报
  }
}

interface RegistryElement {
  businessObject: {
    extensionElements?: { values?: unknown[] } | undefined;
    [key: string]: unknown;
  };
}

/** M0 兼容装载验证：rolldown（oxc）× bpmn-js 18 × kortex moddle 描述符（K2 族） */
describe("createKortexModeler", () => {
  test("注册 kortex moddle 扩展描述符", () => {
    const modeler = createKortexModeler();
    try {
      const moddle = modeler.get<{ getType(name: string): unknown }>("moddle", true);
      expect(moddle.getType(`${KORTEX_PREFIX}:FormBinding`)).toBeTruthy();
      expect(moddle.getType(`${KORTEX_PREFIX}:FlowConfig`)).toBeTruthy();
    } finally {
      modeler.destroy();
    }
  });

  test("导入样例 XML → 导出保留 kortex 扩展属性；扩展值可经 elementRegistry 读出", async () => {
    const modeler = createKortexModeler();
    try {
      const { warnings } = await importXml(modeler, MINIMAL_PROCESS_XML);
      expect(warnings).toEqual([]);

      const exported = await exportXml(modeler);
      expect(exported).toContain("kortex:formBinding");
      expect(exported).toContain('formKey="fault-report"');
      expect(exported).toContain("kortex:assignee");

      const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
      const businessObject = registry.get("Task_1").businessObject;

      const binding = readKortexExtension(businessObject, "kortex:FormBinding");
      expect(binding?.formKey).toBe("fault-report");
      expect(binding?.versionPolicy).toBe("FOLLOW_LATEST");

      const all = readKortexExtensions(businessObject).map((value) => value.$type);
      expect(all).toEqual(
        expect.arrayContaining([
          "kortex:FormBinding",
          "kortex:Assignee",
          "kortex:Operations",
          "kortex:Dispatch",
        ]),
      );
    } finally {
      modeler.destroy();
    }
  });
});

/** std-approval 往返（V17 dev 种子样本）：加载 → 导出 → 重导入 → 扩展族保真 */
describe("std-approval 往返（验收样本）", () => {
  test("V17 种子原文直读：加载 → 导出 → 重导入零警告，扩展族端到端保真（真资产非副本）", async () => {
    const seedXml = seedApprovalXml();
    if (seedXml === null) {
      // 种子文件缺席（独立检出等）→ 跳过真资产臂，fixture 臂仍覆盖（expect 不会误红）
      expect(STD_APPROVAL_XML).toContain("std-approval");
      return;
    }
    const modeler = createKortexModeler();
    try {
      const { warnings } = await importXml(modeler, seedXml);
      expect(warnings).toEqual([]);
      const exported = await exportXml(modeler);
      expect(exported).toContain('process id="std-approval"');
      expect(exported).toContain('isExecutable="true"');
      expect(exported).toContain('formKey="seed-approval-sheet"');
      expect(exported).toContain('blocks="apply-info,approval-opinion"');
      expect(exported).toContain('editableBlocks="approval-opinion"');
      expect(exported).toContain('fixedUsers="demo-alice"');
      expect(exported).toContain('rejectEnabled="false"');
      expect(exported).toContain('transferEnabled="false"');
      expect(exported).toContain("${task.votes[0] == 'APPROVE'}");

      // 导出 XML 重导入（二次往返）：零警告 + 注册表回读扩展值
      const second = createKortexModeler();
      try {
        const reimport = await importXml(second, exported);
        expect(reimport.warnings).toEqual([]);
        const registry = second.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
        const approve = registry.get("approve").businessObject;
        expect(readKortexExtension(approve, "kortex:FormBinding")).toMatchObject({
          formKey: "seed-approval-sheet",
          versionPolicy: "FOLLOW_LATEST",
        });
        expect(readKortexExtension(approve, "kortex:Assignee")).toMatchObject({
          fixedUsers: "demo-alice",
        });
        expect(readKortexExtension(approve, "kortex:Operations")).toMatchObject({
          rejectEnabled: false,
          transferEnabled: false,
        });
        const canvas = second.get<{ getRootElement(): { type?: string } }>("canvas", true);
        expect(canvas.getRootElement().type).toBe("bpmn:Process");
      } finally {
        second.destroy();
      }
    } finally {
      modeler.destroy();
    }
  });

  test("加载 → 导出保留 isExecutable/formBinding/assignee/operations 关键形态（fixture 臂）", async () => {
    const modeler = createKortexModeler();
    try {
      const { warnings } = await importXml(modeler, STD_APPROVAL_XML);
      expect(warnings).toEqual([]);

      const exported = await exportXml(modeler);
      expect(exported).toContain('isExecutable="true"');
      expect(exported).toContain('formKey="seed-approval-sheet"');
      expect(exported).toContain('blocks="apply-info,approval-opinion"');
      expect(exported).toContain('editableBlocks="approval-opinion"');
      expect(exported).toContain('fixedUsers="demo-alice"');
      expect(exported).toContain('rejectEnabled="false"');
      expect(exported).toContain('transferEnabled="false"');
      expect(exported).toContain("${task.votes[0] == 'APPROVE'}");
    } finally {
      modeler.destroy();
    }
  });

  test("导出 XML 重导入零警告（二次往返稳定态）+ 节点图形完整", async () => {
    const modeler = createKortexModeler();
    try {
      await importXml(modeler, STD_APPROVAL_XML);
      const once = await exportXml(modeler);

      const second = createKortexModeler();
      try {
        const { warnings } = await importXml(second, once);
        expect(warnings).toEqual([]);

        const registry = second.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
        const approve = registry.get("approve").businessObject;
        expect(readKortexExtension(approve, "kortex:FormBinding")).toMatchObject({
          formKey: "seed-approval-sheet",
          versionPolicy: "FOLLOW_LATEST",
        });
        const start = registry.get("start").businessObject;
        expect(readKortexExtension(start, "kortex:FormBinding")).toMatchObject({
          blocks: "apply-info",
        });
        const canvas = second.get<{
          getRootElement(): { type?: string; id?: string };
        }>("canvas", true);
        expect(canvas.getRootElement().type).toBe("bpmn:Process");

        const again = await exportXml(second);
        // 二次导出幂等：关键键集不再漂移（moddle 缺省值补写属形态噪声，键值断言为准）
        expect(again).toContain('fixedUsers="demo-alice"');
        expect(again).toContain('editableBlocks="approval-opinion"');
      } finally {
        second.destroy();
      }
    } finally {
      modeler.destroy();
    }
  });
});
