/**
 * 内置 widget 组件实现的公共纯辅助（非组件；各 widget 组件见本目录同名文件）。
 *
 * K2 口径（2026-12-06 基础组件单源裁定）：内置组件直接消费 @kortex/ui 基线组件——视觉
 * 随 ui 单点演进；应用层仍可经叠加注册表整体替换组件（§3.2-1 E11 通道）；本目录只承担
 * 行为与值契约。
 */

import type { DictOption } from "../contract/schema";
import type { WidgetRenderContext } from "../contract/widget-contract";

/* ---------- 公共 ---------- */

export function valueToText(value: unknown): string {
  return value === null || value === undefined ? "" : String(value);
}

/** 表单值 → 已选 code 数组（数组值逐项 String 化，非数组视为空选） */
export function selectedCodes(value: unknown): string[] {
  return Array.isArray(value) ? value.map(String) : [];
}

/** 多选数组值换算（勾选加入/取消移除，保持既有顺序在前；树面板/复选组/多选公共收口） */
export function toggleInCodes(codes: readonly string[], code: string, checked: boolean): string[] {
  return checked ? [...codes, code] : codes.filter((item) => item !== code);
}

/** 树形条目的展示标签（选中回显用）：原始项 label 直出（tree-select 系/级联公共收口） */
export function displayLabelOf(
  items: readonly { code: string; label: string }[],
  code: string,
): string | undefined {
  return items.find((item) => item.code === code)?.label;
}

/** 静态选项 → 字典选项投影（code/path/leaf；格式校验与 widgets 渲染公共收口） */
export function staticDictOptions(options: unknown): DictOption[] {
  if (!Array.isArray(options)) return [];
  return options.map((option) => ({
    code: String(option.value),
    path: String(option.label),
    leaf: true,
  }));
}

function staticOptions(config: WidgetRenderContext["config"]): DictOption[] {
  return staticDictOptions(config?.options);
}

/** 字典选项优先，静态选项兜底 */
function optionsOf(ctx: WidgetRenderContext): DictOption[] {
  return ctx.dictOptions ?? staticOptions(ctx.config);
}

export function selectOptions(ctx: WidgetRenderContext): DictOption[] {
  return optionsOf(ctx);
}

export function dateTextOf(value: unknown): string {
  if (value === null || value === undefined) return "";
  if (value instanceof Date) {
    return Number.isNaN(value.getTime()) ? "" : localDateText(value);
  }
  const text = String(value).trim();
  if (text === "") return "";
  // 裸日期串（YYYY-MM-DD）字面直取——非瞬时值，不做时区换算
  if (/^\d{4}-\d{2}-\d{2}$/.test(text)) return text;
  const parsed = new Date(text);
  // 带时间/时区后缀的串解析后取本地日期部分（"存 UTC 显本地"——Z 形串经本地时区
  // 换算，UTC 以西时区不漂移前一天）；无法解析原样截断交服务端权威
  return Number.isNaN(parsed.getTime()) ? text.slice(0, 10) : localDateText(parsed);
}

/**
 * datetime 字段回显文本（datetime-local 控件值形态 YYYY-MM-DDTHH:mm，U10 critical-8）。
 * 提交链统一"存 UTC"（normalizeValue → ISO Z 串），回显把时刻换算为本地时间显示，
 * 不再 slice(0,16) 把 UTC 串当本地——每次"存→显→重提交"回环按时区漂移。无时区后缀的
 * 墙钟串按本地解析直显。
 */
export function datetimeTextOf(value: unknown): string {
  if (value === null || value === undefined) return "";
  const date =
    value instanceof Date
      ? value
      : typeof value === "number"
        ? new Date(value)
        : new Date(String(value).trim());
  if (Number.isNaN(date.getTime())) return String(value).trim().slice(0, 16);
  return `${localDateText(date)}T${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

function pad2(n: number): string {
  return String(n).padStart(2, "0");
}

function localDateText(date: Date): string {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`;
}
