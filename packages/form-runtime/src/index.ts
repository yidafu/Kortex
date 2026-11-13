/**
 * @kortex/form-runtime 公共 API 白名单（§3.3——约 30 符号，替代原仓 ~90 全量导出）。
 *
 * 消费方需要内部能力时显式深路径 import 并自行承担漂移风险（约定写进包 README）。
 * 结构（§3.1）：contract / registry / engine / behavior / condition / dict / pipeline /
 * subtable / widgets——目录即依赖方向，index 只白名单转发。
 */

/* ---------- 入口组件 ---------- */
export { DynamicForm } from "./engine/DynamicForm";
export type {
  DynamicFormHandle,
  DynamicFormProps,
  FieldError,
  SubmitHelpers,
  ValueGuard,
} from "./engine/DynamicForm";

/* ---------- 渲染契约 ---------- */
export type {
  FileTransferPort,
  PickerKind,
  PickerOption,
  PickerOptionsPort,
  SubtableCellProps,
  UploadedFileMeta,
  WidgetComponent,
  WidgetRenderContext,
  WidgetRegistry,
} from "./contract/widget-contract";
export { useWidgetRuntime, WidgetRuntimeContext } from "./contract/widget-contract";

/* ---------- 注册表 ---------- */
export { resolveWidget } from "./registry/widget-registry";
export type { WidgetResolution } from "./registry/widget-registry";
export { defaultWidgetMapOf, createHttpFormMetaLoader } from "./registry/form-meta";
export type {
  DefaultWidgetMap,
  FormMetaAggregate,
  FormMetaLoaderOptions,
} from "./registry/form-meta";
export { DATA_TYPE_BEHAVIORS, behaviorOf } from "./behavior/data-type-behavior";
export type { DataTypeBehavior, DataTypeFamily } from "./behavior/data-type-behavior";

/* ---------- 字典支撑 ---------- */
export type { DictBatchLoader, DictLoader, HttpDictLoaderOptions } from "./dict/dict";
export {
  createBatchDictLoader,
  createHttpDictLoader,
  dictStructureOf,
  flattenDictOptions,
} from "./dict/dict";

/* ---------- 数据契约 ---------- */
export type {
  DictStructure,
  FieldConfig,
  FormBlockDef,
  FormDesignSchema,
  FormFieldDef,
  LayoutBlock,
  LayoutSnapshot,
  MaskPolicyEntry,
  NodeContext,
  RenderBindingRef,
  RenderFormRef,
  RenderPackage,
  RowOperationFlags,
  SensitiveLevel,
  SemanticRole,
  SubtableData,
  WidgetMeta,
} from "./contract/schema";
export type { SubmitPayload, SubtablePayload, ViewMode } from "./contract/submit";
export { DATA_TYPES, isDataType } from "./behavior/data-type";
export type { DataType } from "./behavior/data-type";
export type { FieldStates, FieldRenderState, LayoutSection } from "./engine/field-states";

/* ---------- 条件模型（designer 联动卡同源消费） ---------- */
export type {
  ConditionNode,
  LeafOperator,
  LinkageEffect,
  LinkageRule,
  RowQuantifier,
} from "./condition/model";

/* ---------- 纯函数面（L3 headless 组合 + 组件测试沙箱） ---------- */
export { evaluateCondition, evaluateLinkage, isConditionHit } from "./condition/evaluate";
export type { FieldValues, LinkageEffects } from "./condition/evaluate";
export {
  computeFieldStates,
  expandBlockSections,
  expandLayout,
  isFieldRequired,
} from "./engine/field-states";
export { runSubmitPipeline } from "./pipeline/submit-pipeline";
export type { SubmitPipelineResult } from "./pipeline/submit-pipeline";
export { coerceRenderPackage, initialValues, optionsForField } from "./engine/render-package";
export { collectDataTypes, collectDictKeys } from "./contract/schema";
export {
  normalizeValue,
  validateFieldFormat,
  isEmptyValue,
  defaultValueFor,
} from "./behavior/data-type-behavior";
export { sanitizeRichText } from "./sanitize";
export { schemaToFormFields } from "./json-schema";
