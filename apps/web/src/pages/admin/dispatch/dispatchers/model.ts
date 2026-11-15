// 分派器目录页纯函数层（2026-11-15 目录页——分派域核心设计 §2.4.5 / 产品说明「分派器目录页」节）。
// 零硬编码纪律：12 类清单与全部参数规则来自接口（DispatcherCatalogItem / DispatcherDetail 契约类型），
// 本模块只做派生——分组 / 检索筛选 / 配置键控件形态（x-* 注解唯一决定）。
// 注解词表单源 = 后端 DispatcherConfigSchemas（kortex-api AtomicDispatcher.kt）。
import type { dispatchComponents } from "@kortex/api-client";

/** 契约 wire 类型直采（零本地副本——gen/dispatch.d.ts 单一来源） */
export type CatalogItem = dispatchComponents["schemas"]["DispatcherCatalogItem"];
export type DetailData = dispatchComponents["schemas"]["DispatcherDetail"];
export type DispatcherFamily = CatalogItem["family"];

/** 配置键控件形态（渲染依据 = 字段级 configSchema properties + x-* 注解，产品说明「配置键全集」对照） */
export type ControlKind =
  | "keyset-multi"
  | "keyset-single"
  | "tree-multi"
  | "region-list-multi"
  | "enum-select"
  | "script-multiline"
  | "rows-editor"
  | "text"
  | "number"
  | "switch";

export interface ConfigKeyView {
  key: string;
  title: string;
  kind: ControlKind;
  /** 键目录注解值（ORG/ROLE/CREW/CREW_TREE/PERSON/SKILL/ROSTER/REGION/REGION_LIST） */
  catalog?: string;
  /** x-mode 枚举值域（kind = enum-select 时非空） */
  enumValues: string[];
  /** 双通道可映射（与 inputSchema 同名键——静态值与映射供值二者择一） */
  mappable: boolean;
  /** 类型词（渲染 chips） */
  typeLabel: string;
}

/** properties 键项（detail.configSchema.properties 展开 Record 形） */
export interface RawProperty {
  type?: string;
  title?: string;
  enum?: string[];
  items?: { type?: string; properties?: Record<string, unknown> };
  "x-keyCatalog"?: string;
  "x-treeKeyCatalog"?: string;
  "x-listKeyCatalog"?: string;
  "x-single"?: boolean;
  "x-mode"?: boolean;
  "x-script"?: boolean;
  "x-rowsEditor"?: boolean;
  "x-alias"?: string;
}

const catalogLabel: Record<string, string> = {
  ORG: "组织",
  ROLE: "角色",
  CREW: "班组",
  CREW_TREE: "班组树",
  PERSON: "人员",
  SKILL: "技能",
  ROSTER: "班表",
  REGION: "区域",
  REGION_LIST: "区域列表",
};

/** 控件形态描述（目录页逐键卡片副题——与产品说明「配置键全集」渲染控件列同口径） */
export function controlLabel(view: ConfigKeyView): string {
  const dir = view.catalog !== undefined ? (catalogLabel[view.catalog] ?? view.catalog) : "";
  switch (view.kind) {
    case "keyset-multi":
      return `${dir}多选（KeySetSelect · 目录 ${view.catalog}）`;
    case "keyset-single":
      return `${dir}单选（KeySetSelect · 目录 ${view.catalog}）`;
    case "tree-multi":
      return `${dir}多选（树键 · x-treeKeyCatalog=${view.catalog}）`;
    case "region-list-multi":
      return "区域列表多选（REGION_LIST）";
    case "enum-select":
      return `枚举下拉（x-mode · ${view.enumValues.join(" / ")}）`;
    case "script-multiline":
      return "多行脚本（带编译态）";
    case "rows-editor":
      return "有序路由表（结构化行编辑）";
    case "text":
      return "文本";
    case "number":
      return "数字";
    case "switch":
      return "开关";
  }
}

/** 单个配置键 → 控件形态（x-* 注解唯一决定——渲染不出来的键即不可配置，无 JSON 兜底） */
export function toKeyView(
  key: string,
  property: RawProperty,
  mappableKeys: readonly string[],
): ConfigKeyView {
  const mappable = mappableKeys.includes(key);
  const type = property.type ?? "string";
  let kind: ControlKind;
  if (property["x-rowsEditor"] === true) kind = "rows-editor";
  else if (property["x-script"] === true) kind = "script-multiline";
  else if (property["x-mode"] === true && Array.isArray(property.enum)) kind = "enum-select";
  else if (property["x-listKeyCatalog"] !== undefined) kind = "region-list-multi";
  else if (property["x-treeKeyCatalog"] !== undefined) kind = "tree-multi";
  else if (property["x-keyCatalog"] !== undefined)
    kind = property["x-single"] === true ? "keyset-single" : "keyset-multi";
  else if (type === "boolean") kind = "switch";
  else if (type === "integer" || type === "number") kind = "number";
  else kind = "text";
  const typeLabel =
    kind === "rows-editor" ? "array<object>" : type === "array" ? "array<string>" : type;
  return {
    key,
    title: property.title ?? key,
    kind,
    catalog:
      property["x-keyCatalog"] ?? property["x-treeKeyCatalog"] ?? property["x-listKeyCatalog"],
    enumValues: Array.isArray(property.enum) ? property.enum : [],
    mappable,
    typeLabel,
  };
}

/** detail.configSchema.properties → 逐键视图（缺 properties = null schema——不渲染控件区） */
export function configKeyViews(
  configSchema: Record<string, unknown>,
  mappableKeys: readonly string[],
): ConfigKeyView[] {
  const properties = configSchema.properties;
  if (properties === undefined || properties === null || typeof properties !== "object") return [];
  return Object.entries(properties as Record<string, RawProperty>).map(([key, property]) =>
    toKeyView(key, property ?? {}, mappableKeys),
  );
}

/** 纯配置键（不在声明入参内的键——只接受静态控件值，不进映射表） */
export function pureConfigKeys(views: readonly ConfigKeyView[]): string[] {
  return views.filter((view) => !view.mappable).map((view) => view.key);
}

const familyLabel: Record<DispatcherFamily, string> = {
  GENERATING: "生成型（REPLACE / UNION）",
  NARROWING: "收窄型（仅 INTERSECT）",
  SPECIAL: "特殊（停用 / 随批）",
};

export interface FamilyGroup {
  family: DispatcherFamily;
  label: string;
  items: CatalogItem[];
}

/** 清单三族分组（族内注册序透传——后端已按 族序 + typeKey 排序，前端保序不重排） */
export function groupByFamily(items: readonly CatalogItem[]): FamilyGroup[] {
  const groups: FamilyGroup[] = [];
  for (const item of items) {
    const existing = groups.find((group) => group.family === item.family);
    if (existing) {
      existing.items.push(item);
    } else {
      groups.push({ family: item.family, label: familyLabel[item.family], items: [item] });
    }
  }
  return groups;
}

/** 侧栏检索 + 筛选（keyword = typeKey/title 前缀包含；role/op/enabled 可选过滤） */
export function filterItems(
  items: readonly CatalogItem[],
  keyword: string,
  role: string,
  op: string,
  enabled: string,
): CatalogItem[] {
  const kw = keyword.trim().toLowerCase();
  return items.filter((item) => {
    if (
      kw !== "" &&
      !item.typeKey.toLowerCase().includes(kw) &&
      !item.title.includes(keyword.trim())
    ) {
      return false;
    }
    if (role !== "" && !item.supportedRoles.includes(role as CatalogItem["supportedRoles"][number]))
      return false;
    if (op !== "" && !item.supportedOps.includes(op as CatalogItem["supportedOps"][number]))
      return false;
    if (enabled === "enabled" && !item.enabled) return false;
    if (enabled === "disabled" && item.enabled) return false;
    return true;
  });
}
