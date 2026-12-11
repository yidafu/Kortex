// 块栅格纯函数单测：列数缺省/收窄、span 装载/回写、改归属后的跨列收窄。
import { describe, expect, test } from "vitest";
import type { FormBlockDef, FormFieldDef } from "@kortex/form-runtime";
import {
  applyFieldSpans,
  blockColumnsOf,
  clampFieldSpans,
  clampSpan,
  fieldSpansOf,
  setBlockColumns,
} from "./layout";

const blocks: FormBlockDef[] = [
  { blockKey: "main", title: "主区", columns: 2 },
  { blockKey: "narrow", title: "单列" },
];

const field = (key: string, overrides: Partial<FormFieldDef> = {}): FormFieldDef => ({
  key,
  label: key,
  dataType: "string",
  widget: "input",
  ...overrides,
});

describe("blockColumnsOf / clampSpan", () => {
  test("缺省 / 无块 / 非法列数回落 1", () => {
    expect(blockColumnsOf(undefined, "main")).toBe(1);
    expect(blockColumnsOf(blocks, "narrow")).toBe(1);
    expect(blockColumnsOf(blocks, "ghost")).toBe(1);
    expect(blockColumnsOf([{ blockKey: "bad", title: "x", columns: 9 }], "bad")).toBe(1);
  });

  test("span 收窄到 1..columns", () => {
    expect(clampSpan(undefined, 2)).toBe(1);
    expect(clampSpan(3, 2)).toBe(2);
    expect(clampSpan(0, 2)).toBe(1);
    expect(clampSpan(2, 1)).toBe(1);
  });
});

describe("setBlockColumns", () => {
  test("目标块改列数并夹到 1..3", () => {
    expect(
      setBlockColumns(blocks, "narrow", 3).find((block) => block.blockKey === "narrow")?.columns,
    ).toBe(3);
    expect(
      setBlockColumns(blocks, "narrow", 9).find((block) => block.blockKey === "narrow")?.columns,
    ).toBe(3);
    expect(
      setBlockColumns(blocks, "narrow", 0).find((block) => block.blockKey === "narrow")?.columns,
    ).toBe(1);
  });
});

describe("applyFieldSpans / fieldSpansOf", () => {
  test("layout 段装载进字段树，再回写为仅含 span>1 的映射", () => {
    const tree = [field("a", { group: "main" }), field("b", { group: "main" })];
    const applied = applyFieldSpans(tree, { a: 2, b: 1 });
    expect(applied.map((item) => item.span)).toEqual([2, 1]);
    expect(fieldSpansOf(applied)).toEqual({ a: 2 });
  });

  test("无 group 字段不落跨列段", () => {
    expect(fieldSpansOf([field("a", { span: 2 })])).toEqual({});
  });
});

describe("clampFieldSpans", () => {
  test("块列数 2 时 span 3 收窄为 2；单列块清掉 span；无 group 字段清掉 span", () => {
    const tree = [
      field("a", { group: "main", span: 3 }),
      field("b", { group: "narrow", span: 2 }),
      field("c", { span: 2 }),
    ];
    const clamped = clampFieldSpans(tree, blocks);
    expect(clamped[0]?.span).toBe(2);
    expect(clamped[1]?.span).toBeUndefined();
    expect(clamped[2]?.span).toBeUndefined();
  });
});
