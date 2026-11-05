import stylexUnplugin from "@stylexjs/unplugin";

// vitest 走 vite serve 管道：官方 @stylexjs/unplugin 的 vite 适配器会挂 dev 中间件与
// 150ms 轮询 interval（清理依赖 httpServer close 事件，vitest 下不触发 → 进程悬挂 10s）。
// 测试链只需要编译期转换（stylex.create → 编译产物，类名才真实存在），这里只摘 transform 钩子（承原仓）
const raw = stylexUnplugin.raw({ dev: false }, { framework: "vite" });

export function stylexForTest() {
  return {
    name: "stylex-test-transform",
    enforce: "pre" as const,
    transformInclude: raw.transformInclude,
    transform: raw.transform,
  };
}
