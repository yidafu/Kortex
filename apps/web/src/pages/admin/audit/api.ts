// 操作日志页族 API 层（三读端点——清单 / 详情 / 链路串联；照 dispatch/rules api.ts 口径：
// Query 键族 ["audit-op-logs", …] / ["audit-op-log", id] / ["audit-trace", traceId]，
// 全 apps/web 无键冲突 grep 核对。X-Actor-Id 由 api-client 中间件集中注入，本层零显传）。
import { ApiError, createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useQuery } from "@tanstack/react-query";
import type {
  AuditLogType,
  AuditPaths,
  OperationLog,
  OperationLogDetail,
  OperationLogPage,
} from "./api-types";

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容）
const client = createKortexClient<AuditPaths>("/api");

/** 错误 → 文案（code 附加为 `消息（4xxxx）`——errText 同口径） */
export function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}

export interface OpLogFilters {
  keyword: string;
  actorId: string;
  logType: "" | AuditLogType;
  /** createdFrom 日期（本地输入 yyyy-MM-dd——UTC 对齐补全 T00:00:00Z 下推） */
  createdFrom: string;
  /** createdTo 日期（本地输入 yyyy-MM-dd——UTC 对齐补全 T23:59:59Z 下推） */
  createdTo: string;
}

export const emptyOpLogFilters: OpLogFilters = {
  keyword: "",
  actorId: "",
  logType: "",
  createdFrom: "",
  createdTo: "",
};

/** 日期位 → UTC 对齐 ISO 下推值（空位不携带；to 位收在当日末——含当日整段） */
function dayBound(value: string, endOfDay: boolean): string | undefined {
  if (value.trim() === "") return undefined;
  return endOfDay ? `${value.trim()}T23:59:59Z` : `${value.trim()}T00:00:00Z`;
}

/** 操作日志分页（keyword = business_key ∨ trace_id 两列收敛；排序 DESC(create_time, id)） */
export function useOpLogsPage(
  filters: OpLogFilters,
  page: number,
  pageSize: number,
  showE2E: boolean,
) {
  return useQuery({
    queryKey: ["audit-op-logs", "list", filters, page, pageSize, showE2E] as const,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<OperationLogPage> => {
      const { data } = await client.GET("/audit/op-logs", {
        params: {
          query: {
            page,
            size: pageSize,
            ...(filters.keyword.trim() === "" ? {} : { keyword: filters.keyword.trim() }),
            ...(filters.actorId.trim() === "" ? {} : { actorId: filters.actorId.trim() }),
            ...(filters.logType === "" ? {} : { logType: filters.logType }),
            ...dayBoundPair(filters),
          },
        },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

function dayBoundPair(filters: OpLogFilters): { createdFrom?: string; createdTo?: string } {
  const from = dayBound(filters.createdFrom, false);
  const to = dayBound(filters.createdTo, true);
  return {
    ...(from !== undefined ? { createdFrom: from } : {}),
    ...(to !== undefined ? { createdTo: to } : {}),
  };
}

/** 日志详情（主日志 + 操作明细 + 表单数据变更；越权/不存在同 40400 防枚举） */
export function useOpLogDetail(id: number | null) {
  return useQuery({
    queryKey: ["audit-op-log", id ?? 0] as const,
    enabled: id !== null && Number.isFinite(id),
    retry: false,
    queryFn: async (): Promise<OperationLogDetail> => {
      const { data } = await client.GET("/audit/op-logs/{id}", {
        params: { path: { id: id! } },
      });
      return data!;
    },
  });
}

/** 链路串联（F-M09-03——时间正序不截断） */
export function useTraceLogs(traceId: string | null) {
  return useQuery({
    queryKey: ["audit-trace", traceId ?? ""] as const,
    enabled: traceId !== null && traceId !== "",
    retry: false,
    queryFn: async (): Promise<OperationLog[]> => {
      const { data } = await client.GET("/audit/trace-logs/{traceId}", {
        params: { path: { traceId: traceId! } },
      });
      return data ?? [];
    },
  });
}
