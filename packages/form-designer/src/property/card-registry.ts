/**
 * 卡元数据注册表（FD3；表单域 §3.6 卡注册表承接——§2-10-1 card-registry 行）：
 * aspect → { component, mount(field, ctx) }，替代原 property-panel.tsx:181-335 硬编码
 * 挂载序列。装配期常量数组，顺序即卡序；新增卡零 panel 改动（§6-7）。
 * 卡体自带 CardShell 组壳（标题在卡内——多组卡如 semantic 自拼）；mount =
 * §2-3 挂载条件列代码化（§2-10-4⑨）：
 *   basic / widget / validation / semantic 恒挂；
 *   dict 段 = enum ∪ enum_multi；default 形态退场集 attachment / geo_point / subtable；
 *   storage = 非 subtable；options = 字典字段 ∧ 未绑字典；agg = 仅 subtable；
 *   compute = 非 subtable（§2-3「子表列不提供」——汇总走 agg）；linkage = 候选为空退场；
 *   config = widget 声明 configSchema（E13 动态挂载位）。
 */

import type { FormFieldDef, WidgetMeta } from "@kortex/form-runtime";
import type { FormDesignContext, PropertyCardComponent } from "./property-card";
import { BasicCard } from "./cards/basic-card";
import { WidgetCard } from "./cards/widget-card";
import { DictCard } from "./cards/dict-card";
import { DefaultCard } from "./cards/default-card";
import { StorageCard } from "./cards/storage-card";
import { OptionsCard } from "./cards/options-card";
import { ValidationCard } from "./cards/validation-card";
import { LinkageCard } from "./cards/linkage-card";
import { ComputeCard } from "./cards/compute-card";
import { AggCard } from "./cards/agg-card";
import { SemanticCard } from "./cards/semantic-card";
import { ConfigSchemaSegment } from "./config-schema-segment";

/** 卡切面（注册表键——11 卡 + configSchema 动态段第 12 挂载位，E13） */
export type CardAspect =
  | "basic"
  | "widget"
  | "dict"
  | "default"
  | "storage"
  | "options"
  | "validation"
  | "linkage"
  | "compute"
  | "agg"
  | "semantic"
  | "config";

export interface CardMeta {
  aspect: CardAspect;
  component: PropertyCardComponent;
  /** §2-3 挂载条件列代码化（§2-10-4⑨） */
  mount: (field: FormFieldDef, ctx: FormDesignContext) => boolean;
}

const isDictField = (field: FormFieldDef): boolean =>
  field.dataType === "enum" || field.dataType === "enum_multi";

/** 无静态默认值形态的字段（结构 / 文件 / 几何）：default 卡退场（原仓 UNSHAPED 集） */
const DEFAULT_UNSHAPED = new Set<string>(["attachment", "geo_point", "subtable"]);

function widgetMetaOf(field: FormFieldDef, widgets: readonly WidgetMeta[]): WidgetMeta | undefined {
  return widgets.find((item) => item.widgetKey === field.widget);
}

export const CARD_REGISTRY: readonly CardMeta[] = [
  { aspect: "basic", component: BasicCard, mount: () => true },
  { aspect: "widget", component: WidgetCard, mount: () => true },
  {
    aspect: "dict",
    component: DictCard,
    mount: (field) => isDictField(field),
  },
  {
    aspect: "default",
    component: DefaultCard,
    mount: (field) => !DEFAULT_UNSHAPED.has(field.dataType),
  },
  {
    aspect: "storage",
    component: StorageCard,
    mount: (field) => field.dataType !== "subtable",
  },
  {
    aspect: "options",
    component: OptionsCard,
    mount: (field) => isDictField(field) && field.dictKey === undefined,
  },
  { aspect: "validation", component: ValidationCard, mount: () => true },
  {
    aspect: "linkage",
    component: LinkageCard,
    mount: (_field, ctx) => ctx.fields.length > 0, // 候选为空退场（原仓 fields.length === 0 return null）
  },
  {
    aspect: "compute",
    component: ComputeCard,
    mount: (field) => field.dataType !== "subtable", // 子表列不提供——汇总走 agg
  },
  {
    aspect: "agg",
    component: AggCard,
    mount: (field) => field.dataType === "subtable", // 仅子表容器渲染
  },
  { aspect: "semantic", component: SemanticCard, mount: () => true },
  {
    aspect: "config",
    component: ConfigSchemaSegment,
    mount: (field, ctx) => (widgetMetaOf(field, ctx.widgets)?.configSchema ?? null) !== null,
  },
];
