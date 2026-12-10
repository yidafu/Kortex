import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// 建表表单走 stylex.create（类名须真实存在）；jsdom + 公共测试装配（jest-dom / ResizeObserver 桩）
// 经 src/test-setup.ts 统一挂载（与 form-designer / flow-canvas 测试链同口径）。
export default defineConfig({
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
