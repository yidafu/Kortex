import { ApiError, createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type {
  FormWidgetPage,
  FormWidgetRegister,
  FormWidgetUpdate,
  StatusChangeRequest,
} from "./api-types";

// 组件注册表管理页 API 层（消费 D20 注册表契约 /form-widgets 族——写端点后端实现由并行
// 代理在 kortex-design 落码，本页只消费契约，测试走 stubFetch 桩信封）。
// 分页：契约 listFormWidgets 带 page/size（kortex-common 分页 DSL）→ 服务端分页，
// 对齐 pages/admin/meta/api useDictTypesPage 口径；错误码 40920 来源越界 / 40921 默认组件
// 不可停用 / 42238 封闭集不开放注册 / 42239 默认位全表唯一。

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

/** 错误 → 文案（code 附加为 `消息（409xx）`，照 admin/meta api errText 口径） */
export function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}

/** 清单过滤行（空串 = 不过滤——契约 query 可选参数，空值不发键） */
export interface WidgetFilters {
  source: "" | "BUILTIN" | "CUSTOM" | "PLUGIN";
  status: "" | "ENABLED" | "DISABLED";
  category: string;
  keyword: string;
}

export const EMPTY_FILTERS: WidgetFilters = { source: "", status: "", category: "", keyword: "" };

/** 组件注册表分页（服务端过滤 + 服务端分页——契约 Page 载体 total/totalPages 随响应带出） */
export function useFormWidgetsPage(args: {
  page: number;
  pageSize: number;
  filters: WidgetFilters;
}) {
  const { page, pageSize, filters } = args;
  return useQuery({
    queryKey: [
      "form-widgets",
      "page",
      page,
      pageSize,
      filters.source,
      filters.status,
      filters.category,
      filters.keyword,
    ],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<FormWidgetPage> => {
      const { data } = await client.GET("/form-widgets", {
        params: {
          query: {
            page,
            size: pageSize,
            ...(filters.source === "" ? {} : { source: filters.source }),
            ...(filters.status === "" ? {} : { status: filters.status }),
            ...(filters.category.trim() === "" ? {} : { category: filters.category.trim() }),
            ...(filters.keyword.trim() === "" ? {} : { keyword: filters.keyword.trim() }),
          },
        },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

/** 组件详情（config_schema 与引用清单仅详情端点携带——清单行不含） */
export function useFormWidgetDetail(widgetKey: string | null) {
  return useQuery({
    queryKey: ["form-widgets", "detail", widgetKey],
    enabled: widgetKey !== null,
    queryFn: async () => {
      const { data } = await client.GET("/form-widgets/{widgetKey}", {
        params: { path: { widgetKey: widgetKey! } },
      });
      return data ?? null;
    },
  });
}

export function useFormWidgetMutations() {
  const qc = useQueryClient();
  const invalidate = () => void qc.invalidateQueries({ queryKey: ["form-widgets"] });
  /** 注册（幂等头必填位；source 服务端固定 CUSTOM——请求体不含，契约注释权威） */
  const register = useMutation({
    mutationFn: async (body: FormWidgetRegister) => {
      const { data } = await client.POST("/form-widgets", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 更新（version 乐观锁；可改列按来源收敛——BUILTIN 仅元数据 / CUSTOM 全量 / PLUGIN 仅 sort_no，越界 40920） */
  const update = useMutation({
    mutationFn: async (args: { widgetKey: string; body: FormWidgetUpdate }) => {
      const { data } = await client.PUT("/form-widgets/{widgetKey}", {
        params: { path: { widgetKey: args.widgetKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 启用/停用（default_for 非空停用拒绝 40921；停用不删） */
  const changeStatus = useMutation({
    mutationFn: async (args: { widgetKey: string; body: StatusChangeRequest }) => {
      const { data } = await client.POST("/form-widgets/{widgetKey}/status", {
        params: { path: { widgetKey: args.widgetKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  return { register, update, changeStatus };
}
