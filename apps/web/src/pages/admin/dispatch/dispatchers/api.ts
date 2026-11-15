// 分派器目录页 API 层（照 pages/admin/meta/api.ts 口径：Query 键族 + mutation 定向 invalidate；
// 启停失败 = toast + 开关回弹（非乐观置位——产品说明「目录页启停切换失败」分支））。
import { createKortexClient, type dispatchPaths } from "@kortex/api-client";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容）
const client = createKortexClient<dispatchPaths>("/api");

/** 分派器目录清单（注册表全量含停用——前端零硬编码源） */
export function useDispatcherCatalog() {
  return useQuery({
    queryKey: ["dispatch-dispatchers"],
    queryFn: async () => {
      const { data } = await client.GET("/dispatch-dispatchers");
      return data ?? [];
    },
  });
}

/** 分派器详情（主区四块取数；未注册键 40435 同形 404 信封） */
export function useDispatcherDetail(typeKey: string | null) {
  return useQuery({
    queryKey: ["dispatch-dispatchers", typeKey],
    enabled: typeKey !== null,
    queryFn: async () => {
      const { data } = await client.GET("/dispatch-dispatchers/{typeKey}", {
        params: { path: { typeKey: typeKey! } },
      });
      return data ?? null;
    },
  });
}

/** 启停（类型级单行 upsert + 注册表失效；affectedRules 影响提示互为印证；错误经信封中间件抛 ApiError） */
export function useDispatcherStatusMutation(typeKey: string) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async (enabled: boolean) => {
      const { data } = await client.PUT("/dispatch-dispatchers/{typeKey}/status", {
        body: { enabled },
        params: { path: { typeKey } },
      });
      return data;
    },
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["dispatch-dispatchers"] });
    },
  });
}
