/**
 * 渲染包容错投影单测（blocks 段——R13 wire 载体 kx_form_layout.layoutTree
 * `{blocks:[{blockKey,title,sortNo}]}`）：sortNo 稳定排序 / 缺席 → undefined /
 * 非法条目剔除 / title·sortNo 缺省回落；字段 group 键随 coerceField 透传（↔ groupName）。
 */
import { describe, expect, test } from "vitest";
import { coerceRenderPackage } from "./render-package";

function rawOf(form: Record<string, unknown>): unknown {
  return {
    bindingRef: { processDefKey: "p1", processVersion: 1, nodeKey: "n1" },
    formRef: { formKey: "f1", formVersion: 1, schemaVersion: 1 },
    nodeContext: { viewMode: "TASK", isHandler: true, displayFields: [], editableFields: [] },
    form,
    data: { main: {} },
  };
}

describe("coerceRenderPackage（blocks 段）", () => {
  test("blocks 解析 + sortNo 稳定排序（缺省 0 同值保序）", () => {
    const pkg = coerceRenderPackage(
      rawOf({
        blocks: [
          { blockKey: "b", title: "乙", sortNo: 2 },
          { blockKey: "wire0", title: "零" },
          { blockKey: "a", title: "甲", sortNo: 1 },
          { blockKey: "wire1", title: "零二" },
        ],
        fields: [{ key: "f1", label: "F1", dataType: "string", group: "a" }],
      }),
    );
    expect(pkg?.form.blocks).toEqual([
      { blockKey: "wire0", title: "零", sortNo: 0 },
      { blockKey: "wire1", title: "零二", sortNo: 0 },
      { blockKey: "a", title: "甲", sortNo: 1 },
      { blockKey: "b", title: "乙", sortNo: 2 },
    ]);
    expect(pkg?.form.fields[0]?.group).toBe("a");
  });

  test("blocks 缺席 / 空数组 / 全非法条目 → undefined（未分块，行为不变）", () => {
    expect(
      coerceRenderPackage(rawOf({ fields: [{ key: "f1", label: "F1" }] }))?.form.blocks,
    ).toBeUndefined();
    expect(coerceRenderPackage(rawOf({ blocks: [], fields: [] }))?.form.blocks).toBeUndefined();
    expect(
      coerceRenderPackage(rawOf({ blocks: [{ title: "无键" }, "junk", null], fields: [] }))?.form
        .blocks,
    ).toBeUndefined();
  });

  test("非法条目剔除（无 blockKey）；title/sortNo 缺省回落", () => {
    const pkg = coerceRenderPackage(
      rawOf({
        blocks: [{ blockKey: "ok", sort_no: 3 }, { blockKey: "" }, { noKey: true }],
        fields: [{ key: "f1", label: "F1" }],
      }),
    );
    expect(pkg?.form.blocks).toEqual([{ blockKey: "ok", title: "ok", sortNo: 3 }]);
  });

  test("snake_case 键回落（block_key）；title 缺省取 blockKey", () => {
    const pkg = coerceRenderPackage(
      rawOf({ blocks: [{ block_key: "snake", sort_no: 1 }], fields: [{ key: "f1", label: "F1" }] }),
    );
    expect(pkg?.form.blocks).toEqual([{ blockKey: "snake", title: "snake", sortNo: 1 }]);
  });

  test("栅格：块 columns / 字段 span 容错投影（1..3 之外 / 非数字回落缺省）", () => {
    const pkg = coerceRenderPackage(
      rawOf({
        blocks: [
          { blockKey: "g", title: "栅格", columns: 2 },
          { blockKey: "bad", title: "越界", columns: 9 },
          { blockKey: "nan", title: "非数", columns: "x" },
        ],
        fields: [
          { key: "a", label: "A", dataType: "string", group: "g", span: 2 },
          { key: "b", label: "B", dataType: "string", group: "g", span: 9 },
          { key: "c", label: "C", dataType: "string", group: "g", span: "x" },
        ],
      }),
    );
    expect(pkg?.form.blocks?.map((block) => block.columns)).toEqual([2, undefined, undefined]);
    expect(pkg?.form.fields.map((field) => field.span)).toEqual([2, undefined, undefined]);
  });

  test("字段 groupName wire 回落到 group（运行态结构段与设计器兼容）", () => {
    const pkg = coerceRenderPackage(
      rawOf({ fields: [{ fieldKey: "a", label: "A", dataType: "string", groupName: "g" }] }),
    );
    expect(pkg?.form.fields[0]?.group).toBe("g");
  });
});
