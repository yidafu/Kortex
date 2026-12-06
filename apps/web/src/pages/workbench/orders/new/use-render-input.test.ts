// START 渲染包组装纯函数测试（FD6 预览同款手法 + 草稿身份槽位——§2-5-1 第二步）。
import { describe, expect, it } from "vitest";
import { assembleStartPackage, layoutBlocksOf, leafPaths } from "./use-render-input";

const formDef = { formKey: "w1", name: "告警表单", currentVersion: 3, status: "PUBLISHED" };

const rows = [
  { fieldKey: "f1", label: "告警标题", dataType: "string", widget: "input" },
  { fieldKey: "s1", label: "子表", dataType: "subtable", widget: "subtable" },
  { fieldKey: "col", label: "列", dataType: "string", widget: "input", parentFieldKey: "s1" },
];

describe("assembleStartPackage", () => {
  it("START 视角全字段可编辑 + formRef 承载已发布版本", () => {
    const pkg = assembleStartPackage({ formDef, rows });
    expect(pkg.nodeContext.viewMode).toBe("START");
    expect(pkg.nodeContext.editableFields.sort()).toEqual(["f1", "s1.col"].sort());
    expect(pkg.formRef).toEqual({ formKey: "w1", formVersion: 3, schemaVersion: 0 });
    expect(pkg.data).toEqual({ main: {} });
  });

  it("草稿回填：data 载入主表值、schemaVersion 槽位承载恢复身份（六元组 diff 触发 reset）", () => {
    const pkg = assembleStartPackage({
      formDef,
      rows,
      draftMain: { f1: "草稿值" },
      draftSchemaVersion: 2,
    });
    expect(pkg.data).toEqual({ main: { f1: "草稿值" } });
    expect(pkg.formRef.schemaVersion).toBe(2);
  });
});

describe("layoutBlocksOf / leafPaths", () => {
  it("非对象体 / 形态不合项剔除", () => {
    expect(layoutBlocksOf(null)).toEqual([]);
    expect(
      layoutBlocksOf({
        blocks: [{ blockKey: "b1", title: "块一", sortNo: 1 }, { blockKey: "" }, null],
      }),
    ).toEqual([{ blockKey: "b1", title: "块一", sortNo: 1 }]);
  });

  it("叶子路径含子表点分路径", () => {
    const pkg = assembleStartPackage({ formDef, rows });
    expect(leafPaths(pkg.form.fields)).toEqual(["f1", "s1.col"]);
  });
});
