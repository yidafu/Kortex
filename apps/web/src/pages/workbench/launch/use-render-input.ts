// 渲染输入组装（§7-⑨ 已裁定：前端组合三读——design 快照结构读 + /form-meta + /dicts 聚合面；
// 本文件 = 纯组装函数，queries 在 use-launch-session 中驱动；FD6 预览同款手法，
// 差异位：formRef.formVersion = 已发布版本、schemaVersion 槽位承载草稿恢复身份、
// data 载荷 = 草稿回填主表值（P2-08 语义——渲染期身份派生，勿 effect setState）。
import { rowsToFields } from "@kortex/form-designer";
import type {
  FormBlockDef,
  FormDesignSchema,
  FormFieldDef,
  RenderPackage,
} from "@kortex/form-runtime";
import type { components } from "@kortex/api-client";

type FormDef = components["schemas"]["FormDef"];

export interface StartFormDef {
  formKey: string;
  name: string;
  currentVersion: number;
  status: string;
}

/** wire 行（GET /fields 生成形）→ model 行边界适配（designer-preview 同款单点收口） */
export function wireRowsToModelRows(
  rows: readonly unknown[],
): import("@kortex/form-designer").FormFieldRow[] {
  return rows as import("@kortex/form-designer").FormFieldRow[];
}

/** 叶子路径集（含子表内点分路径——START 视角可编辑集 = 缺省全可编辑） */
export function leafPaths(fields: readonly FormFieldDef[], prefix = ""): string[] {
  const out: string[] = [];
  for (const field of fields) {
    const path = prefix === "" ? field.key : `${prefix}.${field.key}`;
    if (field.children !== undefined && field.children.length > 0) {
      out.push(...leafPaths(field.children, path));
    } else {
      out.push(path);
    }
  }
  return out;
}

/** layout wire（JsonElement）→ 块目录解析（宽松解析——权威校验在 saveLayout 形态守卫与 Check13） */
export function layoutBlocksOf(raw: unknown): FormBlockDef[] {
  if (typeof raw !== "object" || raw === null || !("blocks" in raw)) return [];
  const blocks = (raw as { blocks?: unknown }).blocks;
  if (!Array.isArray(blocks)) return [];
  const out: FormBlockDef[] = [];
  for (const entry of blocks) {
    if (typeof entry !== "object" || entry === null) continue;
    const item = entry as { blockKey?: unknown; title?: unknown; sortNo?: unknown };
    if (typeof item.blockKey !== "string" || item.blockKey === "") continue;
    if (typeof item.title !== "string" || item.title === "") continue;
    out.push({
      blockKey: item.blockKey,
      title: item.title,
      ...(typeof item.sortNo === "number" && Number.isFinite(item.sortNo)
        ? { sortNo: item.sortNo }
        : {}),
    });
  }
  return out;
}

/**
 * START 视角渲染包组装（创建向导第二步）。
 * schemaVersion 槽位 = 草稿恢复身份（FE-PKG-06 六元组 diff）：无草稿 → 0；恢复 → 草稿
 * schemaVersion——草稿到位时身份变化触发 form.reset 载入回填值；草稿 versionNo 后续 CAS
 * 变化不进身份（重取不重置，保留在填值）。
 */
export function assembleStartPackage(options: {
  formDef: StartFormDef | FormDef;
  rows: readonly unknown[];
  blocks?: readonly FormBlockDef[];
  draftMain?: Record<string, unknown>;
  draftSchemaVersion?: number;
}): RenderPackage {
  const { formDef, rows, blocks, draftMain, draftSchemaVersion } = options;
  const form: FormDesignSchema = {
    fields: rowsToFields(wireRowsToModelRows(rows)),
    ...(blocks !== undefined && blocks.length > 0 ? { blocks: [...blocks] } : {}),
  };
  const paths = leafPaths(form.fields);
  return {
    bindingRef: { processDefKey: "workbench-launch", processVersion: 0, nodeKey: "start" },
    formRef: {
      formKey: formDef.formKey,
      formVersion: formDef.currentVersion,
      schemaVersion: draftSchemaVersion ?? 0,
    },
    nodeContext: {
      viewMode: "START",
      isHandler: true,
      displayFields: paths,
      editableFields: paths,
    },
    form,
    data: { main: draftMain ?? {} },
  };
}
