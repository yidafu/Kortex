/**
 * 显式提交管线（§3.2-3 Pipeline——原提交链四步直调 + buildSubmitPayload 巨函数的收口改良）。
 *
 * SUBMIT_STEPS 顺序即原执行顺序（renderer 提交链）：联动重算 → 状态解析 → 校验 →
 * 投影 + normalize → 载荷组装（投影与 normalize 在原实现即同循环融合——逐字段判定
 * 可提交后立即规范化，行为锚点不拆散）。锚点语义逐条保留：clearedKeys（null 进清单、
 * undefined 视为未携带）、掩码值「视同未修改」（不进载荷也不进 clearedKeys）、
 * rowOperations 主记录切换目标行补 rowIds、行身份 rowId 原样保留（携 = 更新、
 * 缺省 = 新增）、空格缺省不出线。
 *
 * headless 消费面 = runSubmitPipeline 组合入口（§3.7.4 L3 深度接管）；管线步骤个体
 * 不构成公共契约。oracle 锚：headless 链产物与 DynamicForm 内置链产物逐字段一致
 * ——DynamicForm 内置提交链直接消费本入口（构造性一致，组件测试固定断言）。
 */

import { isEmptyValue, normalizeValue, validateFieldFormat } from "../behavior/data-type-behavior";
import { evaluateLinkage, type FieldValues, type LinkageEffects } from "../condition/evaluate";
import { maskPathsOf } from "../contract/mask";
import { collectDataTypes } from "../contract/schema";
import type {
  FormFieldDef,
  RenderPackage,
  SubtableData,
  SubmitPayload,
  ViewMode,
} from "../contract/schema";
import {
  computeFieldStates,
  isFieldRequired,
  type FieldRenderState,
  type FieldStates,
} from "../engine/field-states";
import { message } from "../messages";
import { numericRowIdOf, primaryFlagRowOf, type RowLike } from "../subtable/row-identity";

/* ---------- 提交草稿（管线数据载体） ---------- */

export interface SubmitDraft {
  pkg: RenderPackage;
  values: FieldValues;
  effects: LinkageEffects;
  states: FieldStates;
  /** 校验不过的字段级问题（key → 文案）；非空即中止 */
  issues: Record<string, string>;
  main: Record<string, unknown>;
  subtables: SubmitPayload["subtables"];
  clearedKeys: Set<string>;
  rowOperations?: Record<string, Record<string, unknown>>;
  comment?: string;
  /** 步骤 5 组装产物（issues 非空时中止不出） */
  payload?: SubmitPayload;
}

/* ---------- 步骤 1：联动重算 ---------- */

function recomputeLinkageStep(draft: SubmitDraft): SubmitDraft {
  const dataTypes = collectDataTypes(draft.pkg);
  draft.effects = evaluateLinkage(draft.pkg.linkage, draft.values, dataTypes);
  return draft;
}

/* ---------- 步骤 2：状态解析（优先级：HIDE > 静态hidden+SHOW > 权限集 > mask > DISABLE > 静态readonly+ENABLE） ---------- */

function computeStatesStep(draft: SubmitDraft): SubmitDraft {
  draft.states = computeFieldStates(draft.pkg, draft.effects);
  return draft;
}

/* ---------- 步骤 3：校验（必填/格式；不过即中止——校验拒绝是管线职责） ---------- */

function validateFieldsStep(draft: SubmitDraft): SubmitDraft {
  const issues: Record<string, string> = {};
  for (const field of draft.pkg.form.fields) {
    const state = draft.states[field.key] ?? "readonly";
    if (state !== "editable") continue;
    if (
      isFieldRequired(field, state, draft.effects) &&
      isEmptyValue(field, draft.values[field.key])
    ) {
      issues[field.key] = message("formRuntime.fieldRequired", { label: field.label });
      continue;
    }
    const formatError = validateFieldFormat(field, draft.values[field.key]);
    if (formatError) {
      issues[field.key] = message("formRuntime.fieldFormat", {
        label: field.label,
        message: formatError,
      });
    }
  }
  draft.issues = issues;
  return draft;
}

/* ---------- 步骤 4：可提交性投影 + normalize（同循环融合，原 buildSubmitPayload 行为锚点） ---------- */

/**
 * 字段是否参与提交（可编辑且非锁定语义；FE §8.1"只读/隐藏字段剔除"）。
 * deadline 锁定（M05 R3）：发起写单后（TASK/HISTORY）一律剔除，即使被节点配进可编辑集；
 * 计算字段由服务端提交时重算（D2），前端提交值不参与。
 */
export function isFieldSubmittable(
  field: FormFieldDef,
  state: FieldRenderState,
  viewMode: ViewMode,
): boolean {
  if (state !== "editable") return false;
  if (field.semanticRole === "deadline" && viewMode !== "START") return false;
  if (field.semanticRole === "computed") return false;
  return true;
}

/**
 * 子表行提交投影（列级权限裁剪，与主表逐字段 `editable` 判定同口径）：行内仅
 * [isFieldSubmittable] 通过的列进入载荷——只读/隐藏/锁定/计算列与未定义键一并剔除
 * （M05 步骤 2 字段存在性 42291 + 步骤 3 可编辑范围 42292：严格篡改保护下整行越界
 * = 整单硬拒，前端先行投影，非严格模式服务端 Strip 行为一致）；行身份键 rowId 原样
 * 保留（携 = 更新、缺省 = 新增）；空格缺省不出线（线契约拒 null）。掩码列
 * （maskPaths 命中）同口径剔除。行删除/主记录切换等行级语义由包级 `rowOperations`
 * 承载，不靠行内未知键。
 */
function projectRow(
  row: unknown,
  subtableKey: string,
  children: readonly FormFieldDef[],
  states: FieldStates,
  viewMode: ViewMode,
  maskPaths: ReadonlySet<string>,
): Record<string, unknown> {
  if (row === null || typeof row !== "object") return {};
  const source = row as Record<string, unknown>;
  const out: Record<string, unknown> = {};
  if (source.rowId !== undefined && source.rowId !== null) out.rowId = source.rowId;
  for (const child of children) {
    if (child.key === "rowId") continue;
    const cellPath = `${subtableKey}.${child.key}`;
    if (maskPaths.has(cellPath)) continue;
    const state = states[cellPath] ?? "readonly";
    if (!isFieldSubmittable(child, state, viewMode)) continue;
    const cell = source[child.key];
    if (cell === null || cell === undefined) continue;
    out[child.key] = normalizeValue(child, cell);
  }
  return out;
}

function projectSubmittableStep(draft: SubmitDraft): SubmitDraft {
  const { pkg, values, states } = draft;
  const viewMode = pkg.nodeContext.viewMode;
  const main: Record<string, unknown> = {};
  const subtables: SubmitPayload["subtables"] = [];
  const cleared = new Set<string>();
  // 节点级掩码路径提交剔除（M05 §4.5/§4.2 步骤 6 与服务端 MaskValueStripRule 同口径）：
  // 命中 mask_policy 的路径值不进载荷、也不进 clearedKeys——掩码值视同未修改
  const maskPaths = maskPathsOf(pkg);
  // 行操作开关显式声明（直传 nodeContext.rowOperations 形态；主记录切换目标行就地补 rowIds）
  const rowOperations = pkg.nodeContext.rowOperations;
  let declaredOps: Record<string, Record<string, unknown>> | undefined = rowOperations
    ? Object.fromEntries(Object.entries(rowOperations).map(([k, v]) => [k, { ...v }]))
    : undefined;
  // 子表数据按键索引（字段循环外建 Map；同 key 重复保留首个——与 Array.find 同语义）
  const subtablesByKey = new Map<string, SubtableData>();
  for (const item of pkg.data.subtables ?? []) {
    if (!subtablesByKey.has(item.key)) subtablesByKey.set(item.key, item);
  }

  for (const field of pkg.form.fields) {
    const state = states[field.key] ?? "readonly";
    if (!isFieldSubmittable(field, state, viewMode)) continue;
    if (maskPaths.has(field.key)) continue;
    if (field.dataType === "subtable") {
      const rows = Array.isArray(values[field.key]) ? (values[field.key] as unknown[]) : [];
      // 删除行 diff：基线行 id − 现存行 id（子表 deleteRow 只移除行，不单独记 id——服务端
      // DELETE 行操作需要被删 rowIds，否则既有行会残留在动态表）
      const originalIds = (subtablesByKey.get(field.key)?.rows ?? [])
        .map((row) => numericRowIdOf(row as RowLike))
        .filter((id): id is number => id !== undefined);
      if (originalIds.length > 0) {
        const currentIds = new Set(
          rows
            .map((row) => numericRowIdOf(row as RowLike))
            .filter((id): id is number => id !== undefined),
        );
        const deletedIds = originalIds.filter((id) => !currentIds.has(id));
        if (deletedIds.length > 0) {
          declaredOps ??= {};
          declaredOps[field.key] = { ...declaredOps[field.key], deletedRowIds: deletedIds };
        }
      }
      subtables.push({
        key: field.key,
        // 行内列级投影（与主表同口径）：只读/隐藏/锁定/计算列不进载荷——严格篡改保护下
        // 越界列 = 42292 整单硬拒，前端先行裁剪
        rows: rows.map((row) =>
          projectRow(row, field.key, field.children ?? [], states, viewMode, maskPaths),
        ),
      });
      // 主记录切换（F-M05-02-04）：行内 isPrimary 标记 → 包级 rowOperations 目标行
      // （rowIds 单元素——服务端取首行）；未变更为原主记录 = 不携 rowIds（服务端 no-op）
      const flag = primaryFlagRowOf(rows);
      const targetRowId = flag !== undefined ? numericRowIdOf(flag) : undefined;
      const original = subtablesByKey.get(field.key)?.primaryRowId;
      if (declaredOps !== undefined && targetRowId !== undefined && targetRowId !== original) {
        declaredOps[field.key] = { ...declaredOps[field.key], rowIds: [targetRowId] };
      }
      // 既有行（携 rowId）被清空的单元格显式声明——新增行缺省即 NULL 无需声明
      for (const row of rows) {
        if (row === null || typeof row !== "object") continue;
        const record = row as RowLike;
        if (record.rowId === undefined || record.rowId === null) continue;
        for (const child of field.children ?? []) {
          if (child.key === "rowId") continue;
          const cellPath = `${field.key}.${child.key}`;
          if (maskPaths.has(cellPath)) continue;
          const cellState = states[cellPath] ?? "readonly";
          if (!isFieldSubmittable(child, cellState, viewMode)) continue;
          if (record[child.key] === undefined || record[child.key] === null) {
            cleared.add(cellPath);
          }
        }
      }
      continue;
    }
    // null 与 undefined 同剔：可清空组件清除后落 null，线契约 Map 拒 null——null 进
    // clearedKeys、undefined 视为未携带
    if (values[field.key] === undefined) continue;
    if (values[field.key] === null) {
      cleared.add(field.key);
      continue;
    }
    main[field.key] = normalizeValue(field, values[field.key]);
  }

  draft.main = main;
  draft.subtables = subtables;
  draft.clearedKeys = cleared;
  draft.rowOperations = declaredOps;
  return draft;
}

/* ---------- 步骤 5：载荷组装 ---------- */

function buildPayloadStep(draft: SubmitDraft): SubmitDraft {
  draft.payload = {
    main: draft.main,
    subtables: draft.subtables,
    // 未声明时不携带，避免空数组噪声（rowOperations 同口径）
    ...(draft.clearedKeys.size > 0 ? { clearedKeys: [...draft.clearedKeys] } : {}),
    comment: draft.comment,
    ...(draft.rowOperations
      ? { rowOperations: draft.rowOperations as SubmitPayload["rowOperations"] }
      : {}),
  };
  return draft;
}

/* ---------- 管线编排 ---------- */

/** 管线步骤（顺序即原 renderer 提交链执行顺序；步骤个体不构成公共契约） */
export const SUBMIT_STEPS = [
  recomputeLinkageStep,
  computeStatesStep,
  validateFieldsStep,
  projectSubmittableStep,
  buildPayloadStep,
] as const;

export type SubmitPipelineResult =
  | { ok: true; payload: SubmitPayload }
  | { ok: false; issues: Record<string, string> };

/**
 * headless 组合入口（E16 / §3.7.4 L3 深度接管）：联动重算 → 状态解析 → 内置校验 →
 * 可提交性投影 → normalize → 载荷组装。oracle 锚——与 DynamicForm 内置链产物逐字段
 * 一致（DynamicForm 提交链直接消费本入口，构造性一致）。
 */
export function runSubmitPipeline(
  pkg: RenderPackage,
  values: FieldValues,
  options?: { comment?: string },
): SubmitPipelineResult {
  let draft: SubmitDraft = {
    pkg,
    values,
    effects: evaluateLinkage(pkg.linkage, values, collectDataTypes(pkg)),
    states: {},
    issues: {},
    main: {},
    subtables: [],
    clearedKeys: new Set(),
    comment: options?.comment,
  };
  for (const step of SUBMIT_STEPS) {
    draft = step(draft);
    // 校验不过即中止（不进投影/载荷组装——校验拒绝是管线职责，§3.7.2 提交链挂点）
    if (Object.keys(draft.issues).length > 0) break;
  }
  if (Object.keys(draft.issues).length > 0) {
    return { ok: false, issues: draft.issues };
  }
  if (draft.payload === undefined) {
    // SUBMIT_STEPS 全量执行后 payload 必已组装（buildPayloadStep 收尾）；防御不可达
    throw new Error("submit pipeline terminated before payload assembly");
  }
  return { ok: true, payload: draft.payload };
}
