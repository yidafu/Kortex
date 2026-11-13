/**
 * 汇总规则线格式与解析（M03 §4.10 agg 卡取材；权威 = 表单设计器核心设计 §2-8）。
 * 载体 = 子表字段 ext_json `aggRules`（binding.api FormAggKeys 单源：{fn, source, target}
 * 数组；source 支持本子表列与孙子表列 `孙表键.列`，target = 主表字段）。
 * 前端不解释求值——仅结构化编辑器；纯函数单置 .ts（组件文件只导出组件）。
 */

/** 单条汇总规则线格式（binding.api FormAggKeys 同构——前端仅编辑不解释） */
export interface AggRule {
  fn: string;
  /** 本子表列 key，或孙子表列 `孙表键.列key` */
  source: string;
  /** 主表字段 key */
  target: string;
}

/** 线格式解析（fn 归一大写；源/目标空串条目剔除——导出供单测与消费方复用） */
export function parseAggRules(config: Record<string, unknown> | undefined): AggRule[] {
  const raw = config?.["aggRules"];
  if (!Array.isArray(raw)) return [];
  return raw
    .filter((item): item is Record<string, unknown> => item != null && typeof item === "object")
    .map((item) => ({
      fn: String(item["fn"] ?? "").toUpperCase(),
      source: String(item["source"] ?? ""),
      target: String(item["target"] ?? ""),
    }))
    .filter((rule) => rule.source !== "" && rule.target !== "");
}
