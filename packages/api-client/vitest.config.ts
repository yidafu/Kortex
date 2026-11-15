import { defineConfig } from "vitest/config";

// 2026-11-15 结构性盲区修复：此前本包无 vitest.config.ts，根 projects 通配收不到，
// 即使补测也不会被收集。信封解包是全部前端请求的公共面，必须进门禁。
export default defineConfig({
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
  },
});
