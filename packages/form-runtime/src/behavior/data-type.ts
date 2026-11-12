/**
 * dataType 封闭集（kx_form_field.data_type——D20：封闭集不开放注册；20 值口径与
 * kortex-design WidgetSeedCatalog 对齐）。C5 批展开时随 behavior/ 包迁移补行为族。
 */
export const DATA_TYPES = [
  "string",
  "text",
  "integer",
  "decimal",
  "money",
  "boolean",
  "date",
  "datetime",
  "time",
  "enum",
  "multiEnum",
  "dict",
  "subtable",
  "array",
  "object",
  "geo",
  "phone",
  "email",
  "url",
  "json",
] as const;

export type DataType = (typeof DATA_TYPES)[number];

export function isDataType(value: unknown): value is DataType {
  return typeof value === "string" && (DATA_TYPES as readonly string[]).includes(value);
}
