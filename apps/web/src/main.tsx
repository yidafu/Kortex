import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { createRouter, RouterProvider } from "@tanstack/react-router";
import { ApiError, setActorIdProvider } from "@kortex/api-client";
import { initLocale } from "@kortex/i18n";
import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { routeTree } from "./routes";
import { currentActorId } from "./lib/actor";
import "./app.css";
import "@kortex/ui/tokens.css";

// 操作人身份供给器装配（api-client 集中注入 X-Actor-Id 头，每请求实时求值——AppShell 头像
// 弹框设置即全局生效；auth 面落码前开发档载体）
setActorIdProvider(() => currentActorId());

const router = createRouter({ routeTree });

declare module "@tanstack/react-router" {
  interface Register {
    router: typeof router;
  }
}

// Query 全局默认（平台级一次收口，承原仓口径）：
// - staleTime 30s——列表/主数据页间来回切换不闪 loading；
// - refetchOnWindowFocus false——设计态页面窗口聚焦重取弊大于利；
// - retry 仅对非 4xx 重试——4xx 业务错误语义确定，重试无意义；网络异常与 5xx 重试 3 次
const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 30_000,
      refetchOnWindowFocus: false,
      retry: (failureCount, error) => {
        const status = error instanceof ApiError ? error.httpStatus : undefined;
        if (status !== undefined && status >= 400 && status < 500) return false;
        return failureCount < 3;
      },
    },
  },
});

// 语言就绪即渲染（initLocale 恒 resolve：装载失败回落 zh-CN 不阻塞启动——承原仓口径）
function renderApp(): void {
  createRoot(document.getElementById("root")!).render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </StrictMode>,
  );
}

void initLocale().then(renderApp, renderApp);
