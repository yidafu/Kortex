/**
 * 展示层格式化小工具（apps/web 共用——detail-model fmtTime 同口径上收；
 * 表格时间列统一 `YYYY-MM-DD HH:mm`，§7 数值/时间列 tabular-nums 口径的文本侧）。
 * 路由布局方案 §7.4 文案与格式化纪律的代码侧：时间本地化 / 计数千分位 / 空值「—」/
 * 相对时间用于「剩余 / 超时」。
 */

/** ISO date-time → `YYYY-MM-DD HH:mm`（本地串截断；空值 → "—" 占位） */
export function fmtDateTime(value: string | null | undefined): string {
  if (value === null || value === undefined || value === "") return "—";
  return value.slice(0, 16).replace("T", " ");
}

/** 计数千分位（§7.4 计数用千分位；空值 → "—"） */
export function fmtCount(value: number | null | undefined): string {
  if (value === null || value === undefined || Number.isNaN(value)) return "—";
  return value.toLocaleString("zh-CN");
}

/** 秒数 → 人读时长（如 2h 05m / 45m / —；负值按 0 处理；空值 → "—"） */
export function fmtDurationSeconds(seconds: number | null | undefined): string {
  if (seconds === null || seconds === undefined || Number.isNaN(seconds)) return "—";
  const total = Math.max(0, Math.round(seconds));
  const days = Math.floor(total / 86400);
  const hours = Math.floor((total % 86400) / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  if (days > 0) return `${days}d ${hours}h`;
  if (hours > 0) return `${hours}h ${String(minutes).padStart(2, "0")}m`;
  return `${minutes}m`;
}

/**
 * 相对当前时刻的剩余/超时文本（§7.4 相对时间用于「剩余 / 超时」）。
 * now 缺省取当下（测试可注入）；已过期返回「超时 x」。
 */
export function fmtRemaining(deadline: string | null | undefined, now: Date = new Date()): string {
  if (deadline === null || deadline === undefined || deadline === "") return "—";
  const target = new Date(deadline).getTime();
  if (Number.isNaN(target)) return "—";
  const diffSeconds = Math.round((target - now.getTime()) / 1000);
  const text = fmtDurationSeconds(Math.abs(diffSeconds));
  return diffSeconds >= 0 ? `剩 ${text}` : `超时 ${text}`;
}

/**
 * E2E 测试数据判定（路由布局方案 §10-8：列表默认隐藏 e2e- 与 k2_e2e_ 命名空间前缀）。
 * 命中即返回 true；E2E 清理脚本纳入收口门禁前，列表侧以此过滤（?showE2E=1 开关由页面接）。
 */
export function isE2eName(...candidates: (string | null | undefined)[]): boolean {
  return candidates.some((value) => {
    if (value === null || value === undefined) return false;
    const lower = value.toLowerCase();
    return lower.startsWith("e2e-") || lower.startsWith("k2_e2e_") || lower.startsWith("k2-e2e-");
  });
}
