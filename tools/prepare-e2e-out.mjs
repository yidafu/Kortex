// Playwright 启动时会清空 outputDir（e2e/out）。连续运行时目录里已有数百个 trace/截图，
// 批量删除会被本机 safe-delete 守卫拦下（实测：裸跑 `pnpm e2e` exit 1、0 用例执行），
// CI 的干净 checkout 虽不受影响，但本地门禁必须能重复跑。
// 这里用「重命名归档到系统临时目录」代替删除：不丢数据、不触发批量删除，且每次运行
// 面对空 outputDir。归档目录不进仓库（e2e/out/ 已在 .gitignore）。
import { existsSync, mkdirSync, renameSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";

const outDir = resolve("e2e/out");

if (existsSync(outDir)) {
  const archive = join(tmpdir(), `kortex2-e2e-out-${Date.now()}`);
  renameSync(outDir, archive);
  console.log(`[e2e] 旧输出已归档（未删除）：${archive}`);
}

mkdirSync(outDir, { recursive: true });
