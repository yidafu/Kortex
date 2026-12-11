/**
 * 块分节展开单测（R13 五臂矩阵）：目录缺席 / 空目录 / group 悬空 /
 * 子表容器整块 / 未分组尾节，外加 sortNo 节序与节内定义序。fallback 语义锚 =
 * expandBlockSections → null 时 expandLayout 原样承接（未分块渲染结构零变化）。
 */
import { describe, expect, test } from "vitest";
import { pkgOf, fieldOf } from "../fixtures";
import { expandBlockSections, expandLayout } from "./field-states";

describe("expandBlockSections（五臂）", () => {
  test("臂1 目录缺席 → null（expandLayout 原样承接，渲染零变化）", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "a", label: "A" }), fieldOf({ key: "b", label: "B" })],
      layout: [
        { type: "field", key: "b" },
        { type: "field", key: "a" },
      ],
    });
    expect(expandBlockSections(pkg)).toBeNull();
    // fallback 形态 = 既有布局语义（layout 序；同标题连续字段并节）
    expect(expandLayout(pkg)).toEqual([{ items: [{ key: "b" }, { key: "a" }] }]);
  });

  test("臂2 空目录 → null（无目录可排序，回落既有渲染）", () => {
    const pkg = pkgOf({ fields: [fieldOf({ key: "a", label: "A" })], blocks: [] });
    expect(expandBlockSections(pkg)).toBeNull();
  });

  test("臂3 group 悬空（目录无此 blockKey）→ 未分组尾节承接", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "a", label: "A", group: "real" }),
        fieldOf({ key: "x", label: "X", group: "ghost" }),
        fieldOf({ key: "b", label: "B", group: "real" }),
      ],
      blocks: [{ blockKey: "real", title: "申请信息", sortNo: 1 }],
    });
    expect(expandBlockSections(pkg)).toEqual([
      { title: "申请信息", items: [{ key: "a" }, { key: "b" }] },
      { title: "未分组", items: [{ key: "x" }], warning: true },
    ]);
  });

  test("臂4 子表容器整块随行（R13-d）：容器按 group 入节，列不入节", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "note", label: "备注", group: "apply" }),
        {
          key: "items",
          label: "明细",
          dataType: "subtable",
          widget: "table-editor",
          group: "items-block",
          children: [fieldOf({ key: "name", label: "品名" })],
        },
      ],
      blocks: [
        { blockKey: "apply", title: "申请信息", sortNo: 1 },
        { blockKey: "items-block", title: "变更明细", sortNo: 2 },
      ],
    });
    expect(expandBlockSections(pkg)).toEqual([
      { title: "申请信息", items: [{ key: "note" }] },
      { title: "变更明细", items: [{ key: "items" }] },
    ]);
  });

  test("臂5 无 group 字段入尾部「未分组」警示节（Check13 预检呈现）", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "a", label: "A", group: "blk" }),
        fieldOf({ key: "free", label: "无主" }),
      ],
      blocks: [{ blockKey: "blk", title: "基础", sortNo: 1 }],
    });
    const sections = expandBlockSections(pkg);
    expect(sections).not.toBeNull();
    const last = sections!.at(-1)!;
    expect(last.title).toBe("未分组");
    expect(last.warning).toBe(true);
    expect(last.items).toEqual([{ key: "free" }]);
  });
});

describe("expandBlockSections（节序与节内序）", () => {
  test("块目录按 sortNo 稳定排序（缺省 0；同值保持 wire 序），节内字段保持定义序", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "c1", label: "C1", group: "c" }),
        fieldOf({ key: "a1", label: "A1", group: "a" }),
        fieldOf({ key: "c2", label: "C2", group: "c" }),
        fieldOf({ key: "a2", label: "A2", group: "a" }),
      ],
      blocks: [
        { blockKey: "c", title: "块C" },
        { blockKey: "a", title: "块A", sortNo: 2 },
        { blockKey: "b", title: "块B", sortNo: 1 },
      ],
    });
    const sections = expandBlockSections(pkg);
    // 块C（sortNo 0）→ 块B（1，空块不出节）→ 块A（2）
    expect(sections?.map((section) => section.title)).toEqual(["块C", "块A"]);
    expect(sections?.[0]?.items.map((item) => item.key)).toEqual(["c1", "c2"]);
    expect(sections?.[1]?.items.map((item) => item.key)).toEqual(["a1", "a2"]);
  });

  test("全字段归块时无尾部节；空块节不出（渲染零空头）", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "a", label: "A", group: "blk" })],
      blocks: [
        { blockKey: "blk", title: "基础", sortNo: 1 },
        { blockKey: "empty", title: "空块", sortNo: 2 },
      ],
    });
    expect(expandBlockSections(pkg)).toEqual([{ title: "基础", items: [{ key: "a" }] }]);
  });

  test("栅格：块 columns 与字段 span 透传（缺省 span 不落段，渲染端按列数收窄）", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "a", label: "A", group: "g", span: 2 }),
        fieldOf({ key: "b", label: "B", group: "g" }),
      ],
      blocks: [{ blockKey: "g", title: "栅格块", columns: 2 }],
    });
    const sections = expandBlockSections(pkg);
    expect(sections?.[0]?.columns).toBe(2);
    expect(sections?.[0]?.items.map((item) => item.span)).toEqual([2, undefined]);
  });
});
