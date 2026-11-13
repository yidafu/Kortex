/**
 * 绑定完备性求值单测（§2-6 测试要点矩阵 storage 绑定编辑器行的纯函数面——完备性计数
 * 与共表守门呈现谓词；§2-10-4⑪）。
 */
import { describe, expect, test } from "vitest";
import type { FormFieldDef } from "@kortex/form-runtime";
import { bindingCompleteness, leafFields, tableOccupiedByOther } from "./binding";
import type { FieldBinding } from "./binding";

const tree: FormFieldDef[] = [
  { key: "title", label: "报修标题", dataType: "string", widget: "input" },
  {
    key: "devices",
    label: "设备明细",
    dataType: "subtable",
    widget: "subtable",
    children: [
      { key: "device_no", label: "设备编号", dataType: "string", widget: "input" },
      {
        key: "qc_records",
        label: "质检记录",
        dataType: "subtable",
        widget: "subtable",
        children: [{ key: "qc_result", label: "质检结论", dataType: "enum", widget: "select" }],
      },
    ],
  },
];

describe("leafFields（叶子投影：容器字段除外）", () => {
  test("主表 + 子表列 + 孙表列，展示键点分前缀、路径保留", () => {
    const rows = leafFields(tree);
    expect(rows.map((row) => [row.displayKey, row.path])).toEqual([
      ["title", [0]],
      ["devices.device_no", [1, 0]],
      ["devices.qc_records.qc_result", [1, 1, 0]],
    ]);
  });

  test("无子表时即主表字段本身", () => {
    expect(leafFields(tree.slice(0, 1)).map((row) => row.displayKey)).toEqual(["title"]);
  });
});

describe("bindingCompleteness（完备性求值：unbound 集 + 计数）", () => {
  test("全绑定 → unbound 空集", () => {
    const bindings: FieldBinding[] = [
      { fieldKey: "title", tableName: "kx_repair_main", columnName: "title" },
      { fieldKey: "device_no", tableName: "kx_repair_device", columnName: "device_no" },
      { fieldKey: "qc_result", tableName: "kx_repair_qc", columnName: "qc_result" },
    ];
    const { unbound } = bindingCompleteness(tree, bindings);
    expect(unbound).toEqual([]);
  });

  test("部分未绑定 → 未绑叶子行清单（ReadinessCard 汇总计数输入）", () => {
    const bindings: FieldBinding[] = [
      { fieldKey: "title", tableName: "kx_repair_main", columnName: "title" },
    ];
    const { unbound } = bindingCompleteness(tree, bindings);
    expect(unbound.map((row) => row.field.key)).toEqual(["device_no", "qc_result"]);
    expect(unbound).toHaveLength(2);
  });

  test("零绑定 → 全部叶子未绑（容器字段不计入）", () => {
    const { unbound } = bindingCompleteness(tree, []);
    expect(unbound).toHaveLength(3);
    expect(unbound.every((row) => row.field.dataType !== "subtable")).toBe(true);
  });
});

describe("tableOccupiedByOther（共表守门呈现谓词——R6 子裁定③）", () => {
  test("无 owner 放行（预置 seed / 未首绑表）", () => {
    expect(tableOccupiedByOther(null, "repair")).toBe(false);
    expect(tableOccupiedByOther(undefined, "repair")).toBe(false);
    expect(tableOccupiedByOther("", "repair")).toBe(false);
  });

  test("他族占用禁选 + 本族续用放行", () => {
    expect(tableOccupiedByOther("other_form", "repair")).toBe(true);
    expect(tableOccupiedByOther("repair", "repair")).toBe(false);
  });
});
