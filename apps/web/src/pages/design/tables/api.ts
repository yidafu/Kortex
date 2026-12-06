import { createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";

// 数据表建模器 API 层（Query 键对齐表单设计器核心设计 §2-5 键表口径；
// mutation 不入表，onSuccess 定向 invalidate）。幂等头随写操作手动携带（client 自动注入挂账）。

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容，client.ts 注）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

export type TableEntry = import("@kortex/api-client").components["schemas"]["TableEntry"];
export type TableEntryPage = import("@kortex/api-client").components["schemas"]["TableEntryPage"];
export type TableStatus = import("@kortex/api-client").components["schemas"]["TableStatus"];
export type DriftStatus = import("@kortex/api-client").components["schemas"]["DriftStatus"];
export type TableRole = import("@kortex/api-client").components["schemas"]["TableRole"];
export type TableDef = import("@kortex/api-client").components["schemas"]["TableDef"];
export type TableCreate = import("@kortex/api-client").components["schemas"]["TableCreate"];
export type TableDefUpdate = import("@kortex/api-client").components["schemas"]["TableDefUpdate"];
export type SchemaPlan = import("@kortex/api-client").components["schemas"]["SchemaPlan"];
export type SchemaPlanPage = import("@kortex/api-client").components["schemas"]["SchemaPlanPage"];
export type SchemaPlanDetail =
  import("@kortex/api-client").components["schemas"]["SchemaPlanDetail"];
export type DdlLogEntry = import("@kortex/api-client").components["schemas"]["DdlLogEntry"];
export type DdlLogPage = import("@kortex/api-client").components["schemas"]["DdlLogPage"];

/** 全量清单档（页 1 / size 200——流程表单工作台步②③选表消费；分页面请用 useTablesPage） */
export function useTables() {
  return useQuery({
    queryKey: ["tables"],
    queryFn: async () => {
      const { data } = await client.GET("/tables", { params: { query: { page: 1, size: 200 } } });
      return data?.items ?? [];
    },
  });
}

/** 表清单分页查询（服务端分页 + status/driftStatus/keyword 过滤下推——契约 listTables 全参数；
 * Page 载体 total 随响应带出；翻页/筛选项变更 = queryKey 变化真实 refetch） */
export function useTablesPage(
  page: number,
  pageSize: number,
  filters: { status?: string; driftStatus?: string; keyword?: string } = {},
) {
  return useQuery({
    queryKey: [
      "tables",
      "page",
      page,
      pageSize,
      filters.status ?? "",
      filters.driftStatus ?? "",
      filters.keyword ?? "",
    ],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<TableEntryPage> => {
      const { data } = await client.GET("/tables", {
        params: {
          query: {
            page,
            size: pageSize,
            status: filters.status as TableStatus | undefined,
            driftStatus: filters.driftStatus as DriftStatus | undefined,
            keyword: filters.keyword || undefined,
          },
        },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

export function useTable(tableName: string | null) {
  return useQuery({
    queryKey: ["table", tableName],
    enabled: tableName !== null,
    queryFn: async () => {
      const { data } = await client.GET("/tables/{tableName}", {
        params: { path: { tableName: tableName! } },
      });
      return data ?? null;
    },
  });
}

/** 方案分页查询（服务端 page/size + tableName 过滤；返回 Page 载体供 Pagination 消费） */
export function useSchemaPlans(tableName: string, page: number, pageSize: number) {
  return useQuery({
    queryKey: ["schema-plans", tableName, page, pageSize],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<SchemaPlanPage> => {
      const { data } = await client.GET("/schema-plans", {
        params: { query: { page, size: pageSize, tableName } },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

export function useSchemaPlanDetail(planId: number | null) {
  return useQuery({
    queryKey: ["schema-plan", planId],
    enabled: planId !== null,
    queryFn: async () => {
      const { data } = await client.GET("/schema-plans/{planId}", {
        params: { path: { planId: planId! } },
      });
      return data ?? null;
    },
  });
}

/** DDL 台账分页查询（服务端 page/size + tableName 过滤；只追加流水按页拉取） */
export function useDdlLogs(tableName: string, page: number, pageSize: number) {
  return useQuery({
    queryKey: ["ddl-logs", tableName, page, pageSize],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<DdlLogPage> => {
      const { data } = await client.GET("/ddl-change-logs", {
        params: { query: { page, size: pageSize, tableName } },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

/** 写操作族：成功后定向失效相关键（表/方案/台账三面联动） */
export function useTableMutations() {
  const qc = useQueryClient();
  const invalidateAll = () => {
    void qc.invalidateQueries({ queryKey: ["tables"] });
    void qc.invalidateQueries({ queryKey: ["table"] });
    void qc.invalidateQueries({ queryKey: ["schema-plans"] });
    void qc.invalidateQueries({ queryKey: ["ddl-logs"] });
  };
  const create = useMutation({
    mutationFn: async (body: TableCreate) => {
      const { data } = await client.POST("/tables", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateAll,
  });
  const update = useMutation({
    mutationFn: async (args: { tableName: string; body: TableDefUpdate }) => {
      const { data } = await client.PUT("/tables/{tableName}", {
        params: { path: { tableName: args.tableName }, header: { "Idempotency-Key": idemKey() } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateAll,
  });
  const remove = useMutation({
    mutationFn: async (tableName: string) => {
      await client.DELETE("/tables/{tableName}", { params: { path: { tableName } } });
    },
    onSuccess: invalidateAll,
  });
  const driftCheck = useMutation({
    mutationFn: async (tableName: string) => {
      const { data } = await client.POST("/tables/{tableName}/drift-check", {
        params: { path: { tableName } },
      });
      return data!;
    },
    onSuccess: invalidateAll,
  });
  return { create, update, remove, driftCheck };
}

export function usePlanMutations() {
  const qc = useQueryClient();
  const invalidateAll = () => {
    void qc.invalidateQueries({ queryKey: ["schema-plans"] });
    void qc.invalidateQueries({ queryKey: ["schema-plan"] });
    void qc.invalidateQueries({ queryKey: ["tables"] });
    void qc.invalidateQueries({ queryKey: ["table"] });
    void qc.invalidateQueries({ queryKey: ["ddl-logs"] });
  };
  const generate = useMutation({
    mutationFn: async (tableName: string) => {
      const { data } = await client.POST("/schema-plans/generate", {
        body: { tableName },
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateAll,
  });
  const approve = useMutation({
    mutationFn: async (planId: number) => {
      const { data } = await client.POST("/schema-plans/{planId}/approve", {
        params: { path: { planId } },
      });
      return data!;
    },
    onSuccess: invalidateAll,
  });
  const reject = useMutation({
    mutationFn: async (args: { planId: number; reason: string }) => {
      const { data } = await client.POST("/schema-plans/{planId}/reject", {
        params: { path: { planId: args.planId } },
        body: { reason: args.reason },
      });
      return data!;
    },
    onSuccess: invalidateAll,
  });
  const execute = useMutation({
    mutationFn: async (planId: number) => {
      const { data } = await client.POST("/schema-plans/{planId}/execute", {
        params: { path: { planId } },
      });
      return data!;
    },
    onSuccess: invalidateAll,
  });
  return { generate, approve, reject, execute };
}
