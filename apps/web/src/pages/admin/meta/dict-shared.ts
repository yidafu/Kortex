// 字典页共享纯函数（承原仓 dicts/shared.ts 口径——K2 组件基线重建，纯函数原样迁移）。
import type { DictItem } from "./api-types";

/** 全路径 label 预览：`网络类 / 路由器 / 光猫故障`（父链断裂按已知链截断） */
export function fullPathLabel(items: DictItem[], itemCode: string): string {
  const byCode = new Map(items.map((item) => [item.itemCode, item]));
  const parts: string[] = [];
  let cursor: string | undefined = itemCode;
  while (cursor) {
    const item = byCode.get(cursor);
    if (!item) break;
    parts.unshift(item.label);
    cursor = item.parentCode === "" ? undefined : item.parentCode;
  }
  return parts.join(" / ");
}

/** 被移动节点子树集合（含自身，防环用）——与后端 DictService.subtreeOf 同构 */
export function subtreeCodes(items: DictItem[], rootCode: string): Set<string> {
  const children = new Map<string, string[]>();
  for (const item of items) {
    const bucket = children.get(item.parentCode);
    if (bucket) bucket.push(item.itemCode);
    else children.set(item.parentCode, [item.itemCode]);
  }
  const visited = new Set<string>();
  const stack = [rootCode];
  while (stack.length) {
    const code = stack.pop();
    if (code === undefined || visited.has(code)) continue;
    visited.add(code);
    for (const child of children.get(code) ?? []) stack.push(child);
  }
  return visited;
}

/** 最深叶子编码（级联样例展示用；无项时返回空串） */
export function deepestLeaf(items: DictItem[]): string {
  const byCode = new Map(items.map((item) => [item.itemCode, item]));
  let best = "";
  let bestDepth = -1;
  for (const item of items) {
    let depth = 0;
    let cursor: string | undefined = item.itemCode;
    while (cursor !== undefined && byCode.has(cursor)) {
      depth += 1;
      const parent: string = byCode.get(cursor)?.parentCode ?? "";
      cursor = parent === "" ? undefined : parent;
    }
    if (depth > bestDepth) {
      bestDepth = depth;
      best = item.itemCode;
    }
  }
  return best;
}
