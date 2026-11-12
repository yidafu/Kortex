import { createKortexClient } from "@kortex/api-client";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";

// 数据表建模器 API 层（Query 键对齐表单设计器核心设计 §2-5 键表口径；
// mutation 不入表，onSuccess 定向 invalidate）。幂等头随写操作手动携带（client 自动注入挂账）。

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容，client.ts 注）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

export type TableEntry = import("@kortex/api-client").components["schemas"]["TableEntry"];
export type TableDef = import("@kortex/api-client").components["schemas"]["TableDef"];
export type TableCreate = import("@kortex/api-client").components["schemas"]["TableCreate"];
export type TableDefUpdate = import("@kortex/api-client").components["schemas"]["TableDefUpdate"];
export type SchemaPlan = import("@kortex/api-client").components["schemas"]["SchemaPlan"];
export type SchemaPlanDetail =
  import("@kortex/api-client").components["schemas"]["SchemaPlanDetail"];
export type DdlLogEntry = import("@kortex/api-client").components["schemas"]["DdlLogEntry"];

export function useTables() {
  return useQuery({
    queryKey: ["tables"],
    queryFn: async () => {
      const { data } = await client.GET("/tables", { params: { query: { page: 1, size: 200 } } });
      return data?.items ?? [];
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

export function useSchemaPlans() {
  return useQuery({
    queryKey: ["schema-plans"],
    queryFn: async () => {
      const { data } = await client.GET("/schema-plans", {
        params: { query: { page: 1, size: 200 } },
      });
      return data?.items ?? [];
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

export function useDdlLogs() {
  return useQuery({
    queryKey: ["ddl-logs"],
    queryFn: async () => {
      const { data } = await client.GET("/ddl-change-logs", {
        params: { query: { page: 1, size: 200 } },
      });
      return data?.items ?? [];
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
