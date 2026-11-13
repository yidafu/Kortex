/**
 * 本地行键工具（React key 专用）：动态行列表无稳定业务键时在创建行时生成本地行 id
 * （options / linkage / agg 三卡动态行共用——表单设计器核心设计 §2-10-4⑧）。
 * 键只留在组件内状态，不得泄入线格式 / onChange 载荷 / 保存指纹。
 * （与 form-runtime 同构副本——包间不得相互 import，各自持有）
 */

/** 生成本地行 id：安全上下文用 crypto.randomUUID，否则回落时间戳 + 随机串 */
export function newRowKey(): string {
  const cryptoApi = globalThis.crypto;
  if (cryptoApi && typeof cryptoApi.randomUUID === "function") return cryptoApi.randomUUID();
  return `kx-row-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`;
}

/**
 * 行键数组按目标行数对齐（渲染期幂等，可安全在渲染中调用）：增长补新键、收缩截尾。
 * 中间删行由删除 handler 先行按位剔除对齐；本函数只兜底外部整表替换（切换字段/重解析）场景。
 */
export function reconcileRowKeys(existing: string[], count: number): string[] {
  if (existing.length === count) return existing;
  if (existing.length > count) return existing.slice(0, count);
  return [...existing, ...Array.from({ length: count - existing.length }, () => newRowKey())];
}
