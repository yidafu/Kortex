import react from "@vitejs/plugin-react";
import stylex from "@stylexjs/unplugin/vite";
import { resolve } from "node:path";
import { defineConfig } from "vite";

// Vite 8（rolldown + oxc 内核）；dev server proxy → 本地后端（bootRun）——前端联调直连真实后端，
// 不经 mock 接口（AGENTS 前端红线，承原仓口径）。
//
// StyleX：编译期原子样式抽取（dev full = 自动注入 /virtual:stylex.css；build 追加进产物 CSS 资产）。
//
// React Compiler 启用（2026-11-05 裁定，推翻原仓「暂缓」立场）：plugin-react 6.x 原生支持 compiler
// 透传——经 oxc-transform-react（Rust 版编译器，rolldown 链下 Babel 插件链不可用）。两项代价随落地
// 量化：chunk 增量与首包目标冲突时回报裁定；编译产物语义不经 vitest 转换链，由产物冒烟
// （pnpm smoke:web → tools/verify-web-build.mjs）兜底。
//
// 分包禁手写 rolldown 分组（原仓白屏事故：chunk 循环依赖 → CJS 互操作 → 产物全空而构建全绿）：
// 路由级代码分割 = routes.ts lazyRouteComponent + rolldown 自动分包，产物级冒烟为唯一可信门禁。
export default defineConfig({
  plugins: [stylex(), react({ compiler: { logDiagnostics: true } })],
  // `@/` = apps/web/src 别名（与 tsconfig paths / vitest.config.ts resolve.alias 同口径）
  resolve: {
    alias: {
      "@": resolve(import.meta.dirname, "src"),
    },
  },
  server: {
    port: 5173,
    proxy: {
      // 目标可经 KORTEX_API_TARGET 覆写（多后端并行联调切独立端口），默认 8080
      "/api": process.env.KORTEX_API_TARGET ?? "http://localhost:8080",
    },
  },
});
