/**
 * rows⇄fields 树扁转换单测（§2-6 测试要点矩阵 model/ 行：withoutEmptyValues 四类空值、
 * 孤儿归主表尾、filterDeprecatedRows 级联——语义对照原仓 forms-api.ts :336-417 行为基线）。
 */
import { describe, expect, test } from "vitest";
import type { FormFieldDef } from "@kortex/form-runtime";
import {
  fieldsToRows,
  filterDeprecatedRows,
  rowsToFields,
  withoutEmptyValues,
} from "./rows-fields";
import type { FormFieldRow } from "./rows-fields";

const tree: FormFieldDef[] = [
  { key: "title", label: "报修标题", dataType: "string", widget: "input" },
  {
    key: "devices",
    label: "设备明细",
    dataType: "subtable",
    widget: "subtable",
    fieldConfig: { maxRows: 20, pattern: "" },
    widgetConfig: { showIndex: true },
    children: [
      {
        key: "device_no",
        label: "设备编号",
        dataType: "string",
        widget: "input",
        fieldConfig: { maxLength: 64, options: [] },
      },
    ],
  },
];

describe("withoutEmptyValues（四类空值剔除）", () => {
  test("undefined / null / 空串 / 空数组 剔除；其余键保留", () => {
    expect(
      withoutEmptyValues({
        a: undefined,
        b: null,
        c: "",
        d: [],
        e: 0,
        f: false,
        g: "x",
        h: [1],
      }),
    ).toEqual({ e: 0, f: false, g: "x", h: [1] });
    expect(withoutEmptyValues(undefined)).toEqual({});
  });
});

describe("fieldsToRows", () => {
  test("深度优先展开 + sortNo = 同级 index+1 + ext_json 平铺合流 widgetConfig", () => {
    const rows = fieldsToRows(tree);
    expect(rows.map((row) => [row.fieldKey, row.parentFieldKey, row.sortNo])).toEqual([
      ["title", null, 1],
      ["devices", null, 2],
      ["device_no", "devices", 1],
    ]);
    expect(rows[1]!.extJson).toEqual({ maxRows: 20, widgetConfig: { showIndex: true } });
    expect(rows[0]!.extJson).toBeNull();
  });

  test("布尔规整（缺省 false）+ 可空位 null 化", () => {
    const rows = fieldsToRows(tree);
    const title = rows[0]!;
    expect(title.required).toBe(false);
    expect(title.readonly).toBe(false);
    expect(title.hidden).toBe(false);
    expect(title.dictKey).toBeNull();
    expect(title.dictLeafOnly).toBe(false);
    expect(title.semanticRole).toBeNull();
    expect(title.sensitiveLevel).toBeNull();
  });

  test("空值键剔除后整键归空 → extJson null（pattern 空串不落线）", () => {
    const rows = fieldsToRows([
      { key: "a", label: "A", dataType: "string", widget: "input", fieldConfig: { pattern: "" } },
    ]);
    expect(rows[0]!.extJson).toBeNull();
  });

  test("块归属映射（R13）：group → groupName（wire 键）；未归属 null 化", () => {
    const rows = fieldsToRows([
      { key: "a", label: "A", dataType: "string", widget: "input", group: "apply" },
      { key: "b", label: "B", dataType: "string", widget: "input" },
      {
        key: "items",
        label: "明细",
        dataType: "subtable",
        widget: "table-editor",
        group: "items-block",
        children: [],
      },
    ]);
    expect(rows.map((row) => row.groupName)).toEqual(["apply", null, "items-block"]);
  });
});

describe("rowsToFields", () => {
  test("sortNo 排序重建树 + extJson 拆出 widgetConfig / fieldConfig", () => {
    const restored = rowsToFields(fieldsToRows(tree));
    expect(restored.map((field) => field.key)).toEqual(["title", "devices"]);
    const devices = restored[1]!;
    expect(devices.children?.map((child) => child.key)).toEqual(["device_no"]);
    expect(devices.fieldConfig).toEqual({ maxRows: 20 });
    expect(devices.widgetConfig).toEqual({ showIndex: true });
    expect(devices.children?.[0]!.fieldConfig).toEqual({ maxLength: 64 });
  });

  test("fieldsToRows → rowsToFields 往返保形（线格式无损布尔归一形态）", () => {
    const wireTree: FormFieldDef[] = [
      {
        key: "title",
        label: "报修标题",
        dataType: "string",
        widget: "input",
        required: false,
        readonly: false,
        hidden: false,
        group: "apply",
      },
      {
        key: "devices",
        label: "设备明细",
        dataType: "subtable",
        widget: "subtable",
        required: false,
        readonly: false,
        hidden: false,
        fieldConfig: { maxRows: 20 },
        widgetConfig: { showIndex: true },
        children: [
          {
            key: "device_no",
            label: "设备编号",
            dataType: "string",
            widget: "input",
            required: true,
            readonly: false,
            hidden: false,
            fieldConfig: { maxLength: 64 },
          },
        ],
      },
    ];
    expect(rowsToFields(fieldsToRows(wireTree))).toEqual(wireTree);
  });

  test("groupName → group 回填（wire groupName 键）；null 不落键", () => {
    const restored = rowsToFields([
      {
        fieldKey: "a",
        parentFieldKey: null,
        label: "A",
        dataType: "string",
        widget: "input",
        required: false,
        readonly: false,
        hidden: false,
        dictKey: null,
        dictLeafOnly: false,
        semanticRole: null,
        sensitiveLevel: null,
        sortNo: 1,
        groupName: "apply",
        extJson: null,
      },
      {
        fieldKey: "b",
        parentFieldKey: null,
        label: "B",
        dataType: "string",
        widget: "input",
        required: false,
        readonly: false,
        hidden: false,
        dictKey: null,
        dictLeafOnly: false,
        semanticRole: null,
        sensitiveLevel: null,
        sortNo: 2,
        groupName: null,
        extJson: null,
      },
    ]);
    expect(restored[0]?.group).toBe("apply");
    expect("group" in (restored[1] ?? {})).toBe(false);
  });

  test("孤儿行归主表尾（父键缺席 / 父非子表容器——防脏数据丢字段）", () => {
    const rows: FormFieldRow[] = [
      {
        fieldKey: "orphan_col",
        parentFieldKey: "missing_parent",
        label: "孤儿列",
        dataType: "string",
        widget: "input",
        required: false,
        readonly: false,
        hidden: false,
        dictKey: null,
        dictLeafOnly: false,
        semanticRole: null,
        sensitiveLevel: null,
        sortNo: 1,
        groupName: null,
        extJson: null,
      },
    ];
    const restored = rowsToFields(rows);
    expect(restored.map((field) => field.key)).toEqual(["orphan_col"]);
  });
});

describe("filterDeprecatedRows（C-04 双闸读侧级联）", () => {
  const row = (fieldKey: string, parentFieldKey: string | null, deprecated?: boolean) => ({
    fieldKey,
    parentFieldKey,
    label: fieldKey,
    dataType: "string" as const,
    widget: "input",
    required: false,
    readonly: false,
    hidden: false,
    dictKey: null,
    dictLeafOnly: false,
    semanticRole: null,
    sensitiveLevel: null,
    sortNo: 1,
    groupName: null,
    extJson: null,
    ...(deprecated ? { deprecated: true } : {}),
  });

  test("无废弃行返回副本原样", () => {
    const rows = [row("a", null), row("b", null)];
    const kept = filterDeprecatedRows(rows);
    expect(kept).toEqual(rows);
    expect(kept).not.toBe(rows);
  });

  test("deprecated 行剔除 + 废弃容器的存活列联动剔除（否则孤儿归位复活）", () => {
    const rows: FormFieldRow[] = [
      row("a", null) as FormFieldRow,
      row("devices", null, true) as FormFieldRow,
      row("device_no", "devices") as FormFieldRow,
      row("qc", "device_no") as FormFieldRow,
    ];
    expect(filterDeprecatedRows(rows).map((item) => item.fieldKey)).toEqual(["a"]);
  });

  test("父链 intact 的孤儿行不误剔（交 rowsToFields 归位）", () => {
    const rows: FormFieldRow[] = [
      row("a", null) as FormFieldRow,
      row("stale", null, true) as FormFieldRow,
      row("orphan", "gone") as FormFieldRow,
    ];
    expect(filterDeprecatedRows(rows).map((item) => item.fieldKey)).toEqual(["a", "orphan"]);
  });
});
