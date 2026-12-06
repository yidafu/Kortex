// 导航角标供给（SideNav badge 槽——路由布局方案 §2.2「我的待办（角标=待办数）」）。
// 待办数 = /flow/tasks/todo 最小页（size=1）取 total；失败（匿名 40101 / 后端缺位）静默回落 0
// 不渲染角标——角标是增强不是阻断（§7.3 禁用给原因不隐藏的同一纪律）。
import { createKortexClient } from "@kortex/api-client";
import { useQuery } from "@tanstack/react-query";
import { currentActorId } from "./actor";

const client = createKortexClient("/api");

export function useTodoCount(): number {
  const query = useQuery({
    queryKey: ["nav", "todo-count"],
    queryFn: async () => {
      const { data } = await client.GET("/flow/tasks/todo", {
        params: { query: { page: 1, size: 1 }, header: { "X-Actor-Id": currentActorId() } },
      });
      return data?.total ?? 0;
    },
    retry: false,
    refetchInterval: 60_000,
    refetchIntervalInBackground: false,
    staleTime: 30_000,
  });
  return query.data ?? 0;
}
