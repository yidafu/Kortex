import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// StyleX 编译期抽取须同样作用于测试转换链（jsdom 里组件类名才真实存在——承原仓口径）
export default defineConfig({
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
