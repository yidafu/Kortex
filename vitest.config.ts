import { defineConfig } from "vitest/config";

// Vitest 4（FE §4 承原仓）：node + jsdom 双环境按包拆分；转译与构建同链（oxc），避免"测试过、构建挂"漂移
export default defineConfig({
  test: {
    projects: ["packages/*/vitest.config.ts", "apps/*/vitest.config.ts"],
  },
});
