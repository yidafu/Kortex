// Playwright E2E（P6.1 主链路 1 条——设计器搭表单 → 发布 → 渲染器回填提交；2026-11-05 裁定）。
// 真后端策略：webServer 双进程 = vite preview（4173，/api 代理承 server.proxy 缺省继承）+ bootRun
// （8080 直连本地 PG——127.0.0.1:5432/kortex2，迁移 V1..V15 随启动自建 runner 应用）。
// 不 mock /api：主链路语义 = 发布→快照→渲染真全链（E2E 后端策略裁定——mock 违背
// 「真后端冒烟语义由 IT+全链门禁承载」既定口径）。前置与已知限制见 e2e/README.md。
import { defineConfig, devices } from "@playwright/test";

const CI = process.env.CI === "true";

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
      command:
        "KORTEX_API_TARGET=http://127.0.0.1:8080 pnpm --filter @kortex/web build && KORTEX_API_TARGET=http://127.0.0.1:8080 pnpm --filter @kortex/web exec vite preview --port 4173 --strictPort --host 127.0.0.1",
      // vite preview 缺省绑 IPv6 localhost——显式 --host 127.0.0.1（AGENTS 产物冒烟同款坑）
      url: "http://127.0.0.1:4173/",
      reuseExistingServer: !CI,
      timeout: 300_000,
      stdout: "ignore",
      stderr: "pipe",
    },
    {
      // 切片 D 全链 E2E（e2e/flow-approval-full-chain.spec.ts）环境位：
      // - KORTEX_MIGRATION_DEVSEED=true 开 dev 种子门控（V13 人员/角色 + BE-FLOW 审批种子模板
      //   dev_seed_ 段脚本——审批人/处置人主体与种子模板均取种子集，helpers/flow-api.ts 常量）；
      // - KORTEX_SLA_SCAN_DEADLINECRON 扫描加速 60s→10s（kortex.sla.scan.deadline-cron 放宽绑定
      //   ——超期落标断言 tier-2 免长等；主链路不受扰：扫描对无 SLA 单据为空转）
      command:
        "KORTEX_MIGRATION_DEVSEED=true KORTEX_FLOW_APPROVAL_SEED_ENABLED=true KORTEX_SLA_SCAN_DEADLINECRON='0/10 * * * * ?' ./gradlew bootRun",
      // 自研 /api/health（C2 批）：db isValid 探测，UP=200 / DOWN=503——503 不在 Playwright
      // 就绪判定集，天然把「迁移应用完成 + 连接池可用」纳入就绪语义
      url: "http://127.0.0.1:8080/api/health",
      reuseExistingServer: !CI,
      timeout: 600_000,
      stdout: "ignore",
      stderr: "pipe",
    },
  ],
});
