/**
 * 默认组件真相归一（§3.2-1 关键改良）。
 *
 * 兼容矩阵/默认组件真相唯一源 = 后端 form-meta（GET /form-meta，D20 权威源直读）；
 * 原仓 default-widget.ts 的 DEFAULT_WIDGET_BY_DATA_TYPE 静态降级副本废止——降级链的
 * dataType 默认组件键来自 form-meta 的 default_for 声明（宿主预取后经
 * DynamicFormProps.defaultWidgets / resolveWidget.defaults 注入）；input 终端兜底保持
 * 静态常驻，离线不白屏语义不变。
 */

import type { components } from "@kortex/api-client";
import { createKortexClient } from "@kortex/api-client";
import type { DataType } from "../behavior/data-type";

/** form-meta 聚合载荷（契约生成类型直采） */
export type FormMetaAggregate = components["schemas"]["FormMetaAggregate"];

/** dataType → 默认组件键映射（form-meta.dataTypes[].defaultWidget 投影；未声明维度缺席） */
export type DefaultWidgetMap = Partial<Record<DataType, string>>;

/** GET /form-meta 聚合 → 默认组件映射（defaultWidget null/未声明维度不出键） */
export function defaultWidgetMapOf(meta: FormMetaAggregate): DefaultWidgetMap {
  const map: DefaultWidgetMap = {};
  for (const entry of meta.dataTypes) {
    if (entry.defaultWidget) {
      // 契约词表 = 小写字面值直发（C9 修正——生成枚举条目名与词表大小写漂移改裸字符串承载），
      // 运行时同集；string → DataType 词表键窄化（后端 FieldKeySpecs 词表权威）
      map[entry.dataType as keyof DefaultWidgetMap] = entry.defaultWidget;
    }
  }
  return map;
}

export interface FormMetaLoaderOptions {
  baseUrl?: string;
  fetch?: typeof fetch;
}

/**
 * HTTP form-meta 加载器（GET /form-meta，契约端点直采；信封解包复用 api-client
 * 中间件——code≠0 抛 ApiError）。应用层经 TanStack Query 包装后注入渲染器。
 */
export function createHttpFormMetaLoader(
  options: FormMetaLoaderOptions = {},
): () => Promise<FormMetaAggregate> {
  const client = createKortexClient(options.baseUrl ?? "/api", options.fetch);
  return async () => {
    const { data, error } = await client.GET("/form-meta");
    if (error !== undefined) throw error;
    return data;
  };
}
