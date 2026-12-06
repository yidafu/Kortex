import { describe, expect, test } from "vitest";
import { KORTEX_NAMESPACE_URI, KORTEX_PREFIX, KortexModdleDescriptor } from "./descriptor";
import { readKortexExtension, readKortexExtensions } from "./kortex-extensions";
import { createKortexModeler, exportXml, importXml } from "./modeler";
import { MINIMAL_PROCESS_XML } from "./fixtures/minimal-process";

interface RegistryElement {
  businessObject: {
    extensionElements?: { values?: unknown[] } | undefined;
    [key: string]: unknown;
  };
}

/**
 * K2 moddle 描述符契约：tagAlias 映射标签须与 kortex-flow-compiler BpmnParser
 * family 白名单逐一同构（漂移即 SUBSET_ELEMENT 拦发布）。
 */
describe("KortexModdleDescriptor（K2 扩展族）", () => {
  test("命名空间与前缀对齐后端编译器 NS_KORTEX", () => {
    expect(KORTEX_NAMESPACE_URI).toBe("http://kortex.dev/bpmn");
    expect(KORTEX_PREFIX).toBe("kortex");
    expect(KortexModdleDescriptor.uri).toBe(KORTEX_NAMESPACE_URI);
    expect(KortexModdleDescriptor.prefix).toBe(KORTEX_PREFIX);
  });

  test("type 名 → tag 映射与编译器 family 白名单同构（tagAlias lowerCase = 首字母小写）", () => {
    const modeler = createKortexModeler();
    try {
      const moddle = modeler.get<{ getType(name: string): unknown }>("moddle", true);
      for (const family of [
        "FormBinding",
        "Assignee",
        "Approval",
        "TimeoutAction",
        "MessageRuleKeys",
        "Operations",
        "Dispatch",
        "ServiceTask",
        "FlowConfig",
      ]) {
        expect(moddle.getType(`${KORTEX_PREFIX}:${family}`)).toBeTruthy();
      }
    } finally {
      modeler.destroy();
    }
  });

  test("导入全族样例 → 导出保留全部 kortex: 扩展（往返一致性）", async () => {
    const modeler = createKortexModeler();
    try {
      const { warnings } = await importXml(modeler, MINIMAL_PROCESS_XML);
      expect(warnings).toEqual([]);

      const exported = await exportXml(modeler);
      expect(exported).toContain("kortex:formBinding");
      expect(exported).toContain('formKey="fault-report"');
      expect(exported).toContain("kortex:assignee");
      expect(exported).toContain("kortex:approval");
      expect(exported).toContain("kortex:timeoutAction");
      expect(exported).toContain("kortex:messageRuleKeys");
      expect(exported).toContain("kortex:operations");
      expect(exported).toContain("kortex:dispatch");
      expect(exported).toContain("kortex:serviceTask");
      expect(exported).toContain("kortex:flowConfig");

      const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);

      // 发起节点 formBinding（FIXED 策略 + fixedVersion 整数）
      const startBo = registry.get("Start_1").businessObject;
      const startBinding = readKortexExtension(startBo, "kortex:FormBinding");
      expect(startBinding?.formKey).toBe("fault-report");
      expect(startBinding?.versionPolicy).toBe("FIXED");
      expect(startBinding?.fixedVersion).toBe(2);

      // 用户任务全族扩展可经 elementRegistry 读出
      const businessObject = registry.get("Task_1").businessObject;
      const binding = readKortexExtension(businessObject, "kortex:FormBinding");
      expect(binding?.blocks).toBe("apply-info,approval-opinion");
      expect(binding?.editableBlocks).toBe("approval-opinion");
      const assignee = readKortexExtension(businessObject, "kortex:Assignee");
      expect(assignee?.fixedUsers).toBe("wang-wei,zhao-liu");
      expect(assignee?.role).toBe("HANDLER");
      const operations = readKortexExtension(businessObject, "kortex:Operations");
      expect(operations?.rejectEnabled).toBe(false);
      expect(operations?.rejectMode).toBe("TERMINATE");

      const all = readKortexExtensions(businessObject).map((value) => value.$type);
      expect(all).toEqual(
        expect.arrayContaining([
          "kortex:FormBinding",
          "kortex:Assignee",
          "kortex:Approval",
          "kortex:TimeoutAction",
          "kortex:MessageRuleKeys",
          "kortex:Operations",
          "kortex:Dispatch",
        ]),
      );

      // T1 serviceTask 全属性往返（HTTP 载体样例——moddle Integer 属性还原为 number）
      const serviceBo = registry.get("ServiceTask_1").businessObject;
      const st = readKortexExtension(serviceBo, "kortex:ServiceTask");
      expect(st?.carrier).toBe("HTTP");
      expect(st?.url).toBe("http://hook.internal/notify");
      expect(st?.method).toBe("PUT");
      expect(st?.timeoutMs).toBe(800);
      expect(st?.retryCount).toBe(2);
      expect(st?.failureMode).toBe("CONTINUE");
    } finally {
      modeler.destroy();
    }
  });

  test("dispatch DSL JSON 元素文本随往返保留（isBody 载体——编译器零承载放行）", async () => {
    const modeler = createKortexModeler();
    try {
      await importXml(modeler, MINIMAL_PROCESS_XML);
      const registry = modeler.get<{ get(id: string): RegistryElement }>("elementRegistry", true);
      const dispatch = readKortexExtension(
        registry.get("Task_1").businessObject,
        "kortex:Dispatch",
      );
      expect(typeof dispatch?.body).toBe("string");
      const spec = JSON.parse(String(dispatch?.body)) as { steps?: unknown[] };
      expect(Array.isArray(spec.steps)).toBe(true);
    } finally {
      modeler.destroy();
    }
  });
});
