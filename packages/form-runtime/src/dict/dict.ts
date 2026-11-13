/**
 * 字典选项运行时供给（FE §8.3）：渲染包只带 dictRefs 键引用，项数据经字典接口
 * 运行时拉取（四查法前端消费面——契约 /dicts 族端点）：
 * - 单字典：GET /dicts/{dictKey}/items?mode=flat（第一查，平铺全量；树形由前端按 parentCode 组装）
 * - 批量预取：POST /dicts/items/batch-query（第四查，渲染包 dictRefs 一次预取多字典；
 *   未知 dictKey 不报错、键值为空数组）
 * 项级懒加载（第二/三查 tree/children）归 TREE 组件交互面（P5+），本批不消费。
 * staleTime/缓存语义由上层 Query 承担。
 *
 * HTTP 面经 api-client 契约客户端（信封解包中间件复用——code≠0 抛 ApiError）。
 * TREE 形态降级渲染（tree-select/cascade-select → select）时以全路径标签平铺
 * （D20 渲染降级链："网络类 / 路由器 / 光猫故障"）。
 */

import { createKortexClient } from "@kortex/api-client";
import type { DictItem, DictOption, DictRef, DictStructure } from "../contract/schema";
import { buildOptionTree, type OptionNode } from "./option-tree";

/** 字典加载器（注入式——应用层经 TanStack Query/缓存包装后传入） */
export type DictLoader = (dictKey: string) => Promise<DictItem[]>;

/** 字典批量加载器（四查法第四查：一次预取多字典；未知键空数组） */
export type DictBatchLoader = (dictKeys: string[]) => Promise<Record<string, DictItem[]>>;

/**
 * 字典项 → 选项集：FLAT 平铺直出；TREE 以全路径标签展开。
 * dictLeafOnly=true 时仅保留叶子项（级联字典"默认仅限末级可选"）。
 * 组树复用 option-tree 唯一实现（FE-PKG-15：孤儿提升/环防御口径单点），
 * DictItem {code,label,parentCode?} 与 OptionTreeInput 结构同构。
 */
export function flattenDictOptions(
  items: readonly DictItem[],
  structure: DictStructure,
  options?: { leafOnly?: boolean },
): DictOption[] {
  const leafOnly = options?.leafOnly === true && structure === "TREE";
  const out: DictOption[] = [];

  if (structure === "FLAT") {
    for (const item of items) {
      out.push({ code: item.code, path: item.label, leaf: true });
    }
    return out;
  }

  const roots = buildOptionTree(items);
  const walk = (node: OptionNode, prefix: string, ancestors: Set<string>): void => {
    const path = prefix === "" ? node.label : `${prefix} / ${node.label}`;
    if (ancestors.has(node.code)) return; // 环防御
    const nextAncestors = new Set(ancestors).add(node.code);
    if (node.children.length === 0) {
      out.push({ code: node.code, path, leaf: true });
      return;
    }
    if (!leafOnly) out.push({ code: node.code, path, leaf: false });
    for (const child of node.children) walk(child, path, nextAncestors);
  };
  for (const node of roots) walk(node, "", new Set());
  return out;
}

/** 从渲染包 dictRefs 解析字段的字典形态；字段未声明 dictKey 时返回 undefined */
export function dictStructureOf(
  dictRefs: readonly DictRef[] | undefined,
  dictKey: string | undefined,
): DictStructure | undefined {
  if (!dictKey) return undefined;
  return dictRefs?.find((ref) => ref.dictKey === dictKey)?.structure;
}

/* ---------- HTTP 字典加载器（契约端点直采；fetch 注入供测试桩替换） ---------- */

export interface HttpDictLoaderOptions {
  baseUrl?: string;
  fetch?: typeof fetch;
}

/** 单字典加载器（GET /dicts/{dictKey}/items?mode=flat——四查法第一查） */
export function createHttpDictLoader(options: HttpDictLoaderOptions = {}): DictLoader {
  const client = createKortexClient(options.baseUrl ?? "/api", options.fetch);
  return async (dictKey) => {
    const { data, error } = await client.GET("/dicts/{dictKey}/items", {
      params: { path: { dictKey }, query: { mode: "flat" } },
    });
    if (error !== undefined) throw error;
    // 契约 DictItemNode 与渲染面 DictItem 结构同构（code/label/parentCode/status）
    return Array.isArray(data) ? (data as DictItem[]) : [];
  };
}

/** 批量字典加载器（POST /dicts/items/batch-query——四查法第四查；未知键空数组） */
export function createBatchDictLoader(options: HttpDictLoaderOptions = {}): DictBatchLoader {
  const client = createKortexClient(options.baseUrl ?? "/api", options.fetch);
  return async (dictKeys) => {
    if (dictKeys.length === 0) return {};
    const { data, error } = await client.POST("/dicts/items/batch-query", {
      body: { dictKeys, includeDisabled: false },
    });
    if (error !== undefined) throw error;
    const out: Record<string, DictItem[]> = {};
    for (const key of dictKeys) out[key] = [];
    for (const [key, nodes] of Object.entries(data.items)) {
      out[key] = nodes as DictItem[];
    }
    return out;
  };
}
