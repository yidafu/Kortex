// 渲染包前端本地组装（FD6 预览口径——表单设计器核心设计 §2-2/§2-8：当前 schema + 占位 bindingRef +
// START 全字段可编辑 + 提交 toast 试算回显不落库；服务端 dry-run 端点不建）。
// 树扁转换复用 @kortex/form-designer model 单源（§6-5 收编单点——apps 侧 import 消费）。
// R13 块模型（C7）：块目录 = layout 行 {blocks:[...]}（GET /forms/{formKey}/layout），
// 预览组装透传 form.blocks（缺席/空目录 = 渲染零变化口径，§4.14.1 块双职）。
import { rowsToFields, type FormFieldRow } from "@kortex/form-designer";
import type {
  FormBlockDef,
  FormDesignSchema,
  FormFieldDef,
  RenderPackage,
} from "@kortex/form-runtime";

export interface PreviewFormDef {
  formKey: string;
  name: string;
  currentVersion: number;
}

/**
 * wire 行（GET /fields 生成形）→ model 行的边界适配：结构同构，仅可空性/联合收窄差异
 * （生成形 dataType 为宽松 string、parentFieldKey 可缺省）——单源转换前的一处显式收口。
 */
export function wireRowsToModelRows(rows: readonly unknown[]): FormFieldRow[] {
  return rows as FormFieldRow[];
}

/** 叶子路径集（含子表内点分路径——nodeContext displayFields/editableFields 同集全开） */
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

/**
 * layout wire（GET /forms/{formKey}/layout，JsonElement）→ 块目录解析（C7 R13）。
 * 非对象体 / 无 blocks 键 / 非数组 → 空目录（= 块模型未启用，渲染零变化口径）；
 * 形态不合项逐项剔除（宽松解析——权威校验在后端 saveLayout 形态守卫与 Check13）。
 */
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

/** 预览渲染包组装（FD6：bindingRef 三元占位 designer-preview；formRef.formVersion = 已发布版本） */
export function assemblePreviewPackage(
  formDef: PreviewFormDef,
  rows: readonly FormFieldRow[],
  blocks?: readonly FormBlockDef[],
): RenderPackage {
  const form: FormDesignSchema = {
    fields: rowsToFields(rows),
    ...(blocks !== undefined && blocks.length > 0 ? { blocks: [...blocks] } : {}),
  };
  const paths = leafPaths(form.fields);
  return {
    bindingRef: { processDefKey: "designer-preview", processVersion: 0, nodeKey: "preview" },
    formRef: { formKey: formDef.formKey, formVersion: formDef.currentVersion, schemaVersion: 0 },
    nodeContext: {
      viewMode: "START",
      isHandler: true,
      displayFields: paths,
      editableFields: paths,
    },
    form,
    data: { main: {} },
  };
}
