// 会话推导单测（R14 §2-11-1 资产态步骤 + §2-11-4 向导当前就绪口径——流程步随 packages/bpmn 批插回为五步）
import { describe, expect, it } from "vitest";
import {
  deriveBaseSteps,
  leafCountOf,
  wizardFocusKey,
  wizardReadyThrough,
  type ModelingAssets,
} from "./session";

const full: ModelingAssets = {
  hasType: true,
  typeEnabled: true,
  hasPrefix: true,
  hasForm: true,
  schemaReady: true,
  publishedVersion: 2,
  fieldsCount: 5,
  leafTotal: 4,
  leafBound: 4,
  hasFlowProcess: true,
};

describe("deriveBaseSteps——资产态五步（流程步④插回）", () => {
  it("全资产就绪——五步全 done 无提示", () => {
    const steps = deriveBaseSteps(full);
    expect(steps.map((step) => step.state)).toEqual(["done", "done", "done", "done", "done"]);
    expect(steps.every((step) => step.hintKey === undefined)).toBe(true);
  });

  it("未绑定表单——type todo、table/form/flow blocked、release blocked", () => {
    const steps = deriveBaseSteps({
      ...full,
      hasForm: false,
      schemaReady: false,
      publishedVersion: 0,
      fieldsCount: 0,
      leafTotal: 0,
      leafBound: 0,
      hasFlowProcess: false,
    });
    expect(steps.map((step) => step.state)).toEqual([
      "todo",
      "blocked",
      "blocked",
      "blocked",
      "blocked",
    ]);
    expect(steps[0]?.hintKey).toBe("modeling.hintType");
    expect(steps[1]?.hintKey).toBe("modeling.hintNoForm");
    expect(steps[3]?.hintKey).toBe("modeling.hintNoForm");
  });

  it("表结构未就绪——form 被②阻塞（建表先行）", () => {
    const steps = deriveBaseSteps({ ...full, schemaReady: false, publishedVersion: 0 });
    expect(steps[1]?.state).toBe("todo");
    expect(steps[2]?.state).toBe("blocked");
    expect(steps[2]?.hintKey).toBe("modeling.hintFormTable");
  });

  it("类型缺席——type blocked", () => {
    const steps = deriveBaseSteps({ ...full, hasType: false });
    expect(steps[0]?.state).toBe("blocked");
  });

  it("前缀缺失——type todo（类型卡四条件未齐）、release 因依赖未齐 blocked", () => {
    const steps = deriveBaseSteps({ ...full, hasPrefix: false });
    expect(steps[0]?.state).toBe("todo");
    expect(steps[4]?.state).toBe("blocked");
  });

  it("流程定义未绑定——flow todo + 行动提示（表单在场即不 blocked）", () => {
    const steps = deriveBaseSteps({ ...full, hasFlowProcess: false });
    expect(steps[3]?.state).toBe("todo");
    expect(steps[3]?.hintKey).toBe("modeling.hintFlow");
    expect(steps[4]?.state).toBe("todo");
  });
});

describe("wizardReadyThrough——当前就绪口径（R14-j，五段）", () => {
  it("全就绪——连续解锁到发布就绪步（4）", () => {
    expect(wizardReadyThrough(full)).toBe(4);
    expect(wizardFocusKey(full)).toBe("release");
  });

  it("类型未绑表单——-1（仅行动步 0 解锁）", () => {
    const a = {
      ...full,
      hasForm: false,
      schemaReady: false,
      publishedVersion: 0,
      fieldsCount: 0,
      leafTotal: 0,
      leafBound: 0,
      hasFlowProcess: false,
    };
    expect(wizardReadyThrough(a)).toBe(-1);
    expect(wizardFocusKey(a)).toBe("type");
  });

  it("表结构就绪、表单未发布但草稿绑定完备——③当前就绪近似通过，流程已绑 → 4", () => {
    const a = { ...full, publishedVersion: 0, leafBound: 4 };
    expect(wizardReadyThrough(a)).toBe(4);
  });

  it("表结构就绪、草稿绑定不完备——卡在表单步", () => {
    const a = { ...full, publishedVersion: 0, leafBound: 2 };
    expect(wizardReadyThrough(a)).toBe(1);
    expect(wizardFocusKey(a)).toBe("form");
  });

  it("表单就绪、流程定义未绑——卡在流程步（2）", () => {
    const a = { ...full, hasFlowProcess: false };
    expect(wizardReadyThrough(a)).toBe(2);
    expect(wizardFocusKey(a)).toBe("flow");
  });

  it("从未发布且零字段——绑定完备近似不成立", () => {
    const a = { ...full, publishedVersion: 0, fieldsCount: 0, leafTotal: 0, leafBound: 0 };
    expect(wizardReadyThrough(a)).toBe(1);
  });

  it("schemaReady 未过审——卡在表结构步", () => {
    const a = { ...full, schemaReady: false, publishedVersion: 0 };
    expect(wizardReadyThrough(a)).toBe(0);
    expect(wizardFocusKey(a)).toBe("table");
  });
});

describe("leafCountOf", () => {
  it("容器行与废弃行不计叶子", () => {
    expect(
      leafCountOf([
        { widget: "input" },
        { widget: "subtable" },
        { widget: "select", deprecated: true },
        { widget: "textarea" },
      ]),
    ).toBe(2);
  });
});
