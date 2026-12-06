// 发起目录投影（§2-5-1 第一步——原仓 catalog.ts filterCatalog 形态承接；纯函数）。
// isLaunchable 剪枝：节点限二 / 三级 ∧ 节点启用 ∧ 有业务号前缀（祖先启用由
// /wo-types/tree?scope=enabled 服务端自剪——客户端对 status 只做防御性复判）。
import type { components } from "@kortex/api-client";

type WoTypeNode = components["schemas"]["WoTypeNode"];

/** 可发起判定（一级节点 = 分组头不可发起；禁用 / 无前缀不可进第二步） */
export function isLaunchable(node: WoTypeNode): boolean {
  return (
    (node.level === 2 || node.level === 3) &&
    node.status === "ENABLED" &&
    typeof node.prefix === "string" &&
    node.prefix !== ""
  );
}

/** 卡片不可发起的原因（i18n 键；null = 可发起） */
export function launchBlockReasonOf(node: WoTypeNode): "noForm" | "typeDisabled" | null {
  if (isLaunchable(node)) return null;
  if (node.status === "DISABLED") return "typeDisabled";
  return "noForm";
}

export interface LaunchGroup {
  /** 一级分组（分组头不可发起） */
  group: WoTypeNode;
  /** 组内二 / 三级可发起候选（含被禁用卡——渲染置灰，不剪除） */
  items: WoTypeNode[];
}

/** 本地搜索命中（名称 / 编码包含，大小写不敏感；空串 = 全量） */
function matchesKeyword(node: WoTypeNode, keyword: string): boolean {
  const kw = keyword.trim().toLowerCase();
  if (kw === "") return true;
  return node.name.toLowerCase().includes(kw) || node.typeCode.toLowerCase().includes(kw);
}

/**
 * 类型树 → 一级分组栅格投影（搜索本地过滤——原仓 filterCatalog 形态）。
 * 过滤命中节点时其祖先链（一级分组头 / 二级父卡）保留，保证层级上下文不丢；
 * 二 / 三级节点全量进栅格（禁用卡置灰呈现——服务端 scope=enabled 剪枝的客户端防御位）。
 */
export function projectCatalog(tree: readonly WoTypeNode[], keyword: string): LaunchGroup[] {
  const kw = keyword.trim().toLowerCase();
  const groups: LaunchGroup[] = [];
  for (const level1 of tree) {
    const items: WoTypeNode[] = [];
    for (const level2 of level1.children ?? []) {
      if (kw !== "" && !subtreeMatches(level2, kw)) continue;
      items.push(level2);
      for (const level3 of level2.children ?? []) {
        items.push(level3);
      }
    }
    if (kw !== "" && items.length === 0 && !matchesKeyword(level1, kw)) continue;
    groups.push({ group: level1, items });
  }
  return groups;
}

function subtreeMatches(node: WoTypeNode, kw: string): boolean {
  if (matchesKeyword(node, kw)) return true;
  return (node.children ?? []).some((child) => subtreeMatches(child, kw));
}
