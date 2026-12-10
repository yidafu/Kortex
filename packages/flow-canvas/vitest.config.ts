import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// 画布面板与属性卡均走 stylex.create（类名须真实存在）；jsdom 下的 SVG/bbox 桩与 zh-CN 字典
// 经 @kortex/bpmn/test-support 统一装配（与 bpmn 包测试链同源）。
export default defineConfig({
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
