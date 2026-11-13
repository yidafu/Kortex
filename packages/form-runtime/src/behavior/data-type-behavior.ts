/**
 * DataTypeBehavior 策略族（§3.2-2 Strategy——一 dataType 一对象）。
 *
 * 原仓 ≥6 处 dataType switch（normalize.ts / validate.ts / condition.ts 空值 /
 * render-package.ts 默认值 / designer 属性卡分组）收敛为 1 处注册表查表；
 * `satisfies Record<DataType, DataTypeBehavior>` 编译期强制封闭集完备——新增
 * dataType 漏注册即 typecheck 红。行为锚点 = 原 switch 分支逐条搬运（date 裸日期
 * 串字面直取 U10 major-4、enum_multi 去重排序、attachment fileKey 去重、数值字符串
 * 互通等注释随代码迁移）。
 */

import type { DataType } from "./data-type";
import { message } from "../messages";
import type { DictOption, FieldConfig, FormFieldDef } from "../contract/schema";
import { staticDictOptions } from "../widgets/shared";

/** 行为族（属性卡分组提示的运行时等价物——原 property-validation-card TEXTUAL/NUMERIC Set） */
export type DataTypeFamily =
  | "textual"
  | "numeric"
  | "temporal"
  | "choice"
  | "reference"
  | "attachment"
  | "boolean"
  | "subtable";

export interface DataTypeBehavior {
  /** 提交规范化（原 normalize.ts switch 分支） */
  normalize(field: FormFieldDef, value: unknown): unknown;
  /** 格式校验（原 validate.ts 分派；通过返回 null，否则返回提示文案） */
  validateFormat?(field: FormFieldDef, value: unknown): string | null;
  /** 空值判定（原 condition.ts:60 分派，联动条件用） */
  isEmpty(value: unknown): boolean;
  /** 默认值形态（原 render-package.ts:34 分派；无形态/非法值返回 undefined 不造默认） */
  defaultValueShape(field: FormFieldDef): unknown;
  family: DataTypeFamily;
}

/* ---------- 公共辅助（原 normalize.ts:27-53） ---------- */

function toNumber(value: unknown): number | null {
  if (typeof value === "number") return Number.isFinite(value) ? value : null;
  if (typeof value === "string" && value.trim() !== "") {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
}

function toDateParts(value: unknown): { date: Date | null; iso: string | null } {
  if (value instanceof Date) {
    return Number.isNaN(value.getTime())
      ? { date: null, iso: null }
      : { date: value, iso: value.toISOString() };
  }
  if (typeof value === "number") {
    const date = new Date(value);
    return { date, iso: date.toISOString() };
  }
  if (typeof value === "string" && value.trim() !== "") {
    const date = new Date(value);
    return Number.isNaN(date.getTime())
      ? { date: null, iso: null }
      : { date, iso: date.toISOString() };
  }
  return { date: null, iso: null };
}

/** 精度默认（M03 §2.3：money 默认 2 位，decimal 存储标度 decimal(20,6)） */
export function precisionOf(field: FormFieldDef): number {
  const explicit = field.fieldConfig?.precision;
  if (typeof explicit === "number") return explicit;
  return field.dataType === "money" ? 2 : field.dataType === "decimal" ? 6 : 0;
}

/** 静态选项合法值集（enum 族格式校验公共收口） */
function optionCodesOf(config: FieldConfig): Set<string> {
  const options: DictOption[] = staticDictOptions(config.options);
  return new Set(options.map((option) => option.code));
}

/** 裸日期边界展开（minDate 取当日零点、maxDate 取当日末日；已带时刻的边界原样解析） */
function dayBoundary(text: string, endOfDay: boolean): string {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(text.trim())) return text;
  return endOfDay ? `${text.trim()}T23:59:59.999` : `${text.trim()}T00:00:00`;
}

/** 文本长度统一 raw length 口径（U10 minor-13：与服务端同为 text.length——trim 后比对会让前后空格绕过最小长度） */
function lengthViolation(value: unknown, config: FieldConfig): string | null {
  const text = String(value);
  if (config.minLength !== undefined && text.length < config.minLength) {
    return message("formRuntime.validateMinLength", { count: config.minLength });
  }
  if (config.maxLength !== undefined && text.length > config.maxLength) {
    return message("formRuntime.validateMaxLength", { count: config.maxLength });
  }
  return null;
}

function numericValidate(integer: boolean): (field: FormFieldDef, value: unknown) => string | null {
  return (_field, value) => {
    const config = _field.fieldConfig ?? {};
    const num = typeof value === "number" ? value : Number(String(value).trim());
    if (!Number.isFinite(num)) return message("formRuntime.validateNumber");
    if (integer && !Number.isInteger(num)) return message("formRuntime.validateInteger");
    if (config.min !== undefined && num < config.min)
      return message("formRuntime.validateMin", { value: config.min });
    if (config.max !== undefined && num > config.max)
      return message("formRuntime.validateMax", { value: config.max });
    return null;
  };
}

/** 可选区间校验（U10 minor-9）：裸日期边界按本地零点/末日整日参与比较；无法解析交服务端权威 */
function temporalValidate(_field: FormFieldDef, value: unknown): string | null {
  const config = _field.fieldConfig ?? {};
  const time = Date.parse(String(value));
  if (Number.isNaN(time)) return null;
  if (config.minDate !== undefined) {
    const min = Date.parse(dayBoundary(config.minDate, false));
    if (!Number.isNaN(min) && time < min) {
      return message("formRuntime.validateMinDate", { value: config.minDate });
    }
  }
  if (config.maxDate !== undefined) {
    const max = Date.parse(dayBoundary(config.maxDate, true));
    if (!Number.isNaN(max) && time > max) {
      return message("formRuntime.validateMaxDate", { value: config.maxDate });
    }
  }
  return null;
}

/** pattern 校验仅对文本族生效；非法正则交服务端兜底，前端不因配置错误阻塞 */
function patternValidate(field: FormFieldDef, value: unknown): string | null {
  const pattern = field.fieldConfig?.pattern;
  if (pattern === undefined) return null;
  try {
    if (!new RegExp(pattern).test(String(value))) return message("formRuntime.validatePattern");
  } catch {
    return null;
  }
  return null;
}

/** trim 归一（string/address/person/org/region/enum/richtext/text 家族共用） */
function trimNormalize(_field: FormFieldDef, value: unknown): unknown {
  return typeof value === "string" ? value.trim() : value;
}

function trimFamilyText(): Pick<DataTypeBehavior, "normalize" | "validateFormat" | "isEmpty"> {
  return {
    normalize: trimNormalize,
    validateFormat: (field, value) => lengthViolation(value, field.fieldConfig ?? {}),
    isEmpty: (value) =>
      value === null || value === undefined
        ? true
        : typeof value === "string"
          ? value.trim() === ""
          : false,
  };
}

function multiCodeNormalize(_field: FormFieldDef, value: unknown): unknown {
  if (!Array.isArray(value)) return value;
  return Array.from(new Set(value.map((item) => String(item)))).sort();
}

function multiDefault(raw: unknown): unknown {
  const list = Array.isArray(raw) ? raw : String(raw).split(",");
  const codes = list.map((item) => String(item).trim()).filter((item) => item !== "");
  return codes.length > 0 ? codes : undefined;
}

const arrayEmpty = (value: unknown): boolean =>
  value === null || value === undefined ? true : Array.isArray(value) ? value.length === 0 : true;

/* ---------- 策略注册表（satisfies 编译期强制封闭集完备） ---------- */

export const DATA_TYPE_BEHAVIORS = {
  string: {
    ...trimFamilyText(),
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    validateFormat: (field, value) =>
      lengthViolation(value, field.fieldConfig ?? {}) ?? patternValidate(field, value),
    family: "textual",
  },
  text: {
    ...trimFamilyText(),
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    validateFormat: (field, value) =>
      lengthViolation(value, field.fieldConfig ?? {}) ?? patternValidate(field, value),
    family: "textual",
  },
  integer: {
    normalize: (_field, value) => {
      const parsed = toNumber(value);
      return parsed === null ? value : Math.trunc(parsed);
    },
    validateFormat: numericValidate(true),
    isEmpty: (value) => value === null || value === undefined,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      const num = typeof raw === "number" ? raw : Number(String(raw).trim());
      return Number.isFinite(num) ? num : undefined;
    },
    family: "numeric",
  },
  decimal: {
    normalize: (field, value) => {
      const parsed = toNumber(value);
      if (parsed === null) return value;
      return Number(parsed.toFixed(precisionOf(field)));
    },
    validateFormat: numericValidate(false),
    isEmpty: (value) => value === null || value === undefined,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      const num = typeof raw === "number" ? raw : Number(String(raw).trim());
      return Number.isFinite(num) ? num : undefined;
    },
    family: "numeric",
  },
  money: {
    normalize: (field, value) => {
      const parsed = toNumber(value);
      if (parsed === null) return value;
      return Number(parsed.toFixed(precisionOf(field)));
    },
    validateFormat: numericValidate(false),
    isEmpty: (value) => value === null || value === undefined,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      const num = typeof raw === "number" ? raw : Number(String(raw).trim());
      return Number.isFinite(num) ? num : undefined;
    },
    family: "numeric",
  },
  boolean: {
    normalize: (_field, value) => {
      if (typeof value === "boolean") return value;
      if (value === "true" || value === 1) return true;
      if (value === "false" || value === 0) return false;
      return value;
    },
    isEmpty: (value) => value === null || value === undefined,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === true || raw === "true") return true;
      if (raw === false || raw === "false") return false;
      return undefined;
    },
    family: "boolean",
  },
  date: {
    normalize: (_field, value) => {
      // 裸日期串（YYYY-MM-DD 前缀）字面直取——非瞬时值不做时区换算（U10 major-4：
      // new Date("YYYY-MM-DD") 按 UTC 午夜解析再换算本地，UTC 以西时区日期前漂一天）
      if (typeof value === "string") {
        const literal = /^(\d{4}-\d{2}-\d{2})/.exec(value.trim());
        if (literal !== null) return literal[1];
      }
      const { date } = toDateParts(value);
      if (!date) return value;
      const offsetMs = date.getTime() - date.getTimezoneOffset() * 60_000;
      return new Date(offsetMs).toISOString().slice(0, 10);
    },
    validateFormat: temporalValidate,
    isEmpty: (value) =>
      value === null || value === undefined
        ? true
        : typeof value === "string"
          ? value.trim() === ""
          : false,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    family: "temporal",
  },
  datetime: {
    normalize: (_field, value) => {
      const { iso } = toDateParts(value);
      return iso ?? value;
    },
    validateFormat: temporalValidate,
    isEmpty: (value) =>
      value === null || value === undefined
        ? true
        : typeof value === "string"
          ? value.trim() === ""
          : false,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    family: "temporal",
  },
  enum: {
    ...trimFamilyText(),
    validateFormat: (field, value) => {
      const codes = optionCodesOf(field.fieldConfig ?? {});
      if (codes.size === 0) return null;
      const selected = Array.isArray(value) ? value.map(String) : [String(value)];
      if (selected.some((code) => !codes.has(code)))
        return message("formRuntime.validateOptionInvalid");
      return null;
    },
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    family: "choice",
  },
  enum_multi: {
    normalize: multiCodeNormalize,
    validateFormat: (field, value) => {
      const codes = optionCodesOf(field.fieldConfig ?? {});
      if (codes.size === 0) return null;
      const selected = Array.isArray(value) ? value.map(String) : [String(value)];
      if (selected.some((code) => !codes.has(code)))
        return message("formRuntime.validateOptionInvalid");
      return null;
    },
    isEmpty: arrayEmpty,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return multiDefault(raw);
    },
    family: "choice",
  },
  attachment: {
    normalize: (_field, value) => {
      if (!Array.isArray(value)) return value;
      // fileKey 去重（原 normalize.ts attachment 分支锚点）
      const seen = new Set<string>();
      const out: unknown[] = [];
      for (const item of value) {
        const key =
          typeof item === "object" && item !== null
            ? String((item as { fileKey?: unknown }).fileKey ?? "")
            : String(item);
        if (key !== "" && seen.has(key)) continue;
        seen.add(key);
        out.push(item);
      }
      return out;
    },
    validateFormat: (field, value) => {
      const files = Array.isArray(value) ? value : [];
      const maxCount = field.fieldConfig?.maxCount;
      if (maxCount !== undefined && files.length > maxCount) {
        return message("formRuntime.validateFileMaxCount", { count: maxCount });
      }
      return null;
    },
    isEmpty: arrayEmpty,
    defaultValueShape: () => undefined,
    family: "attachment",
  },
  richtext: {
    ...trimFamilyText(),
    defaultValueShape: () => undefined,
    family: "textual",
  },
  person: {
    ...trimFamilyText(),
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    family: "reference",
  },
  person_multi: {
    normalize: multiCodeNormalize,
    isEmpty: arrayEmpty,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return multiDefault(raw);
    },
    family: "reference",
  },
  org: {
    ...trimFamilyText(),
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    family: "reference",
  },
  org_multi: {
    normalize: multiCodeNormalize,
    isEmpty: arrayEmpty,
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return multiDefault(raw);
    },
    family: "reference",
  },
  geo_point: {
    normalize: (_field, value) => value,
    isEmpty: (value) =>
      typeof value !== "object" || value === null || Object.keys(value as object).length === 0,
    defaultValueShape: () => undefined,
    family: "reference",
  },
  address: {
    ...trimFamilyText(),
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    validateFormat: (field, value) =>
      lengthViolation(value, field.fieldConfig ?? {}) ?? patternValidate(field, value),
    family: "textual",
  },
  region: {
    ...trimFamilyText(),
    defaultValueShape: (field) => {
      const raw = field.fieldConfig?.defaultValue;
      if (raw === undefined || raw === null || raw === "") return undefined;
      return typeof raw === "string" ? raw : String(raw);
    },
    family: "reference",
  },
  subtable: {
    normalize: (field, value) => {
      if (!Array.isArray(value)) return value;
      const children = field.children ?? [];
      return value.map((row) => normalizeRow(row, children));
    },
    validateFormat: (field, value) => {
      const rows = Array.isArray(value) ? value : [];
      const maxRows = field.fieldConfig?.maxRows;
      if (maxRows !== undefined && rows.length > maxRows) {
        return message("formRuntime.maxRowsNote", { count: maxRows });
      }
      return null;
    },
    isEmpty: arrayEmpty,
    defaultValueShape: () => undefined,
    family: "subtable",
  },
} satisfies Record<DataType, Omit<DataTypeBehavior, never>>;

/** 行归一（normalizeRow 原逻辑：行身份键先置、空格缺省不出线、未知键保留） */
function normalizeRow(row: unknown, children: readonly FormFieldDef[]): Record<string, unknown> {
  if (row === null || typeof row !== "object") return {};
  const source = row as Record<string, unknown>;
  const out: Record<string, unknown> = {};
  // 行身份键先置（行携 rowId = 更新、缺省 = 新增——M05 §4.2 行约定）：
  // 字段列不遮蔽身份键（服务端 cells 组装同样剔除 rowId 列）
  if (source.rowId !== undefined) out.rowId = source.rowId;
  for (const child of children) {
    if (child.key === "rowId") continue;
    const cell = source[child.key];
    // 空格缺省不出线：线契约 Map 拒 null（42201），清值语义 = 键缺席 + clearedKeys 声明
    if (cell === null || cell === undefined) continue;
    out[child.key] = behaviorOf(child).normalize(child, cell);
  }
  // 未知键原样保留（null 同拒）
  for (const [key, val] of Object.entries(source)) {
    if (!(key in out) && val !== null && val !== undefined) out[key] = val;
  }
  return out;
}

/** 策略查表（封闭集完备由 satisfies 保证；未知值兜底透传——防御外部脏数据） */
export function behaviorOf(field: FormFieldDef): DataTypeBehavior {
  const behavior = DATA_TYPE_BEHAVIORS[field.dataType];
  if (behavior !== undefined) return behavior;
  return {
    normalize: (_field, value) => value,
    isEmpty: (value) => value === null || value === undefined,
    defaultValueShape: () => undefined,
    family: "textual",
  };
}

/** 单字段提交值规范化（无法解析的值原样透传——服务端字段级校验权威，前端不静默改写） */
export function normalizeValue(field: FormFieldDef, value: unknown): unknown {
  if (value === null || value === undefined) return value;
  return behaviorOf(field).normalize(field, value);
}

/**
 * 非空判定（与提交规范化同口径：trim 后空串 / 空数组 / 空 geo 对象视为空）。
 * 必填校验（pipeline validateFields）消费。
 */
export function isEmptyValue(field: FormFieldDef, value: unknown): boolean {
  if (value === null || value === undefined) return true;
  return behaviorOf(field).isEmpty(value);
}

/**
 * 格式校验：通过返回 null，否则返回 zh-CN 提示文案。
 * 空值不做格式校验（必填由提交管线单独判定）。
 */
export function validateFieldFormat(field: FormFieldDef, value: unknown): string | null {
  if (isEmptyValue(field, value)) return null;
  return behaviorOf(field).validateFormat?.(field, value) ?? null;
}

/** 静态默认值形态归一（M03 §2.2；无形态字段与非法值返回 undefined 不造默认） */
export function defaultValueFor(field: FormFieldDef): unknown {
  const raw: unknown = field.fieldConfig?.defaultValue;
  if (raw === undefined || raw === null || raw === "") return undefined;
  return behaviorOf(field).defaultValueShape(field);
}
