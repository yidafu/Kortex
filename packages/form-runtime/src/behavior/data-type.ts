/**
 * dataType 封闭集（kx_form_field.data_type——D20：封闭集不开放注册）。
 *
 * 20 值口径与契约（openapi/design.yaml DataType 枚举 = api-client 生成
 * components["schemas"]["DataType"]）及 kortex-design WidgetSeedCatalog.closedDataTypeSet
 * 三方同源；本文件经 `satisfies` 以契约类型编译期强制对齐——契约演进漏改即 typecheck 红。
 * C5 批注记：解锁批初稿的 20 值（time/multiEnum/dict/geo/phone/…）与契约不符，
 * P4 落码按契约修正（行为族随 behavior/data-type-behavior 展开）。
 */

import type { components } from "@kortex/api-client";

/** 契约 DataType 枚举（生成类型直采——契约优先，规则 1） */
export type DataType = components["schemas"]["DataType"];

export const DATA_TYPES = [
  "string",
  "text",
  "integer",
  "decimal",
  "money",
  "boolean",
  "date",
  "datetime",
  "enum",
  "enum_multi",
  "attachment",
  "richtext",
  "person",
  "person_multi",
  "org",
  "org_multi",
  "geo_point",
  "address",
  "region",
  "subtable",
] as const satisfies readonly DataType[];

export function isDataType(value: unknown): value is DataType {
  return typeof value === "string" && (DATA_TYPES as readonly string[]).includes(value);
}
