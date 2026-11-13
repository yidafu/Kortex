import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { stubFetch, type StubFetchHandle } from "@kortex/test-utils/stub-fetch";
import {
  createBatchDictLoader,
  createHttpDictLoader,
  dictStructureOf,
  flattenDictOptions,
} from "./dict";
import type { DictItem, DictRef } from "../contract/schema";

// 请求桩每用例装/卸（模块级替换会被 vitest 收集期/运行期环境切换冲掉——实测口径）
let stub: StubFetchHandle;
beforeEach(() => {
  stub = stubFetch();
});
afterEach(() => stub.restore());

const flatItems: DictItem[] = [
  { code: "a", label: "A" },
  { code: "b", label: "B" },
];

const treeItems: DictItem[] = [
  { code: "net", label: "网络类" },
  { code: "router", label: "路由器", parentCode: "net" },
  { code: "ont", label: "光猫故障", parentCode: "router" },
  { code: "orphan", label: "孤儿项", parentCode: "missing" },
];

describe("flattenDictOptions", () => {
  it("FLAT 平铺直出", () => {
    const options = flattenDictOptions(flatItems, "FLAT");
    expect(options).toEqual([
      { code: "a", path: "A", leaf: true },
      { code: "b", path: "B", leaf: true },
    ]);
  });

  it("TREE 全路径标签（孤儿提升为根不丢项）", () => {
    const options = flattenDictOptions(treeItems, "TREE");
    expect(options).toContainEqual({ code: "router", path: "网络类 / 路由器", leaf: false });
    expect(options).toContainEqual({ code: "ont", path: "网络类 / 路由器 / 光猫故障", leaf: true });
    expect(options).toContainEqual({ code: "orphan", path: "孤儿项", leaf: true });
  });

  it("TREE + leafOnly 仅保留叶子（级联字典默认仅末级可选）", () => {
    const options = flattenDictOptions(treeItems, "TREE", { leafOnly: true });
    expect(options.map((option) => option.code)).toEqual(["ont", "orphan"]);
  });

  it("环防御：成环子树不无限递归", () => {
    const cyclic: DictItem[] = [
      { code: "x", label: "X", parentCode: "y" },
      { code: "y", label: "Y", parentCode: "x" },
    ];
    const options = flattenDictOptions(cyclic, "TREE");
    // 纯环场景全部提升为根，不丢项不挂死
    expect(options.length).toBeGreaterThan(0);
  });
});

describe("dictStructureOf", () => {
  const refs: DictRef[] = [
    { dictKey: "d1", structure: "TREE" },
    { dictKey: "d2", structure: "FLAT" },
  ];
  it("按 dictKey 解析；未声明返回 undefined", () => {
    expect(dictStructureOf(refs, "d1")).toBe("TREE");
    expect(dictStructureOf(refs, "d2")).toBe("FLAT");
    expect(dictStructureOf(refs, "d3")).toBeUndefined();
    expect(dictStructureOf(refs, undefined)).toBeUndefined();
  });
});

describe("HTTP 加载器（契约端点 + 信封解包；路由按绝对化 URL 正则匹配）", () => {
  it("createHttpDictLoader：GET /dicts/{key}/items?mode=flat（四查法第一查）", async () => {
    stub.on("GET", /\/api\/dicts\/net-type\/items/, (url) => {
      expect(url).toContain("mode=flat");
      return {
        body: {
          code: 0,
          message: "ok",
          data: [{ code: "net", label: "网络类", parentCode: "", status: "ENABLED" }],
        },
      };
    });
    const loader = createHttpDictLoader({ baseUrl: "/api" });
    const items = await loader("net-type");
    expect(items).toEqual([{ code: "net", label: "网络类", parentCode: "", status: "ENABLED" }]);
  });

  it("createHttpDictLoader：code≠0 抛 ApiError", async () => {
    stub.on("GET", /\/api\/dicts\/bad\/items/, () => ({
      status: 404,
      body: { code: 40421, message: "字典不存在" },
    }));
    const loader = createHttpDictLoader({ baseUrl: "/api" });
    await expect(loader("bad")).rejects.toThrow("字典不存在");
  });

  it("createBatchDictLoader：POST /dicts/items/batch-query（四查法第四查，未知键空数组）", async () => {
    stub.on("POST", /\/api\/dicts\/items\/batch-query/, (url) => {
      expect(url).toContain("/api/dicts/items/batch-query");
      return {
        body: {
          code: 0,
          message: "ok",
          data: {
            items: {
              d1: [{ code: "a", label: "A", parentCode: "", status: "ENABLED" }],
            },
          },
        },
      };
    });
    const loader = createBatchDictLoader({ baseUrl: "/api" });
    const items = await loader(["d1", "d2"]);
    expect(items.d1).toHaveLength(1);
    expect(items.d2).toEqual([]); // 未知键空数组（批量语义不报错）
  });

  it("空键集不发请求", async () => {
    const loader = createBatchDictLoader({ baseUrl: "/api" });
    expect(await loader([])).toEqual({});
    expect(stub.calls).toHaveLength(0);
  });
});
