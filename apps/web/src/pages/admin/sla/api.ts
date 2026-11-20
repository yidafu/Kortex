import { ApiError, createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type {
  DocumentDeadline,
  EscalationExecutionPage,
  EscalationPolicy,
  EscalationPolicyUpsert,
  SlaPaths,
  SlaPolicy,
  SlaPolicyUpsert,
  TaskDeadlineRecord,
} from "./api-types";

// SLA 域管理面 API 层（/admin/sla 页族——后端 S0–S2 已就绪：策略/链 CRUD + 时限详情；
// escalation-executions 随 S4、task-deadlines 随 S6 未到批 = NotImplementedError 50101 显式可辨，
// 查询页按契约消费、50101 呈现降级态不判错死循环）。
// Query 键族前缀 ["sla", …]（apps/web 既有键族无碰撞——2026-11-17 grep 核对：无 ["sla"] 键）。
// 策略/链清单 = 契约「资产数小全量返回」——无分页参数，不接前端切片（口径注记：契约无 page/size）。
// 执行记录分页走契约 Page/SizeParam。错误码语义（SlaErrorCodes.kt 权威）：
// 40993/40954 = 创建键冲突；40994/40955 = PUT·DELETE 乐观锁冲突；42278 = 档位值域非法。

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容）。
// paths 面 = 本目录 api-types 手镜 gen/sla.d.ts（api-client index 未导出 sla 域——文件头注记）。
const client = createKortexClient<SlaPaths>("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

/** 错误 → 文案（code 附加为 `消息（409xx）`，照 admin/meta api errText 口径） */
export function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}

/** 50101 判定（查询页降级态口径——NotImplementedError 显式可辨，呈现 Empty 不判错重试） */
export function isNotImplemented(err: unknown): boolean {
  return err instanceof ApiError && err.code === 50101;
}

/** 404 判定（无时限记录空态口径——非错误横幅） */
export function isNotFound(err: unknown): boolean {
  return err instanceof ApiError && err.httpStatus === 404;
}

// ---------------------------------------------------------------------------
// SLA 策略（S1）
// ---------------------------------------------------------------------------

/** 策略资产列表（含停用——小全量；绑定引用选择与管理页消费双源） */
export function useSlaPolicies() {
  return useQuery({
    queryKey: ["sla", "policies"],
    queryFn: async (): Promise<SlaPolicy[]> => {
      const { data } = await client.GET("/sla-policies");
      return data ?? [];
    },
  });
}

export function useSlaPolicyMutations() {
  const qc = useQueryClient();
  const invalidatePolicies = () => void qc.invalidateQueries({ queryKey: ["sla", "policies"] });
  const create = useMutation({
    mutationFn: async (body: SlaPolicyUpsert) => {
      const { data } = await client.POST("/sla-policies", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidatePolicies,
  });
  /** 更新（slaKey 不可改；version 乐观锁——冲突 40994；内容变更实时生效） */
  const update = useMutation({
    mutationFn: async (args: { slaKey: string; body: SlaPolicyUpsert }) => {
      const { data } = await client.PUT("/sla-policies/{slaKey}", {
        params: { path: { slaKey: args.slaKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidatePolicies,
  });
  /** 删除（在途绑定退化无 SLA 行为——引用不回溯改写；version 冲突 40994） */
  const remove = useMutation({
    mutationFn: async (args: { slaKey: string; version: number }) => {
      await client.DELETE("/sla-policies/{slaKey}", {
        params: {
          path: { slaKey: args.slaKey },
          query: { version: args.version },
          header: { "Idempotency-Key": idemKey() },
        },
      });
      return true;
    },
    onSuccess: invalidatePolicies,
  });
  return { create, update, remove };
}

/** 行 → PUT/启停载荷（整行回填——PUT 全量语义；versionNo 摘到 version 位） */
export function slaUpsertOf(
  policy: SlaPolicy,
  overrides?: Partial<SlaPolicyUpsert>,
): SlaPolicyUpsert {
  return {
    slaKey: policy.slaKey,
    name: policy.name,
    enabled: policy.enabled,
    tto: policy.tto,
    ttr: policy.ttr,
    calendarKey: policy.calendarKey ?? null,
    pause: policy.pause,
    ttoBreachAction: policy.ttoBreachAction,
    escalationKey: policy.escalationKey ?? null,
    description: policy.description ?? null,
    version: policy.versionNo,
    ...overrides,
  };
}

// ---------------------------------------------------------------------------
// 升级链（S1 落 CRUD；执行面随 S4）
// ---------------------------------------------------------------------------

export function useEscalations() {
  return useQuery({
    queryKey: ["sla", "escalations"],
    queryFn: async (): Promise<EscalationPolicy[]> => {
      const { data } = await client.GET("/escalation-policies");
      return data ?? [];
    },
  });
}

export function useEscalationMutations() {
  const qc = useQueryClient();
  const invalidateEscalations = () =>
    void qc.invalidateQueries({ queryKey: ["sla", "escalations"] });
  const create = useMutation({
    mutationFn: async (body: EscalationPolicyUpsert) => {
      const { data } = await client.POST("/escalation-policies", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateEscalations,
  });
  /** 更新（escalationKey 不可改；version 乐观锁——冲突 40955；运行中对象按新内容执行） */
  const update = useMutation({
    mutationFn: async (args: { escalationKey: string; body: EscalationPolicyUpsert }) => {
      const { data } = await client.PUT("/escalation-policies/{escalationKey}", {
        params: { path: { escalationKey: args.escalationKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateEscalations,
  });
  /** 删除（引用退化为不执行升级链——执行记录保留供查询；version 冲突 40955） */
  const remove = useMutation({
    mutationFn: async (args: { escalationKey: string; version: number }) => {
      await client.DELETE("/escalation-policies/{escalationKey}", {
        params: {
          path: { escalationKey: args.escalationKey },
          query: { version: args.version },
          header: { "Idempotency-Key": idemKey() },
        },
      });
      return true;
    },
    onSuccess: invalidateEscalations,
  });
  return { create, update, remove };
}

/** 行 → PUT/启停载荷（整行回填 + tiers；versionNo 摘到 version 位） */
export function escalationUpsertOf(
  policy: EscalationPolicy,
  overrides?: Partial<EscalationPolicyUpsert>,
): EscalationPolicyUpsert {
  return {
    escalationKey: policy.escalationKey,
    name: policy.name,
    enabled: policy.enabled,
    tiers: policy.tiers,
    minGapMinutes: policy.minGapMinutes ?? null,
    repeatIntervalMinutes: policy.repeatIntervalMinutes ?? null,
    description: policy.description ?? null,
    version: policy.versionNo,
    ...overrides,
  };
}

// ---------------------------------------------------------------------------
// 档位执行记录（S4 未到批——50101 降级）
// ---------------------------------------------------------------------------

export function useEscalationExecutionsPage(args: {
  businessKey: string;
  escalationKey: string;
  page: number;
  pageSize: number;
  /** 查询就绪 = 筛选至少其一非空（契约注记 businessKey/escalationKey 至少其一） */
  enabled: boolean;
}) {
  const { businessKey, escalationKey, page, pageSize, enabled } = args;
  return useQuery({
    queryKey: ["sla", "executions", businessKey, escalationKey, page, pageSize] as const,
    enabled,
    // 50101（S4 未到批）不重试——降级态呈现，不判错死循环（全局 retry 对 5xx 会重试 3 次）
    retry: false,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<EscalationExecutionPage> => {
      const { data } = await client.GET("/escalation-executions", {
        params: {
          query: {
            page,
            size: pageSize,
            ...(businessKey.trim() === "" ? {} : { businessKey: businessKey.trim() }),
            ...(escalationKey.trim() === "" ? {} : { escalationKey: escalationKey.trim() }),
          },
        },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

// ---------------------------------------------------------------------------
// 单据时限（S2 详情已实现；task-deadlines 随 S6 = 50101 降级）
// ---------------------------------------------------------------------------

export function useDocumentDeadline(businessKey: string | null) {
  return useQuery({
    queryKey: ["sla", "deadline", businessKey ?? ""],
    enabled: businessKey !== null && businessKey.trim() !== "",
    // 404 = 无时限记录确定性空态（非瞬时错误）——不重试（与 task-deadlines 50101 降级同口径）
    retry: false,
    queryFn: async (): Promise<DocumentDeadline> => {
      const { data } = await client.GET("/documents/{businessKey}/deadline", {
        params: { path: { businessKey: businessKey!.trim() } },
      });
      return data!;
    },
  });
}

export function useTaskDeadlines(businessKey: string | null) {
  return useQuery({
    queryKey: ["sla", "task-deadlines", businessKey ?? ""],
    enabled: businessKey !== null && businessKey.trim() !== "",
    retry: false,
    queryFn: async (): Promise<TaskDeadlineRecord[]> => {
      const { data } = await client.GET("/documents/{businessKey}/task-deadlines", {
        params: { path: { businessKey: businessKey!.trim() } },
      });
      return data ?? [];
    },
  });
}
