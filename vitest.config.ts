import { defineConfig } from "vitest/config";

// Vitest 4（FE §4 承原仓）：node + jsdom 双环境按包拆分；转译与构建同链（oxc），避免"测试过、构建挂"漂移
export default defineConfig({
  test: {
    projects: ["packages/*/vitest.config.ts", "apps/*/vitest.config.ts"],
    // 并发上限：4 个 project 各自拉起 forks worker，默认按 CPU 核数并发时，jsdom + StyleX
    // 转换链会把本机内存打满，表现为 "Timeout waiting for worker to respond" 且 0 用例执行
    // （2026-11-15 实测两轮复现：45 / 44 个 worker 启动失败）。压到 2 后 45 文件 / 435 用例稳定全绿。
    // maxWorkers 是全局池选项，必须写在根配置（project 级配置会忽略）。
    maxWorkers: 2,
  },
});
