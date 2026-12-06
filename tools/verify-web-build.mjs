#!/usr/bin/env node
/**
 * 生产产物冒烟门禁（承原仓 2026-10-16 事故定谳：`vite build` 退出码只能证明「构建没报错」，
 * 不能证明「产物能跑」——chunk 级循环依赖曾让产物首屏全白而构建全绿）。
 *
 * 做法：起 `vite preview` 静态服务 → 无头 Chrome 经 puppeteer-core 打开首屏 → 断言
 * ① `#root` 已挂载真实内容 ② 无未捕获异常（pageerror）③ 无 error 级控制台输出
 * ④ 首屏壳级可辨识内容（品牌锚 + 页面级组件已挂载，不是「只挂了个空壳」）
 * ⑤ 关键路由逐个直开 URL 仍挂载真实页面（history fallback + 路由表随产物打包，非 404 兜底）。
 *
 * 浏览器驱动为 puppeteer-core（不自持浏览器）：复用本机 Chrome/Chromium
 * （`CHROME_BIN` 或 `PUPPETEER_EXECUTABLE_PATH` 可覆盖）。找不到浏览器即失败退出（门禁不得静默跳过）；
 * 后端未起时 /api 请求失败属预期（应用兜底为错误态）。逐个直开路由会放大这类噪声，故仅豁免
 * console 里「Failed to load resource … 502/503/504」这一形态（后端/代理不可用），并在输出里明示豁免条数；
 * **404（产物缺 chunk）、500、JS 异常、React 报错一律判红**，豁免清单不得扩大成「忽略所有 error」。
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

// 关键路由直开（2026-11-15 审查批次 3）：原冒烟只开 `/`，`childElementCount > 0` 只能证明「有东西」，
// 既挡不住「壳渲染了但页面级 lazy chunk 全挂」，也挡不住「路由表未随产物打包而统一落 404 兜底」。
// 三个分区各取代表性页面，逐个 goto 真 URL 而非点导航（才验得到 history fallback）。
const KEY_ROUTES = [
  // 新主链（路由布局方案 §4——2026-11-24 路由重排）
  "/workbench/orders",
  "/workbench/todos",
  "/workbench/drafts",
  "/workbench/orders/new",
  "/workbench/data-query",
  "/design/modeling",
  "/design/forms",
  "/design/tables",
  "/design/tables/new",
  "/design/tables/wo_alarm_record",
  "/design/tables/wo_alarm_record/plans",
  "/design/tables/wo_alarm_record/ddl-logs",
  "/design/flow-forms",
  "/design/processes",
  "/admin/dicts",
  "/admin/wo-types",
  "/admin/widgets",
  "/admin/org/units",
  "/admin/org/people",
  "/admin/sla/policies",
  "/admin/sla/escalations",
  "/admin/messages/rules",
  "/admin/messages/dead-letters",
  "/admin/audit/op-logs",
  "/admin/dispatch/rules",
  "/messages",
  // 旧 URL 重定向抽验（§4.4——落点渲染非 404 即过）
  "/workbench/launch",
  "/admin/sla",
  "/messages/rules",
];
const BRAND_ANCHOR = "Kortex2";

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
  // Chrome 157+ 在受限执行环境下 headless 主 frame 附着晚于 newPage()，
  // 直接 goto 会抛 "Requesting main frame too early!"——以 --no-sandbox 规避（仅访问本地 preview）。
  const browser = await puppeteer.launch({
    executablePath: BROWSER,
    headless: true,
    args: ["--no-sandbox"],
  });
  const page = await browser.newPage();
  const pageErrors = [];
  const consoleErrors = [];
  page.on("pageerror", (err) => pageErrors.push(String(err)));
  page.on("console", (msg) => {
    if (msg.type() === "error") consoleErrors.push(msg.text());
  });
  const base = `http://127.0.0.1:${PREVIEW_PORT}`;
  // 一次采样同时取四个事实：根挂载 / 壳级品牌可辨识 / 页面级组件已落 main / 未落路由 404 兜底。
  // 后两项是本次新增：只验 `#root.childElementCount > 0` 时，空壳与 NotFound 都能通过。
  const probe = () =>
    page.evaluate((anchor) => {
      const root = document.querySelector("#root");
      const main = document.querySelector("main");
      const text = document.body.innerText || "";
      return {
        rootMounted: root !== null && root.childElementCount > 0,
        shellVisible: text.includes(anchor) || text.includes("K2"),
        pageMounted:
          main !== null && (main.childElementCount > 0 || (main.innerText || "").trim().length > 0),
        notFound: /Not Found|页面不存在|404/i.test(text),
      };
    }, BRAND_ANCHOR);

  const assertProbe = (label, r) => {
    if (!r.rootMounted || !r.shellVisible || !r.pageMounted || r.notFound) {
      console.error(
        `[smoke] ${label} 挂载不达标（rootMounted/shellVisible/pageMounted/notFound）：`,
        r,
      );
      failed = true;
    }
  };

  await page.goto(`${base}/`, { waitUntil: "networkidle2", timeout: 30000 });
  await sleep(1500);
  assertProbe("首屏 /", await probe());

  for (const route of KEY_ROUTES) {
    const errorsBefore = pageErrors.length;
    await page.goto(`${base}${route}`, { waitUntil: "networkidle2", timeout: 30000 });
    // lazyRouteComponent 经动态 import 挂载晚于 load：等 main 真有子节点再采样（上限 10s），
    // 不用固定长 sleep；超时也不在这里抛，交给下面的 probe 给出可诊断的失败事实。
    await page
      .waitForFunction(() => (document.querySelector("main")?.childElementCount ?? 0) > 0, {
        timeout: 10000,
      })
      .catch(() => undefined);
    assertProbe(`路由 ${route}`, await probe());
    if (pageErrors.length > errorsBefore) {
      console.error(`[smoke] 路由 ${route} 存在未捕获异常：`, pageErrors.slice(errorsBefore));
      failed = true;
    }
  }
  if (!failed) console.log(`[smoke] 首屏 + 关键路由 ${KEY_ROUTES.length} 条逐个直开均挂载真实页面`);

  // 循环内已逐路由定位过 pageerror；此处只在尚未失败时兜底汇总，避免重复噪声
  if (pageErrors.length > 0 && !failed) {
    console.error("[smoke] 产物存在未捕获异常：", pageErrors);
    failed = true;
  }
  const backendUnavailable = (msg) =>
    /^Failed to load resource: the server responded with a status of (502|503|504)\b/.test(msg);
  const exempted = consoleErrors.filter(backendUnavailable);
  const realConsoleErrors = consoleErrors.filter((msg) => !backendUnavailable(msg));
  if (exempted.length > 0) {
    console.log(
      `[smoke] 按环境口径豁免后端未就绪资源错误 ${exempted.length} 条（502/503/504，非产物缺陷）`,
    );
  }
  if (realConsoleErrors.length > 0) {
    console.error("[smoke] 产物存在 error 级控制台输出：", realConsoleErrors);
    failed = true;
  }
  await browser.close();
  if (!failed)
    console.log("[smoke] 产物冒烟通过（首屏/路由挂载 + 零未捕获异常 + 零 error 控制台输出）");
} catch (err) {
  console.error("[smoke] 冒烟执行失败：", err);
  failed = true;
} finally {
  preview.kill("SIGTERM");
}
process.exit(failed ? 1 : 0);
