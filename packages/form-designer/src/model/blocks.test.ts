/**
 * 内容块目录基元单测（R13 §4.14.1——不可变风格对照 field-tree.ts 基元矩阵）：
 * 键避撞递增 / 重命名键稳定 / 仅空块可删 / 邻位交换越界原样 / 归属查迁（根级放行、
 * 列位拒纳、null 摘键）/ blockGroups 目录序 + 悬空承接 + 尾部未分组恒出。
 */
import { describe, expect, test } from "vitest";
import type { FormBlockDef, FormFieldDef } from "@kortex/form-runtime";
import {
  addBlock,
  blockFields,
  blockGroups,
  blockOf,
  isBlockEmpty,
  moveFieldToBlock,
  nextBlockKey,
  removeBlock,
  renameBlock,
  reorderBlocks,
} from "./blocks";

function field(key: string, group?: string): FormFieldDef {
  return {
    key,
    label: key,
    dataType: "string",
    widget: "input",
    ...(group !== undefined ? { group } : {}),
  };
}

const CATALOG: FormBlockDef[] = [
  { blockKey: "apply", title: "申请信息", sortNo: 1 },
  { blockKey: "items", title: "变更明细", sortNo: 2 },
];

describe("目录维护（add / rename / remove / reorder）", () => {
  test("nextBlockKey 避撞递增；addBlock 尾部追加 + sortNo 规范式 + 空标题回落键", () => {
    expect(nextBlockKey(CATALOG)).toBe("block_3");
    // 避撞起点 = 目录长度 + 1（nextFieldKey 同款语义），撞键续推
    expect(nextBlockKey([{ blockKey: "block_2", title: "占位", sortNo: 1 }])).toBe("block_3");
    const next = addBlock(CATALOG, "  审批块  ");
    expect(next).toHaveLength(3);
    expect(next[2]).toEqual({ blockKey: "block_3", title: "审批块", sortNo: 3 });
    expect(next[0]?.title).toBe("申请信息");
    expect(addBlock([], "")).toEqual([{ blockKey: "block_1", title: "block_1", sortNo: 1 }]);
    // 不可变：原目录不被改写
    expect(CATALOG).toHaveLength(2);
  });

  test("renameBlock 改标题不改键；未命中 / 空标题原样返回副本", () => {
    const renamed = renameBlock(CATALOG, "apply", "报修申请");
    expect(renamed[0]?.title).toBe("报修申请");
    expect(renamed[0]?.blockKey).toBe("apply");
    expect(renameBlock(CATALOG, "ghost", "x")).toEqual(CATALOG);
    expect(renameBlock(CATALOG, "apply", "  ")).toEqual(CATALOG);
    expect(renameBlock(CATALOG, "apply", "x")).not.toBe(CATALOG);
  });

  test("blockFields 根级清点（含子表容器；列不属块不计）；isBlockEmpty 同语义", () => {
    const fields = [
      field("title", "apply"),
      { ...field("items", "items"), dataType: "subtable" as const, children: [field("name")] },
      field("free"),
    ];
    expect(blockFields(fields, "apply").map((hit) => hit.path)).toEqual([[0]]);
    expect(blockFields(fields, "items").map((hit) => hit.field.key)).toEqual(["items"]);
    expect(blockFields(fields, "ghost")).toEqual([]);
    expect(isBlockEmpty(fields, "apply")).toBe(false);
    expect(isBlockEmpty(fields, "ghost")).toBe(true);
  });

  test("removeBlock 仅空块可删：非空块 / 未命中键原样返回副本，删后 sortNo 重整", () => {
    const fields = [field("title", "apply")];
    expect(removeBlock(CATALOG, "apply", fields)).toEqual(CATALOG);
    expect(removeBlock(CATALOG, "ghost", fields)).toEqual(CATALOG);
    const removed = removeBlock(CATALOG, "items", fields);
    expect(removed).toEqual([{ blockKey: "apply", title: "申请信息", sortNo: 1 }]);
    expect(removeBlock([], "x", [])).toEqual([]);
  });

  test("reorderBlocks 邻位交换 + sortNo 重整；首上移 / 尾下移 / 未命中原样返回副本", () => {
    expect(reorderBlocks(CATALOG, "items", -1).map((b) => [b.blockKey, b.sortNo])).toEqual([
      ["items", 1],
      ["apply", 2],
    ]);
    expect(reorderBlocks(CATALOG, "apply", -1)).toEqual(CATALOG);
    expect(reorderBlocks(CATALOG, "items", 1)).toEqual(CATALOG);
    expect(reorderBlocks(CATALOG, "ghost", 1)).toEqual(CATALOG);
    const three = [...CATALOG, { blockKey: "c", title: "C", sortNo: 3 }];
    expect(reorderBlocks(three, "c", -1).map((b) => b.blockKey)).toEqual(["apply", "c", "items"]);
  });
});

describe("归属查询与迁移（blockOf / moveFieldToBlock）", () => {
  test("blockOf：group 命中回目录条目；未归属 / 悬空引用回 undefined", () => {
    expect(blockOf(field("a", "apply"), CATALOG)?.title).toBe("申请信息");
    expect(blockOf(field("a"), CATALOG)).toBeUndefined();
    expect(blockOf(field("a", "ghost"), CATALOG)).toBeUndefined();
  });

  test("moveFieldToBlock：根级改归属产出新树（updateAt 通道）；null 摘 group 键", () => {
    const fields = [field("a", "apply"), field("b")];
    const moved = moveFieldToBlock(fields, [0], "items");
    expect(moved[0]?.group).toBe("items");
    expect(moved[1]?.group).toBeUndefined();
    expect(fields[0]?.group).toBe("apply");
    const cleared = moveFieldToBlock(moved, [0], null);
    expect("group" in (cleared[0] ?? {})).toBe(false);
  });

  test("moveFieldToBlock 拒纳列位 / 越界路径（原样返回副本——R13-d 列随容器不持归属）", () => {
    const subtable = {
      ...field("items", "items"),
      dataType: "subtable" as const,
      children: [field("name")],
    };
    const fields = [subtable];
    expect(moveFieldToBlock(fields, [0, 0], "apply")).toEqual(fields);
    expect(moveFieldToBlock(fields, [5], "apply")).toEqual(fields);
    // 同归属幂等（返回副本不产新语义）
    expect(moveFieldToBlock(fields, [0], "items")).toEqual(fields);
  });
});

describe("blockGroups（FieldListCard 呈现投影）", () => {
  test("目录缺席 → null（未分块模式零变化）", () => {
    expect(blockGroups([field("a")], undefined)).toBeNull();
  });

  test("目录序分节（sortNo 稳定序）+ 悬空 group 承接未分组 + 尾部节恒出（空也出）", () => {
    const fields = [
      field("c1", "c"),
      field("a1", "a"),
      field("free"),
      field("ghost", "ghost-block"),
    ];
    const groups = blockGroups(fields, [
      { blockKey: "c", title: "块C" },
      { blockKey: "a", title: "块A", sortNo: 2 },
      { blockKey: "b", title: "块B", sortNo: 1 },
    ]);
    expect(
      groups?.map((g) => [g.block?.blockKey ?? null, g.items.map((i) => i.field.key)]),
    ).toEqual([
      ["c", ["c1"]],
      ["b", []],
      ["a", ["a1"]],
      [null, ["free", "ghost"]],
    ]);
    // 尾部节恒出（全归块时也保留空节——「+ 内容块」入口锚位）
    const allGrouped = blockGroups([field("x", "c")], [{ blockKey: "c", title: "块C" }]);
    expect(allGrouped).toHaveLength(2);
    expect(allGrouped?.[1]).toEqual({ block: null, items: [] });
  });

  test("子表容器整块随 group 落节（R13-d）；路径携带根级索引", () => {
    const subtable = {
      ...field("items", "items"),
      dataType: "subtable" as const,
      children: [field("name")],
    };
    const groups = blockGroups([subtable], CATALOG);
    expect(groups?.[1]?.items).toEqual([
      { field: expect.objectContaining({ key: "items" }), path: [0] },
    ]);
  });
});
