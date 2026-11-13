/**
 * config_schema（JSON Schema 子集）→ FormFieldDef[]（FE §9.1）。
 *
 * 属性面板 = config_schema → 表单：每类 widget 的配置项由注册表 config_schema
 * 驱动自动渲染，复用 form-runtime 的 schema→表单管线，新增组件类型零前端开发
 * 即可获得属性面板（D20）。仅支持 JSON Schema 的常用子集，未识别的构造跳过
 * （服务端发布校验兜底）；schema 形态以 kx_form_widget.config_schema 实际下发货。
 *
 * widget 缺省按注入的默认组件映射（form-meta 真相，P5 属性面板传入）；未注入
 * 维度回落 input 终端——与渲染降级链同口径（静态 20 值默认表已废止，§3.2-1）。
 */

import type { DataType } from "./behavior/data-type";
import type { FieldConfig, FormFieldDef } from "./contract/schema";
import type { DefaultWidgetMap } from "./registry/form-meta";

interface JsonSchemaNode {
  type?: string | string[];
  title?: string;
  description?: string;
  enum?: unknown[];
  format?: string;
  default?: unknown;
  minimum?: number;
  maximum?: number;
  minLength?: number;
  maxLength?: number;
  pattern?: string;
  items?: JsonSchemaNode;
  properties?: Record<string, JsonSchemaNode>;
  required?: string[];
  [key: string]: unknown;
}

function toArray(type: string | string[] | undefined): string[] {
  if (type === undefined) return [];
  return Array.isArray(type) ? type : [type];
}

function dataTypeOf(node: JsonSchemaNode): DataType | null {
  const types = toArray(node.type);
  if (types.includes("boolean")) return "boolean";
  if (types.includes("integer")) return "integer";
  if (types.includes("number")) return "decimal";
  if (types.includes("array")) {
    const itemType = toArray(node.items?.type);
    return itemType.includes("string") ? "enum_multi" : null;
  }
  if (types.includes("string")) {
    if (Array.isArray(node.enum)) return "enum";
    if (node.format === "date") return "date";
    if (node.format === "date-time") return "datetime";
    return "string";
  }
  return null;
}

function fieldConfigOf(node: JsonSchemaNode): FieldConfig {
  const config: FieldConfig = {};
  if (node.minLength !== undefined) config.minLength = node.minLength;
  if (node.maxLength !== undefined) config.maxLength = node.maxLength;
  if (node.minimum !== undefined) config.min = node.minimum;
  if (node.maximum !== undefined) config.max = node.maximum;
  if (node.pattern !== undefined) config.pattern = node.pattern;
  if (Array.isArray(node.enum)) {
    config.options = node.enum.map((value) => ({
      value: String(value),
      label: String(value),
    }));
  }
  return config;
}

/**
 * config_schema 顶层 properties → 字段定义数组（保序）。
 * required 数组映射为字段 required；嵌套 object/array-of-object 跳过
 * （结构化配置编辑随属性面板深化）。
 */
export function schemaToFormFields(
  schema: Record<string, unknown> | null | undefined,
  options?: { defaultWidgets?: DefaultWidgetMap },
): FormFieldDef[] {
  if (!schema || typeof schema !== "object") return [];
  const root = schema as JsonSchemaNode;
  const properties = root.properties;
  if (!properties || typeof properties !== "object") return [];
  const required = new Set(Array.isArray(root.required) ? root.required.map(String) : []);

  const fields: FormFieldDef[] = [];
  for (const [key, rawNode] of Object.entries(properties)) {
    if (!rawNode || typeof rawNode !== "object") continue;
    const node = rawNode as JsonSchemaNode;
    const dataType = dataTypeOf(node);
    if (!dataType) continue;
    const label = typeof node.title === "string" && node.title !== "" ? node.title : key;
    fields.push({
      key,
      label,
      dataType,
      widget: options?.defaultWidgets?.[dataType] ?? "input",
      required: required.has(key),
      fieldConfig: fieldConfigOf(node),
      placeholder: typeof node.description === "string" ? node.description : undefined,
    });
  }
  return fields;
}
