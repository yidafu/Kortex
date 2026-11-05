#!/usr/bin/env node
/**
 * 生产产物冒烟门禁（承原仓 2026-10-16 事故定谳：`vite build` 退出码只能证明「构建没报错」，
 * 不能证明「产物能跑」——chunk 级循环依赖曾让产物首屏全白而构建全绿）。
 *
 * 做法：起 `vite preview` 静态服务 → 无头 Chrome 经 puppeteer-core 打开首屏 → 断言
 * ① `#root` 已挂载真实内容 ② 无未捕获异常（pageerror）③ 无 error 级控制台输出。
 *
 * 浏览器驱动为 puppeteer-core（不自持浏览器）：复用本机 Chrome/Chromium
 * （`CHROME_BIN` 或 `PUPPETEER_EXECUTABLE_PATH` 可覆盖）。找不到浏览器即失败退出（门禁不得静默跳过）；
 * 后端未起时 /api 请求失败属预期（应用兜底为错误态）——若本脚本因此报错，说明应用真的没兜住。
 *
 * 用法：pnpm build && node tools/verify-web-build.mjs [--port 4188] [--timeout 60000]
 */
import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { createRequire } from "node:module";
import { setTimeout as sleep } from "node:timers/promises";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import puppeteer from "puppeteer-core";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const WEB_DIR = resolve(ROOT, "apps/web");
const DIST_ENTRY = resolve(WEB_DIR, "dist/index.html");

const args = process.argv.slice(2);
const argOf = (name, fallback) => {
  const hit = args.find((a) => a.startsWith(`--${name}=`));
  return hit ? hit.slice(name.length + 3) : fallback;
};
const PREVIEW_PORT = Number(argOf("port", "4188"));
const BOOT_TIMEOUT_MS = Number(argOf("timeout", "60000"));

const BROWSER_CANDIDATES = [
  process.env.CHROME_BIN,
  process.env.PUPPETEER_EXECUTABLE_PATH,
  "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
  "/Applications/Chromium.app/Contents/MacOS/Chromium",
  "/usr/bin/google-chrome",
];
const BROWSER = BROWSER_CANDIDATES.find((p) => p && existsSync(p));
if (!BROWSER) {
  console.error("[smoke] 找不到本机 Chrome/Chromium：设 CHROME_BIN 指定路径（门禁不静默跳过）");
  process.exit(1);
}
if (!existsSync(DIST_ENTRY)) {
  console.error("[smoke] 未找到 apps/web/dist/index.html——先 pnpm build");
  process.exit(1);
}

// 直接以本 node 拉起 vite CLI（不经 pnpm exec 中间进程——kill 才能精确到位，不孤儿化占端口）；
// vite 8 exports 不暴露 bin 子路径，从 package.json bin 字段动态解析
const require = createRequire(resolve(WEB_DIR, "package.json"));
const vitePkgPath = require.resolve("vite/package.json");
const viteBin = resolve(dirname(vitePkgPath), require(vitePkgPath).bin.vite);
const preview = spawn(
  process.execPath,
  // --host 127.0.0.1 显式钉 IPv4：vite 缺省绑 localhost（本机解析为 ::1 IPv6），脚本侧 fetch 走
  // 127.0.0.1 会恒拒连（落地实证）——服务/探测同侧 IPv4 才有就绪判定
  [viteBin, "preview", "--host", "127.0.0.1", "--port", String(PREVIEW_PORT), "--strictPort"],
  {
    cwd: WEB_DIR,
    stdio: "ignore",
  },
);

const waitForServer = async () => {
  const deadline = Date.now() + BOOT_TIMEOUT_MS;
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`http://127.0.0.1:${PREVIEW_PORT}/`);
      if (res.ok) return;
    } catch {
      // 尚未就绪，继续等
    }
    await sleep(300);
  }
  throw new Error(`vite preview 未在 ${BOOT_TIMEOUT_MS}ms 内就绪`);
};

let failed = false;
try {
  await waitForServer();
  const browser = await puppeteer.launch({ executablePath: BROWSER, headless: true });
  const page = await browser.newPage();
  const pageErrors = [];
  const consoleErrors = [];
  page.on("pageerror", (err) => pageErrors.push(String(err)));
  page.on("console", (msg) => {
    if (msg.type() === "error") consoleErrors.push(msg.text());
  });
  await page.goto(`http://127.0.0.1:${PREVIEW_PORT}/`, {
    waitUntil: "networkidle2",
    timeout: 30000,
  });
  await sleep(1500);

  const mounted = await page.evaluate(() => {
    const root = document.querySelector("#root");
    return root !== null && root.childElementCount > 0;
  });
  if (!mounted) {
    console.error("[smoke] #root 未挂载真实内容（产物首屏空白？）");
    failed = true;
  }
  if (pageErrors.length > 0) {
    console.error("[smoke] 产物存在未捕获异常：", pageErrors);
    failed = true;
  }
  if (consoleErrors.length > 0) {
    console.error("[smoke] 产物存在 error 级控制台输出：", consoleErrors);
    failed = true;
  }
  await browser.close();
  if (!failed) console.log("[smoke] 产物冒烟通过（首屏挂载 + 零未捕获异常 + 零 error 控制台输出）");
} catch (err) {
  console.error("[smoke] 冒烟执行失败：", err);
  failed = true;
} finally {
  preview.kill("SIGTERM");
}
process.exit(failed ? 1 : 0);
