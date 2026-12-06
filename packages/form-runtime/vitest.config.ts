import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// StyleX 编译期抽取接入测试转换链（packages/ui 同款装配）：本包 2026-12-06 起直接消费
// @kortex/ui 基线组件（基础组件单源裁定），组件类名在 jsdom 内真实存在；断言语义/角色而非类名。
export default defineConfig({
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
