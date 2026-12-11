/**
 * @kortex/form-designer 公共 API 白名单（权威 = 导出面
 * 实现细节退出公共面，深路径 import 不许）。P5.0 = model/ + shared/ 纯函数层；
 * P5.1–P5.4 = property/ panel/ 组件面（受控形态——数据经 FormDesignContext / props
 * 注入，包内零 HTTP）。类型面 re-export 自 form-runtime 白名单（设计态产物即版本
 * 快照输入，原仓形态保留）。
 */

/* ---------- model/schema：字段构建与组件兼容性 ---------- */
export {
  FIELD_KEY_PATTERN,
  FIELD_KEY_REGEX,
  compatibleWidgets,
  createField,
  dataTypeLabel,
  nextFieldKey,
} from "./model/schema";
export type { CreateFieldInput, DictBinding } from "./model/schema";

/* ---------- model/field-tree：索引路径基元 + 分节投影 + 统计拍平 + 选中修正 ---------- */
export {
  adjustAfterMove,
  adjustAfterRemove,
  appendAt,
  canNestSubtable,
  emptyContainerKeys,
  fieldStats,
  findField,
  flattenFields,
  moveAt,
  referencedDictKeys,
  removeAt,
  semanticSummary,
  siblingsOf,
  tableSections,
  updateAt,
} from "./model/field-tree";
export type { FieldPath, FieldRow, SemanticSummary, TableSection } from "./model/field-tree";

/* ---------- model/rows-fields：树扁双向转换 + 读侧过滤 ---------- */
export {
  fieldsToRows,
  filterDeprecatedRows,
  rowsToFields,
  withoutEmptyValues,
} from "./model/rows-fields";
export type { FormFieldRow } from "./model/rows-fields";

/* ---------- model/blocks：内容块目录基元（声明/资产链前端面）---------- */
export {
  addBlock,
  blockFields,
  blockGroups,
  blockOf,
  isBlockEmpty,
  moveFieldToBlock,
  nextBlockKey,
  removeBlock,
  renameBlock,
  reorderBlocks,
} from "./model/blocks";
export type { BlockFieldGroup } from "./model/blocks";

/* ---------- model/layout：块列数与字段跨列 ---------- */
export {
  MAX_BLOCK_COLUMNS,
  applyFieldSpans,
  blockColumnsOf,
  clampFieldSpans,
  clampSpan,
  fieldSpansOf,
  setBlockColumns,
} from "./model/layout";

/* ---------- model/linkage：联动规则 parse/serialize ---------- */
export {
  EFFECT_OPTIONS,
  coerceScalar,
  conditionValueOf,
  draftToRule,
  operatorsFor,
  parseCondition,
  ruleSummary,
} from "./model/linkage";
export type {
  CondRow,
  ConditionOperator,
  ConditionValue,
  FieldCandidate,
  LinkageEffect,
  RuleDraft,
} from "./model/linkage";

/* ---------- model/binding：绑定完备性 + 共表守门 ---------- */
export {
  bindingCompleteness,
  leafFields,
  pruneBindings,
  tableOccupiedByOther,
} from "./model/binding";
export type { FieldBinding } from "./model/binding";

/* ---------- shared ---------- */
export { SQL_KEYWORDS, isSqlKeyword } from "./shared/sql-keywords";
export { parseAggRules } from "./shared/agg-rules";
export type { AggRule } from "./shared/agg-rules";
export { newRowKey, reconcileRowKeys } from "./shared/row-key";

/* ---------- property/：属性面板组件面（P5.1–P5.3；——卡与编辑器实现细节不外露）---------- */
export { PropertyPanel, stableText } from "./property/property-panel";
export type { PropertyPanelProps } from "./property/property-panel";
export type { CardAspect, CardMeta } from "./property/card-registry";
export type {
  DictKeyOption,
  FormDesignContext,
  PropertyCardProps,
  PublishConfigDraft,
  StorageColumnEntry,
  StorageTableEntry,
} from "./property/property-card";

/* ---------- panel/：组件面板与分节表（P5.4）---------- */
export { AddFieldDialog } from "./panel/add-field-dialog";
export type { AddFieldDialogProps } from "./panel/add-field-dialog";
export { FieldListCard } from "./panel/field-list-card";
export type { FieldListCardProps } from "./panel/field-list-card";
export { WidgetPanel } from "./panel/widget-panel";
export type { WidgetPanelProps } from "./panel/widget-panel";

/* ---------- 类型 re-export（自 form-runtime 白名单）---------- */
export type {
  DataType,
  DefaultWidgetMap,
  DictStructure,
  FormBlockDef,
  FormDesignSchema,
  FormFieldDef,
  WidgetMeta,
} from "@kortex/form-runtime";
