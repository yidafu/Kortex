import { resolve } from "node:path";
import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// StyleX 编译期抽取须同样作用于测试转换链（jsdom 里组件类名才真实存在）
export default defineConfig({
  // `@/` = apps/web/src 别名（与 vite.config.ts 的 resolve.alias 同口径，测试链单独装配）
  resolve: {
    alias: {
      "@": resolve(import.meta.dirname, "src"),
    },
  },
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["./src/test-setup.ts"],
  },
});
