// 类型目录投影纯函数测试（isLaunchable 剪枝 / 一级分组 / 搜索过滤——§2-5-1 第一步）。
import { describe, expect, it } from "vitest";
import { isLaunchable, launchBlockReasonOf, projectCatalog, type LaunchGroup } from "./catalog";

type WoTypeNode = import("@kortex/api-client").components["schemas"]["WoTypeNode"];

function node(partial: Partial<WoTypeNode> & { typeCode: string; level: number }): WoTypeNode {
  return {
    name: partial.typeCode,
    parentCode: "",
    sortNo: 0,
    status: "ENABLED",
    prefix: "P",
    ...partial,
  } as WoTypeNode;
}

const tree: WoTypeNode[] = [
  node({
    typeCode: "60000",
    level: 1,
    prefix: null,
    name: "告警类",
    children: [
      node({ typeCode: "60100", level: 2, name: "一网统管告警", children: [] }),
      node({
        typeCode: "60200",
        level: 2,
        name: "二级告警",
        status: "DISABLED",
        children: [node({ typeCode: "60201", level: 3, name: "二级告警子类" })],
      }),
      node({ typeCode: "60300", level: 2, name: "无前缀类型", prefix: null, children: [] }),
    ],
  }),
  node({
    typeCode: "20000",
    level: 1,
    prefix: null,
    name: "营帐业务",
    children: [node({ typeCode: "20100", level: 2, name: "通用建单", children: [] })],
  }),
];

describe("isLaunchable 剪枝", () => {
  it("二级启用且有前缀 = 可发起；一级 / 停用 / 无前缀不可", () => {
    expect(isLaunchable(tree[0]!.children![0]!)).toBe(true);
    expect(isLaunchable(tree[0]!.children![1]!.children![0]!)).toBe(true);
    expect(isLaunchable(tree[0]!)).toBe(false);
    expect(isLaunchable(tree[0]!.children![1]!)).toBe(false);
    expect(isLaunchable(tree[0]!.children![2]!)).toBe(false);
  });

  it("不可发起原因分类（停用 / 未配置）", () => {
    expect(launchBlockReasonOf(tree[0]!.children![1]!)).toBe("typeDisabled");
    expect(launchBlockReasonOf(tree[0]!.children![2]!)).toBe("noForm");
    expect(launchBlockReasonOf(tree[0]!.children![0]!)).toBeNull();
  });
});

describe("projectCatalog 一级分组投影 + 搜索过滤", () => {
  it("一级分组渲染、组内二 / 三级候选平铺", () => {
    const groups: LaunchGroup[] = projectCatalog(tree, "");
    expect(groups).toHaveLength(2);
    expect(groups[0]!.group.name).toBe("告警类");
    expect(groups[0]!.items.map((item) => item.typeCode)).toEqual([
      "60100",
      "60200",
      "60201",
      "60300",
    ]);
  });

  it("关键词本地过滤：命中节点保留、未命中整组剔除", () => {
    const groups = projectCatalog(tree, "一网");
    expect(groups).toHaveLength(1);
    expect(groups[0]!.items.map((item) => item.typeCode)).toEqual(["60100"]);
    expect(projectCatalog(tree, "通用").length).toBe(1);
    expect(projectCatalog(tree, "不存在的类型")).toEqual([]);
  });

  it("编码搜索命中", () => {
    const groups = projectCatalog(tree, "20100");
    expect(groups[0]!.items.map((item) => item.typeCode)).toEqual(["20100"]);
  });
});
