import { defineConfig } from "vitest/config";

// StyleX 编译期抽取插件随 C5 实装接入测试转换链（jsdom 组件类名真实存在——承原仓口径）
export default defineConfig({
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
