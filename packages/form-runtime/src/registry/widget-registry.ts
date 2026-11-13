/**
 * widget 映射注册表（FE §8.3 / D20 渲染降级链）。
 *
 * widget_key → 本包组件封装；解析链：显式映射（含叠加注册表）→ dataType 默认组件
 * （form-meta default_for 投影注入，真相归一见 ./form-meta——静态副本废止）→
 * 终端兜底（input）。未知/停用 widget 一律降级、不白屏，与第三方前端同一降级规则。
 */

import type { DataType } from "../behavior/data-type";
import type { WidgetComponent, WidgetRegistry } from "../contract/widget-contract";
import { builtinRegistry, TERMINAL_WIDGET } from "./builtin-widgets";
import type { DefaultWidgetMap } from "./form-meta";

export { WidgetRuntimeContext, useWidgetRuntime } from "../contract/widget-contract";
export type {
  FileTransferPort,
  PickerKind,
  PickerOption,
  PickerOptionsPort,
  SubtableCellProps,
  WidgetComponent,
  WidgetRegistry,
  WidgetRenderContext,
} from "../contract/widget-contract";
export type { DefaultWidgetMap, FormMetaAggregate } from "./form-meta";

export interface WidgetResolution {
  component: WidgetComponent;
  /** 实际命中的 widget 键（降级时 ≠ 请求键） */
  widgetKey: string;
  /** 是否发生降级 */
  degraded: boolean;
}

/**
 * 叠加注册表合并缓存（FE-PKG-07）：resolveWidget 位于字段渲染热路径（每字段每键击
 * 各一次），逐调用重建 merged 对象是纯浪费——按叠加注册表引用作 WeakMap 缓存（应用
 * 级/插件注册表为挂载期稳定引用，命中即复用）；未提供叠加注册表时直接复用内置表、
 * 不产生拷贝。缓存键随注册表对象回收，无泄漏面；注册表挂载后被原地变更不在契约内
 * （应整体替换引用）。
 */
const mergedRegistryCache = new WeakMap<WidgetRegistry, WidgetRegistry>();

function mergedRegistryOf(registry: WidgetRegistry | undefined): WidgetRegistry {
  if (!registry) return builtinRegistry;
  const hit = mergedRegistryCache.get(registry);
  if (hit) return hit;
  const merged = { ...builtinRegistry, ...registry };
  mergedRegistryCache.set(registry, merged);
  return merged;
}

/**
 * 降级链解析：显式叠加注册表优先（插件/应用级自定义）→ 内置注册表 →
 * dataType 默认组件（form-meta 注入；未注入维度跳级）→ 终端兜底（input）。
 * 查找一律 Object.hasOwn 判定（U10 minor-8：widget key 为 constructor/toString/valueOf
 * 时命中原型成员会绕过 D20 降级白屏——自有属性才可作注册表命中）。
 */
export function resolveWidget(input: {
  widget: string;
  dataType: DataType;
  registry?: WidgetRegistry;
  /** dataType 默认组件映射（form-meta default_for 投影；真相唯一源 = 后端注册表） */
  defaultWidgets?: DefaultWidgetMap;
}): WidgetResolution {
  const merged = mergedRegistryOf(input.registry);

  const direct = Object.hasOwn(merged, input.widget) ? merged[input.widget] : undefined;
  if (direct) return { component: direct, widgetKey: input.widget, degraded: false };

  const defaultKey = input.defaultWidgets?.[input.dataType];
  if (defaultKey !== undefined) {
    const byDataType = Object.hasOwn(merged, defaultKey) ? merged[defaultKey] : undefined;
    if (byDataType) {
      return {
        component: byDataType,
        widgetKey: defaultKey,
        degraded: defaultKey !== input.widget,
      };
    }
  }

  const terminal = Object.hasOwn(merged, TERMINAL_WIDGET) ? merged[TERMINAL_WIDGET] : undefined;
  return {
    component: terminal ?? mergedRegistryOf(undefined)[TERMINAL_WIDGET]!,
    widgetKey: TERMINAL_WIDGET,
    degraded: true,
  };
}
