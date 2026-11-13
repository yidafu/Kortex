/**
 * field-tree 基元单测（语义对照原仓 apps/web modeling/field-tree.test 268 行——§2-6
 * 测试要点矩阵 model/ 行；存储展示段 storageTypeText 用例随 R6 换轨废止不迁移）。
 */
import { describe, expect, it } from "vitest";
import type { FormFieldDef } from "@kortex/form-runtime";
import {
  adjustAfterMove,
  adjustAfterRemove,
  appendAt,
  canNestSubtable,
  emptyContainerKeys,
  fieldStats,
  findField,
  flattenFields,
  moveAt,
  referencedDictKeys,
  removeAt,
  semanticSummary,
  siblingsOf,
  tableSections,
  updateAt,
} from "./field-tree";

const tree: FormFieldDef[] = [
  { key: "title", label: "报修标题", dataType: "string", widget: "text-input" },
  {
    key: "expect_finish",
    label: "期望完成时间",
    dataType: "datetime",
    widget: "datetime-picker",
    semanticRole: "deadline",
  },
  {
    key: "devices",
    label: "报修设备明细",
    dataType: "subtable",
    widget: "subtable",
    children: [
      { key: "device_no", label: "设备编号", dataType: "string", widget: "text-input" },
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

describe("field-tree 寻址与编辑基元", () => {
  it("findField / siblingsOf 按索引路径取字段与容器子清单", () => {
    expect(findField(tree, [0])?.key).toBe("title");
    expect(findField(tree, [2, 0])?.key).toBe("device_no");
    expect(findField(tree, [2, 1, 0])?.key).toBe("qc_result");
    expect(findField(tree, [9])).toBeUndefined();
    expect(siblingsOf(tree, [2]).map((field) => field.key)).toEqual(["device_no", "qc_records"]);
    expect(siblingsOf(tree, null)).toHaveLength(3);
  });

  it("updateAt 深层替换不可变", () => {
    const target = findField(tree, [2, 0])!;
    const next = updateAt(tree, [2, 0], { ...target, label: "设备编码" });
    expect(findField(next, [2, 0])?.label).toBe("设备编码");
    expect(findField(tree, [2, 0])?.label).toBe("设备编号");
  });

  it("removeAt 删除子表列并保留兄弟", () => {
    const next = removeAt(tree, [2, 0]);
    expect(findField(next, [2, 0])?.key).toBe("qc_records");
    expect(findField(next, [2, 1])).toBeUndefined();
  });

  it("moveAt 在兄弟层内上移下移，越界原样返回（首尾禁用同一判据）", () => {
    const moved = moveAt(tree, [2, 1], -1);
    expect(findField(moved, [2, 0])?.key).toBe("qc_records");
    expect(moveAt(tree, [0], -1)).toEqual(tree);
    expect(moveAt(tree, [2, 1, 0], 1)).toEqual(tree);
  });

  it("appendAt 向容器末尾追加（根 / 子表列；越界路径原样返回）", () => {
    const appended = appendAt(tree, [2], {
      key: "amount",
      label: "维修金额",
      dataType: "money",
      widget: "money",
    });
    expect(findField(appended, [2, 2])?.key).toBe("amount");
    expect(findField(tree, [2, 2])).toBeUndefined();
    expect(findField(appendAt(tree, [9], tree[0]!), [9])).toBeUndefined();
    expect(appendAt(tree, null, tree[0]!)).toHaveLength(4);
  });

  it("canNestSubtable：仅主表根可放子表（D40 禁嵌套——子表/孙表列位一律封顶）", () => {
    expect(canNestSubtable(null)).toBe(true);
    expect(canNestSubtable([2])).toBe(false);
    expect(canNestSubtable([2, 1])).toBe(false);
  });

  it("tableSections 按主表/子表/孙表分节，列展示键带点分前缀，容器本体不进行集行", () => {
    const sections = tableSections(tree);
    expect(sections.map((section) => section.level)).toEqual([0, 1, 2]);
    expect(sections[0]!.rows.map((row) => row.displayKey)).toEqual(["title", "expect_finish"]);
    expect(sections[1]!.containerKey).toBe("devices");
    expect(sections[1]!.rows.map((row) => row.displayKey)).toEqual([
      "devices.device_no",
      "devices.qc_records",
    ]);
    expect(sections[2]!.containerPath).toEqual([2, 1]);
    expect(sections[2]!.rows[0]!.displayKey).toBe("devices.qc_records.qc_result");
    expect(sections[2]!.rows[0]!.parentKey).toBe("qc_records");
  });

  it("tableSections 保留空子表分节（rows=0 容器不消失，添加列入口可达）", () => {
    const withEmpty: FormFieldDef[] = [
      ...tree,
      { key: "spare", label: "备用明细", dataType: "subtable", widget: "subtable" },
    ];
    const sections = tableSections(withEmpty);
    // 主表 + devices + qc_records + spare（空子表分节照常产出）
    expect(sections).toHaveLength(4);
    const spare = sections[3]!;
    expect(spare.containerKey).toBe("spare");
    expect(spare.containerPath).toEqual([3]);
    expect(spare.rows).toHaveLength(0);
  });

  it("fieldStats 统计全量字段与子表容器数", () => {
    expect(fieldStats(tree)).toEqual({ total: 6, tables: 2 });
  });

  it("flattenFields 全树拍平（主表 + 子表列 + 孙表列）", () => {
    expect(flattenFields(tree).map((field) => field.key)).toEqual([
      "title",
      "expect_finish",
      "devices",
      "device_no",
      "qc_records",
      "qc_result",
    ]);
  });

  it("emptyContainerKeys 挑出无列子表容器（空容器 / 仅嵌套空孙表同判），定稿闸输入", () => {
    expect(emptyContainerKeys(tree)).toEqual([]);
    const withEmpty: FormFieldDef[] = [
      ...tree,
      { key: "spare", label: "备用明细", dataType: "subtable", widget: "subtable" },
    ];
    expect(emptyContainerKeys(withEmpty)).toEqual(["spare"]);
    const nestedOnly: FormFieldDef[] = [
      {
        key: "outer",
        label: "外层",
        dataType: "subtable",
        widget: "subtable",
        children: [{ key: "inner", label: "内层", dataType: "subtable", widget: "subtable" }],
      },
    ];
    expect(emptyContainerKeys(nestedOnly)).toEqual(["outer", "inner"]);
  });

  it("semanticSummary 汇总截止时间与计算值标记（含子表列）", () => {
    const summary = semanticSummary(tree);
    expect(summary.deadlines.map((row) => row.displayKey)).toEqual(["expect_finish"]);
    expect(summary.computed).toHaveLength(0);
    const withComputed: FormFieldDef[] = [
      ...tree,
      {
        key: "devices2",
        label: "明细二",
        dataType: "subtable",
        widget: "subtable",
        children: [
          {
            key: "amount",
            label: "金额",
            dataType: "money",
            widget: "money",
            semanticRole: "computed",
          },
        ],
      },
    ];
    const summary2 = semanticSummary(withComputed);
    expect(summary2.computed.map((row) => row.displayKey)).toEqual(["devices2.amount"]);
    expect(summary2.computed[0]!.path).toEqual([3, 0]);
  });

  it("referencedDictKeys 去重收集字典引用", () => {
    const fields: FormFieldDef[] = [
      ...tree,
      { key: "urgency", label: "紧急程度", dataType: "enum", widget: "select", dictKey: "URGENCY" },
      { key: "fault", label: "故障分类", dataType: "enum", widget: "select", dictKey: "URGENCY" },
    ];
    expect(referencedDictKeys(fields)).toEqual(["URGENCY"]);
  });

  it("adjustAfterRemove：子树内清空选中，后续兄弟前移", () => {
    expect(adjustAfterRemove([2, 0], [2])).toBeNull();
    expect(adjustAfterRemove([2, 1], [2, 0])).toEqual([2, 0]);
    expect(adjustAfterRemove([1], [2, 0])).toEqual([1]);
    expect(adjustAfterRemove(null, [2])).toBeNull();
  });

  it("adjustAfterMove：选中项与移动项同父时交换索引", () => {
    expect(adjustAfterMove([2, 1], [2, 1], -1)).toEqual([2, 0]);
    expect(adjustAfterMove([2, 0], [2, 1], -1)).toEqual([2, 1]);
    expect(adjustAfterMove([0], [2, 1], -1)).toEqual([0]);
  });
});
