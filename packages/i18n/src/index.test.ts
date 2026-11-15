import { describe, expect, it } from "vitest";
import { APP_TITLE, TABLES_TITLE, i18next, initLocale } from "./index";

// 文案资源基线直测（此前 packages/i18n 无 vitest project → 零直测）：
// 键漂移会让页面显示裸 key，产物冒烟只验「无异常」，抓不到这类语义回归。
describe("i18n zh-CN 基线", () => {
  it("initLocale 装载中文资源，顶层与业务域关键键解析到具体文案", async () => {
    await initLocale();
    expect(i18next.language).toBe("zh-CN");
    expect(i18next.t(APP_TITLE)).toBe("Kortex2 表单平台");
    expect(i18next.t(TABLES_TITLE)).toBe("数据表建模");
    expect(i18next.t("workbench.launch.title")).toBe("发起工单");
    expect(i18next.t("flowForms.wbSteps.s7")).toBe("校验与发布");
    expect(i18next.t("flowForms.dispatcher.capacity")).toBe("容量 capacity");
  });

  it("插值文案按参数展开，不吞占位符", async () => {
    await initLocale();
    expect(i18next.t("workbench.launch.draftsBadge", { count: 3 })).toBe("3 份草稿");
  });

  it("未登记的键回落为键本身（缺文案可观测，不静默显示空串）", async () => {
    await initLocale();
    expect(i18next.t("no.such.key")).toBe("no.such.key");
  });
});
