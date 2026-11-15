// 分派器目录纯函数测试（分组 / 检索筛选 / 配置键控件形态派生——x-* 注解唯一决定）。
import { describe, expect, it } from "vitest";
import {
  configKeyViews,
  controlLabel,
  filterItems,
  groupByFamily,
  pureConfigKeys,
  toKeyView,
  type CatalogItem,
  type RawProperty,
} from "./model";

const item = (overrides: Partial<CatalogItem>): CatalogItem => ({
  typeKey: "org",
  title: "org 标题",
  family: "GENERATING",
  enabled: true,
  supportedRoles: ["HANDLER", "REVIEWER", "CC"],
  supportedOps: ["REPLACE", "UNION"],
  inputVarCount: 1,
  referencedRules: 6,
  ...overrides,
});

describe("分派器目录分组", () => {
  it("三族分组保序——族内透传、族间按首现", () => {
    const groups = groupByFamily([
      item({ typeKey: "org", family: "GENERATING" }),
      item({ typeKey: "role", family: "GENERATING" }),
      item({ typeKey: "active", family: "NARROWING", supportedOps: ["INTERSECT"] }),
      item({ typeKey: "capacity", family: "SPECIAL", enabled: false }),
    ]);
    expect(groups.map((g) => g.family)).toEqual(["GENERATING", "NARROWING", "SPECIAL"]);
    expect(groups[0]?.items.map((i) => i.typeKey)).toEqual(["org", "role"]);
    expect(groups[2]?.items).toHaveLength(1);
  });
});

describe("侧栏检索与筛选", () => {
  const items = [
    item({
      typeKey: "org",
      title: "组织子树圈人",
      supportedOps: ["REPLACE", "UNION", "INTERSECT"],
    }),
    item({
      typeKey: "active",
      title: "在职安全网收窄器",
      family: "NARROWING",
      supportedOps: ["INTERSECT"],
      enabled: false,
    }),
  ];

  it("keyword 按 typeKey 与 title 双路命中", () => {
    expect(filterItems(items, "org", "", "", "").map((i) => i.typeKey)).toEqual(["org"]);
    expect(filterItems(items, "子树", "", "", "").map((i) => i.typeKey)).toEqual(["org"]);
    expect(filterItems(items, "ACTIVE", "", "", "").map((i) => i.typeKey)).toEqual(["active"]);
    expect(filterItems(items, "", "", "", "")).toHaveLength(2);
  });

  it("role / op / 启停过滤", () => {
    expect(filterItems(items, "", "CC", "", "").map((i) => i.typeKey)).toEqual(["org", "active"]);
    expect(filterItems(items, "", "REVIEWER", "", "").map((i) => i.typeKey)).toEqual([
      "org",
      "active",
    ]);
    expect(filterItems(items, "", "", "REPLACE", "").map((i) => i.typeKey)).toEqual(["org"]);
    expect(filterItems(items, "", "", "INTERSECT", "").map((i) => i.typeKey)).toEqual([
      "org",
      "active",
    ]);
    expect(filterItems(items, "", "", "", "enabled").map((i) => i.typeKey)).toEqual(["org"]);
    expect(filterItems(items, "", "", "", "disabled").map((i) => i.typeKey)).toEqual(["active"]);
  });
});

describe("配置键控件形态派生（x-* 注解唯一决定）", () => {
  it("九类注解/类型 → 控件词对照", () => {
    const prop = (overrides: RawProperty): RawProperty => ({
      type: "string",
      title: "样例",
      ...overrides,
    });
    const views = [
      toKeyView("orgKeys", prop({ type: "array", "x-keyCatalog": "ORG" }), ["orgKeys"]),
      toKeyView(
        "regionKey",
        prop({ type: "array", "x-keyCatalog": "REGION", "x-single": true }),
        [],
      ),
      toKeyView("crewTreeKeys", prop({ type: "array", "x-treeKeyCatalog": "CREW_TREE" }), []),
      toKeyView("geoListKeys", prop({ type: "array", "x-listKeyCatalog": "REGION_LIST" }), []),
      toKeyView("mode", prop({ "x-mode": true, enum: ["LEAST", "RANDOM"] }), []),
      toKeyView("expression", prop({ "x-script": true }), ["expression"]),
      toKeyView("routes", prop({ type: "array", "x-rowsEditor": true }), []),
      toKeyView("regionCode", prop({ type: "string" }), []),
      toKeyView("capacityLimit", prop({ type: "integer" }), []),
      toKeyView("exempt", prop({ type: "boolean" }), []),
    ];
    expect(views.map((v) => v.kind)).toEqual([
      "keyset-multi",
      "keyset-single",
      "tree-multi",
      "region-list-multi",
      "enum-select",
      "script-multiline",
      "rows-editor",
      "text",
      "number",
      "switch",
    ]);
    expect(views[0]?.mappable).toBe(true);
    expect(views[1]?.mappable).toBe(false);
    expect(views[4]?.enumValues).toEqual(["LEAST", "RANDOM"]);
    expect(controlLabel(views[0]!)).toContain("组织多选");
    expect(controlLabel(views[0]!)).toContain("ORG");
    expect(controlLabel(views[2]!)).toContain("树键");
    expect(controlLabel(views[6]!)).toContain("结构化行编辑");
  });

  it("configKeyViews 缺 properties = 空集（null schema 不渲染控件区）", () => {
    expect(configKeyViews({ type: "null" }, [])).toEqual([]);
    expect(configKeyViews({}, [])).toEqual([]);
    const views = configKeyViews(
      {
        type: "object",
        properties: {
          orgKeys: { type: "array", title: "组织键集", "x-keyCatalog": "ORG" },
          mode: { type: "string", title: "选人模式", "x-mode": true, enum: ["LEAST"] },
        },
      },
      ["orgKeys"],
    );
    expect(views.map((v) => v.key)).toEqual(["orgKeys", "mode"]);
    expect(views.map((v) => v.mappable)).toEqual([true, false]);
    expect(pureConfigKeys(views)).toEqual(["mode"]);
    expect(views[0]?.typeLabel).toBe("array<string>");
  });
});
