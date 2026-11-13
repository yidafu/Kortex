import { stylexForTest } from "../../vitest.stylex";
import { defineConfig } from "vitest/config";

// StyleX 编译期抽取须同样作用于测试转换链（ui 为首个在测试链消费 stylex.create 的包——
// apps/web 同款 stylexForTest 装配；断言语义/角色而非类名）
export default defineConfig({
  plugins: [stylexForTest()],
  test: {
    environment: "jsdom",
    setupFiles: ["./src/test-setup.ts"],
  },
});
