import { defineConfig } from "vitest/config";

// 请求桩自身是纯 Node 面（无 DOM）——根 vitest.config.ts 注释所述 node / jsdom 双环境在此落地。
export default defineConfig({
  test: {
    environment: "node",
    include: ["src/**/*.test.ts"],
  },
});
