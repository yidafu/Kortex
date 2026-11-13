/**
 * 层级选项纯辅助（非组件）：字典原始项（DictItem）与选项供给条目（PickerOption）
 * 同构为 {code,label,parentCode?} 后组树。孤儿（父码不在集内）提升为根——与
 * dict.ts 降级渲染同口径，树形组件不丢项；环防御沿 ancestors 集剪枝。
 * （原仓 widgets/option-tree.ts 平移——dict 与 widgets 双消费面，归 dict/ 域。）
 */

export interface OptionTreeInput {
  code: string;
  label: string;
  parentCode?: string;
}

export interface OptionNode {
  code: string;
  label: string;
  children: OptionNode[];
}

interface OptionInputNode extends OptionNode {
  parentCode?: string;
}

export function buildOptionTree(items: readonly OptionTreeInput[]): OptionNode[] {
  // 按 code 建 map（重复 code 收敛为末项），节点遍历组树
  const nodes = new Map<string, OptionInputNode>();
  for (const item of items) {
    nodes.set(item.code, {
      code: item.code,
      label: item.label,
      parentCode: item.parentCode,
      children: [],
    });
  }
  const roots: OptionNode[] = [];
  for (const node of nodes.values()) {
    const parentCode = node.parentCode ?? "";
    const parent = parentCode === "" ? undefined : nodes.get(parentCode);
    if (parent && parentCode !== node.code) {
      parent.children.push(node);
    } else {
      roots.push(node);
    }
  }
  // 纯环场景（存在环时根集可能为空）全部提升，保证渲染不丢项
  if (roots.length === 0 && nodes.size > 0) return [...nodes.values()];
  return roots;
}

/** 树中按码查节点（含子孙）；未命中返回 undefined */
export function findNode(roots: readonly OptionNode[], code: string): OptionNode | undefined {
  for (const node of roots) {
    if (node.code === code) return node;
    const hit = findNode(node.children, code);
    if (hit) return hit;
  }
  return undefined;
}

/** 树中按码查祖先链（根 → 直接父，不含自身）；未命中返回空数组 */
export function ancestorPathOf(roots: readonly OptionNode[], code: string): OptionNode[] {
  const walk = (nodes: readonly OptionNode[], trail: OptionNode[]): OptionNode[] | null => {
    for (const node of nodes) {
      if (node.code === code) return trail;
      const hit = walk(node.children, [...trail, node]);
      if (hit !== null) return hit;
    }
    return null;
  };
  return walk(roots, []) ?? [];
}

/** 深度优先展开为带层级行（树面板渲染序；折叠子树时由调用方按 expanded 集过滤） */
export interface TreeRowModel {
  node: OptionNode;
  depth: number;
}

export function flattenTree(
  roots: readonly OptionNode[],
  expanded: ReadonlySet<string>,
): TreeRowModel[] {
  const out: TreeRowModel[] = [];
  const walk = (nodes: readonly OptionNode[], depth: number): void => {
    for (const node of nodes) {
      out.push({ node, depth });
      if (node.children.length > 0 && expanded.has(node.code)) walk(node.children, depth + 1);
    }
  };
  walk(roots, 0);
  return out;
}
