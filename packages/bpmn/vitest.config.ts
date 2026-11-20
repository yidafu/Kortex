import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// 外壳组件 stylex.create 类名须真实存在（packages/ui、form-designer 同款测试装配）；
// bpmn-js 画布本体样式（diagram-js/bpmn-font/theme.css）为第三方内部注入，不进转换链。
export default defineConfig({
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
