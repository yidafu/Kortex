/**
 * E2E 确定性种子（2026-11-15 审查批次 3）。
 *
 * 原先三处散落 `Date.now()` / `Math.random()`：同一份 spec 两次运行生成完全不同的资产键，
 * 失败无法按种子复现，CI 也无法钉死窗口做回归对照。此处收口为单一出处：
 * - `E2E_WINDOW_KEY`：显式固定运行窗口（CI 干净库可钉死）；未提供时回落分钟级滚动窗口。
 *   本地同窗重跑的「幂等收养」语义依赖真实时间，**不能无脑换成 fake clock**；
 * - `E2E_RUN_ID`：固定本次运行标识；未提供时回落 `Date.now()`；
 * - `e2eKey(tag)`：进程内递增序号 + worker 序号替代 `Math.random()`，同种子可复现、
 *   跨 worker 不撞键；序号/运行标识放在 tag 之前，尾部截断到 64 字符也不丢唯一性。
 *
 * Playwright 的 `page.clock` 只作用于浏览器上下文，管不到 Node 侧生成 DB 资产键的这段，
 * 因此这里用「可注入种子」而非假时钟来解决可复现性。
 */
export const E2E_RUN_ID = process.env.E2E_RUN_ID ?? String(Date.now());

const workerIndex = process.env.TEST_PARALLEL_INDEX ?? process.env.TEST_WORKER_INDEX ?? "0";
let seq = 0;

export function e2eWindowKey(offset = 0): string {
  const pinned = process.env.E2E_WINDOW_KEY;
  if (pinned) return pinned;
  return String(10 + ((Math.floor(Date.now() / 60_000) + offset) % 90));
}

/** 幂等键 / 资产键统一生成：确定性（无 Math.random），长度受 64 字符约束 */
export function e2eKey(tag: string): string {
  seq += 1;
  return `e2e-${E2E_RUN_ID}-${workerIndex}-${seq}-${tag}`.slice(0, 64);
}
