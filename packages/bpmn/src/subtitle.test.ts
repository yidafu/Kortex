import { describe, expect, test } from "vitest";
import { deriveTaskSubtitle } from "./subtitle";
import type { KortexBusinessObject } from "./kortex-extensions";

/** 构造带扩展元素的伪业务对象（readKortexExtension 只鸭子类型读 $type） */
function boWith(...values: Record<string, unknown>[]): KortexBusinessObject {
  return { extensionElements: { values } };
}

describe("deriveTaskSubtitle（任务卡第二行）", () => {
  test("规则键办理人 + 固定版本表单 → 「👤 规则 demo-rule · 表单 v2」", () => {
    const subtitle = deriveTaskSubtitle(
      boWith(
        { $type: "kortex:Assignee", ruleKey: "demo-rule", fixedUsers: "", role: "" },
        {
          $type: "kortex:FormBinding",
          formKey: "fault-report",
          versionPolicy: "FIXED",
          fixedVersion: 2,
        },
      ),
    );
    expect(subtitle).toBe("👤 规则 demo-rule · 表单 v2");
  });

  test("指定人办理 → 「👤 指定人员」；跟随最新版表单 → 「表单·最新」", () => {
    const subtitle = deriveTaskSubtitle(
      boWith(
        { $type: "kortex:Assignee", fixedUsers: "demo-alice,demo-bob" },
        { $type: "kortex:FormBinding", formKey: "fault-report", versionPolicy: "FOLLOW_LATEST" },
      ),
    );
    expect(subtitle).toBe("👤 指定人员 · 表单·最新");
  });

  test("角色 / 表达式来源按优先序展示（ruleKey > fixedUsers > role > expression）", () => {
    const role = deriveTaskSubtitle(
      boWith({ $type: "kortex:Assignee", role: "SUPERVISOR", expression: "initiator.id" }),
    );
    expect(role).toBe("👤 角色");
    const expression = deriveTaskSubtitle(
      boWith({ $type: "kortex:Assignee", expression: "initiator.id" }),
    );
    expect(expression).toBe("👤 表达式");
  });

  test("无办理人时回落分派 DSL（steps/ruleKey 任一在场即「分派 DSL」；非法 JSON 不阻断）", () => {
    const steps = deriveTaskSubtitle(
      boWith({ $type: "kortex:Dispatch", body: '{"steps":[{"dispatcher":"org"}]}' }),
    );
    expect(steps).toBe("👤 分派 DSL");
    const broken = deriveTaskSubtitle(boWith({ $type: "kortex:Dispatch", body: "{not-json" }));
    expect(broken).toBe("👤 未配置");
  });

  test("全缺省 → 「👤 未配置」；null 业务对象同口径", () => {
    expect(deriveTaskSubtitle(boWith())).toBe("👤 未配置");
    expect(deriveTaskSubtitle(null)).toBe("👤 未配置");
  });

  test("空串扩展属性不展示（formKey 缺失 = 无表单段）", () => {
    const subtitle = deriveTaskSubtitle(
      boWith(
        { $type: "kortex:Assignee", ruleKey: "", fixedUsers: "", role: "", expression: "" },
        { $type: "kortex:FormBinding", formKey: "" },
      ),
    );
    expect(subtitle).toBe("👤 未配置");
  });
});
