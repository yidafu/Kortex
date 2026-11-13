import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// P5.1–P5.4 组件面接入：StyleX 编译期抽取须同样作用于测试转换链（packages/ui 同款装配；
// 断言语义/角色而非类名——§2-6 口径）
export default defineConfig({
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
