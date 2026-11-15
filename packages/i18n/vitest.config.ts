import { defineConfig } from "vitest/config";

// 2026-11-15 结构性盲区修复：此前本包无 vitest.config.ts，根 projects 通配收不到。
// 文案键漂移（工作流七步 / 分派器词表 / 插值占位）由本包基线直测守住。
export default defineConfig({
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
  },
});
