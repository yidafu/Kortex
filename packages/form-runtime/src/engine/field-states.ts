/**
 * 字段渲染状态机（FE 权限语义承接；原仓 fields.ts 平移）。
 *
 * 字段权限 = isHandler + 可编辑字段集（PRD v0.15⑧）：非处置人全只读、集外字段
 * 只读、隐藏字段不渲染不提交——后端权威，前端渲染展示参考值、不做二次权限推断。
 * 敏感字段掩码由服务端下发掩码值实现（前端不加密文比对），前端仅以只读呈现。
 * 联动效果（any-of 聚合）在此与静态定义合并：HIDE > SHOW、DISABLE 优先、
 * ENABLE 仅解除静态 readonly（不解除服务端权限集的只读）。
 */

import { maskPathsOf } from "../contract/mask";
import type { FormFieldDef, RenderPackage } from "../contract/schema";
import type { LinkageEffects } from "../condition/evaluate";
import { message } from "../messages";

export type FieldRenderState = "editable" | "readonly" | "hidden";

/** 键 = 主表字段 key；子表列字段键 = `父键.子键`（对齐 nodeContext.editableFields 路径形态） */
export type FieldStates = Record<string, FieldRenderState>;

/**
 * 展示裁剪镜像（U10 major-5 补齐）：对齐服务端 FormStructureModel.visiblePaths 语义——
 * 自身或任一祖先入选（父入选 = 整棵子树可见）、或任一后代入选（childVisible 反向传递，
 * 父级容器随子可见）。空集视为未裁剪（服务端已按 displayFields 裁剪）。
 */
function visibleByDisplayFields(pkg: RenderPackage, path: string): boolean {
  const display = pkg.nodeContext.displayFields;
  if (!display || display.length === 0) return true;
  const declared = new Set(display.filter((entry) => entry !== ""));
  for (let current = path; current !== "";) {
    if (declared.has(current)) return true;
    const dot = current.lastIndexOf(".");
    current = dot > 0 ? current.slice(0, dot) : "";
  }
  const prefix = `${path}.`;
  for (const entry of declared) {
    if (entry.startsWith(prefix)) return true;
  }
  return false;
}

function resolveState(
  field: FormFieldDef,
  pkg: RenderPackage,
  effects: LinkageEffects,
  path: string,
  rowEditable: boolean | null,
  maskPaths: ReadonlySet<string>,
): FieldRenderState {
  const { viewMode } = pkg.nodeContext;

  // 隐藏：静态 hidden 可被 SHOW 联动解除，HIDE 联动优先于一切
  if (effects.hidden.has(path) || !visibleByDisplayFields(pkg, path)) return "hidden";
  const staticallyHidden = field.hidden === true && !effects.shown.has(path);
  if (staticallyHidden) return "hidden";

  // 可编辑资格：服务端可编辑字段集（HISTORY 恒只读、非处置人恒只读
  // 不变式的防御性镜像，非二次推断）；子表行另受行操作"改"开关约束
  const permitted =
    rowEditable !== false &&
    viewMode !== "HISTORY" &&
    pkg.nodeContext.isHandler === true &&
    pkg.nodeContext.editableFields.includes(path);
  if (!permitted) return "readonly";

  // 节点级掩码字段事实不可编辑：命中 mask_policy 的路径只读展示
  // 提交侧该路径值一律被服务端剔除视同未修改（MaskValueStripRule），可写只会造成静默丢改
  if (maskPaths.has(path)) return "readonly";

  // DISABLE 联动只读（与 ENABLE 同中时保守只读）；ENABLE 仅解除静态 readonly（不解除服务端权限集）
  if (effects.disabled.has(path)) return "readonly";
  if (field.readonly === true && !effects.enabled.has(path)) return "readonly";

  return "editable";
}

/**
 * 计算全字段渲染状态。子表列字段以 `父键.子键` 入记录，行级可编辑性来自
 * rowOperations[key].edit（未配置视为可编辑）；节点级掩码路径（maskPolicy）一律只读。
 */
export function computeFieldStates(pkg: RenderPackage, effects: LinkageEffects): FieldStates {
  const states: FieldStates = {};
  const maskPaths = maskPathsOf(pkg);
  for (const field of pkg.form.fields) {
    states[field.key] = resolveState(field, pkg, effects, field.key, null, maskPaths);
    if (field.dataType === "subtable" && field.children) {
      const rowOps = pkg.nodeContext.rowOperations?.[field.key];
      const rowEditable = rowOps?.edit === false ? false : undefined;
      for (const child of field.children) {
        states[`${field.key}.${child.key}`] = resolveState(
          child,
          pkg,
          effects,
          `${field.key}.${child.key}`,
          rowEditable ?? null,
          maskPaths,
        );
      }
    }
  }
  return states;
}

/** 当前是否必填：静态 required 或条件必填联动命中（仅对可编辑字段有意义） */
export function isFieldRequired(
  field: FormFieldDef,
  state: FieldRenderState,
  effects: LinkageEffects,
): boolean {
  if (state !== "editable") return false;
  return field.required === true || effects.required.has(field.key);
}

/** 布局分节（分组保真）：items 有序、span 为组内跨列数（缺省 1） */
export interface LayoutSection {
  title?: string;
  columns?: number;
  items: { key: string; span?: number }[];
  /** 未分组兜底节标记（R13 块分节尾部警示节；渲染端以 data-kx-warning 承载） */
  warning?: boolean;
}

/**
 * 布局展开：布局快照 → 渲染顺序（group 分块保真，组内字段携跨列 span）；未入布局的
 * 字段按定义顺序追加兜底（无布局段 = 单分节按定义顺序，渲染端零变更语义）。
 */
export function expandLayout(pkg: RenderPackage): LayoutSection[] {
  const layout = pkg.form.layout;
  const seen = new Set<string>();
  const sections: LayoutSection[] = [];

  const walk = (
    blocks: NonNullable<RenderPackage["form"]["layout"]>,
    title?: string,
    columns?: number,
  ): void => {
    for (const block of blocks) {
      if (block.type === "field") {
        if (!seen.has(block.key)) {
          let target = sections[sections.length - 1];
          if (!target || target.title !== title || target.columns !== columns) {
            target = { title, columns, items: [] };
            sections.push(target);
          }
          target.items.push({ key: block.key, span: block.span });
          seen.add(block.key);
        }
      } else {
        walk(block.children, block.title, block.columns);
      }
    }
  };
  if (layout) walk(layout);

  const rest = pkg.form.fields.map((field) => field.key).filter((key) => !seen.has(key));
  if (rest.length > 0) sections.push({ items: rest.map((key) => ({ key })) });
  return sections;
}

/**
 * 块分节展开（R13 纯函数派生）：块目录按 sortNo 稳定排序（缺省 0）为节序，
 * 根级字段按 `group`（↔ wire groupName）归节——子表容器整块随行（R13-d 不拆半）；
 * 无 group / group 悬空（目录无此 blockKey）的字段入尾部「未分组」警示节（Check13
 * 发布拦截的渲染侧预检呈现，非权威）。节内字段保持定义顺序；目录缺席 / 空目录
 * → null（未分块表单，调用方回落 expandLayout——渲染结构零变化）。
 */
export function expandBlockSections(pkg: RenderPackage): LayoutSection[] | null {
  const catalog = pkg.form.blocks;
  if (!catalog || catalog.length === 0) return null;
  const ordered = [...catalog].sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0));
  const byKey = new Map<string, { key: string; span?: number }[]>(
    ordered.map((block) => [block.blockKey, []]),
  );
  const ungrouped: { key: string; span?: number }[] = [];
  for (const field of pkg.form.fields) {
    const bucket = field.group !== undefined ? byKey.get(field.group) : undefined;
    (bucket ?? ungrouped).push({ key: field.key, span: field.span });
  }
  const sections: LayoutSection[] = ordered
    .filter((block) => (byKey.get(block.blockKey) ?? []).length > 0)
    .map((block) => ({
      title: block.title,
      columns: block.columns,
      items: byKey.get(block.blockKey) ?? [],
    }));
  if (ungrouped.length > 0) {
    sections.push({
      title: message("formRuntime.ungroupedSection"),
      items: ungrouped,
      warning: true,
    });
  }
  return sections;
}
