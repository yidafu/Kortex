// Playwright E2E（P6.1 主链路 1 条——设计器搭表单 → 发布 → 渲染器回填提交；2026-11-05 裁定）。
// 真后端策略：webServer 双进程 = vite preview（4173，/api 代理承 server.proxy 缺省继承）+ bootRun
// （8080 直连本地 PG——127.0.0.1:5432/kortex2，迁移 V1..V15 随启动自建 runner 应用）。
// 不 mock /api：主链路语义 = 发布→快照→渲染真全链（E2E 后端策略裁定——mock 违背
// 「真后端冒烟语义由 IT+全链门禁承载」既定口径）。前置与已知限制见。
import { defineConfig, devices } from "@playwright/test";

// 宿主环境注入的代理/端口变量会让 webServer 就绪探测假阳（2026-11-15 实证）：
// HTTP_PROXY=http://127.0.0.1:63695 时探测 http://127.0.0.1:8080/api/health 拿到代理返回的
// 502，Playwright 判定「后端已在跑」而不启动 bootRun —— 10 条用例 0ms 全失败于 ECONNREFUSED；
// SERVER__PORT 则经 Spring relaxed binding 把 bootRun 绑到非 8080 端口。E2E 全程只访问
// 127.0.0.1，配置加载时剥离这些宿主项，使裸跑 `pnpm e2e` 不依赖手工 unset 即可重复。
for (const key of [
  "HTTP_PROXY",
  "HTTPS_PROXY",
  "ALL_PROXY",
  "http_proxy",
  "https_proxy",
  "all_proxy",
  "SERVER__PORT",
]) {
  delete process.env[key];
}

const CI = process.env.CI === "true";

// S5 安全约束：CryptoBox 拒绝空密钥启动（application.yaml 缺省 `key: ${KORTEX_CRYPTO_KEY:}`）。
// 此前 webServer 未注入该变量，裸跑 `pnpm e2e` 100% 起服失败（2026-11-15 实测：0 用例执行、exit 1）。
// 这里注入仅用于本地/CI 测试的固定占位密钥（非生产凭据）；CI 可用仓库 secret 覆写。
const E2E_CRYPTO_KEY = process.env.KORTEX_CRYPTO_KEY ?? "kortex-e2e-only-not-a-production-secret";
// 后端端口覆盖（todo 11 P0-1 批——宿主 8080 被无关进程占用时的 E2E 裸跑通道；缺省 8080 零行为变化。
// SERVER_PORT = Spring relaxed binding server.port——经 webServer 命令行内联传入，不受宿主注入剥离影响）
const E2E_BACKEND_PORT = process.env.E2E_BACKEND_PORT ?? "8080";

export default defineConfig({
  testDir: "./e2e",
  // 最小集纪律：P6.1 = 1 条主链路；失败即红（retries 0——本地门禁语义）
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: [["list"]],
  use: {
    ...devices["Desktop Chrome"],
    baseURL: "http://127.0.0.1:4173",
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
    // 身份载体：前端 api-client 不携带 X-Actor-Id（auth 面落码前最小身份），设计域写端点
    // ActorContext.require() 显式拒绝匿名（40101）——E2E 以系统主体直通（SYSTEM 键豁免
    // 主数据解析，ActorResolutionFilter 固定系统快照，不依赖 dev 种子人员）。
    extraHTTPHeaders: { "X-Actor-Id": "SYSTEM" },
  },
  outputDir: "./e2e/out",
  webServer: [
    {
      command: `KORTEX_API_TARGET=http://127.0.0.1:${E2E_BACKEND_PORT} pnpm --filter @kortex/web build && KORTEX_API_TARGET=http://127.0.0.1:${E2E_BACKEND_PORT} pnpm --filter @kortex/web exec vite preview --port 4173 --strictPort --host 127.0.0.1`,
      // vite preview 缺省绑 IPv6 localhost——显式 --host 127.0.0.1（产物冒烟同款坑）
      url: "http://127.0.0.1:4173/",
      reuseExistingServer: !CI,
      timeout: 300_000,
      stdout: "ignore",
      stderr: "pipe",
    },
    {
      // 切片 D 全链 E2E（e2e/flow-approval-full-chain.spec.ts）环境位：
      // - SPRING_LIQUIBASE_CONTEXTS=dev-seed 开 dev 种子门控（V900 人员/角色 + V901 演示表单，
      //   changelog 里标 `context: dev-seed` 的段——审批人/处置人主体取种子集，helpers/flow-api.ts 常量；
      //   2026-12-11 Liquibase 切换批，旧 KORTEX_MIGRATION_DEVSEED 退役）；
      // - KORTEX_SLA_SCAN_DEADLINECRON 扫描加速 60s→10s（kortex.sla.scan.deadline-cron 放宽绑定
      //   ——超期落标断言 tier-2 免长等；主链路不受扰：扫描对无 SLA 单据为空转）
      command: `SERVER_PORT=${E2E_BACKEND_PORT} SPRING_LIQUIBASE_CONTEXTS=dev-seed KORTEX_FLOW_APPROVAL_SEED_ENABLED=true KORTEX_SLA_SCAN_DEADLINECRON='0/10 * * * * ?' ./gradlew bootRun`,
      env: {
        ...process.env,
        KORTEX_CRYPTO_KEY: E2E_CRYPTO_KEY,
      },
      // 自研 /api/health（C2 批）：db isValid 探测，UP=200 / DOWN=503——503 不在 Playwright
      // 就绪判定集，天然把「迁移应用完成 + 连接池可用」纳入就绪语义
      url: `http://127.0.0.1:${E2E_BACKEND_PORT}/api/health`,
      reuseExistingServer: !CI,
      timeout: 600_000,
      stdout: "ignore",
      stderr: "pipe",
    },
  ],
});
