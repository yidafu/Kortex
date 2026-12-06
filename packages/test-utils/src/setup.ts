import "@testing-library/jest-dom/vitest";

// vitest 全局装配（承原仓 @kortex/test-utils/setup）：jest-dom 匹配器挂入 vitest expect。
// 各包 vitest.config.ts setupFiles 指向本文件。

// jsdom 未实现 ResizeObserver：Radix 尺寸量测件（@radix-ui/react-use-size）在 form 上下文内
// 挂载期 new ResizeObserver（Switch 等）——各包测试装配共用本文件，空观察器桩在此单点补齐。
class ResizeObserverStub implements Partial<ResizeObserver> {
  observe(): void {}
  unobserve(): void {}
  disconnect(): void {}
}

if (typeof globalThis.ResizeObserver === "undefined") {
  globalThis.ResizeObserver = ResizeObserverStub as unknown as typeof ResizeObserver;
}
