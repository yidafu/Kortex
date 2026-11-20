import { ApiError, createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type {
  AuditMessagePage,
  ChannelHealthRecordPage,
  ChannelUsage,
  DeadLetterPage,
  JumpTarget,
  MessageAuditDetail,
  MessageChannel,
  MessageChannelUpsert,
  MessagePaths,
  MessageRule,
  MessageRulePage,
  MessageRuleUpsert,
  MessageStatsSummary,
  MessageTemplate,
  MessageTemplatePage,
  MessageTemplateUpsert,
  NotificationPage,
  NotificationSummary,
  TestSendRequest,
  UnreadCount,
} from "./api-types";

// 消息通知域 API 层（通知中心 /messages + 管理页族——todo-list 任务 9b）。
// Query 键族前缀 ["message", …]（apps/web 既有键族 grep 核对：runtime/workforce/sla/design/
// dispatch/widgets 均未占用）。分页走契约 Page/SizeParam 服务端分页（照 admin/meta 口径）；
// 幂等键随写操作携带（api-client 中间件已全局注入 X-Actor-Id——setActorIdProvider 单点）。
// paths 面 = 本目录 api-types 手镜 gen/message.d.ts（api-client index 未导出 message 域——文件头注记）。

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容）。
const client = createKortexClient<MessagePaths>("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

/** 错误 → 文案（code 附加为 `消息（409xx）`，照 admin/sla api errText 口径） */
export function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}

/** 404 族判定（40404 模板缺 / 40405 渠道未注册 / 40406 通知越权同码防枚举） */
export function isNotFound(err: unknown): boolean {
  return err instanceof ApiError && err.httpStatus === 404;
}

// ---------------------------------------------------------------------------
// 通知规则（N2：CRUD + 发布锁版本 + 启停两轴正交）
// ---------------------------------------------------------------------------

export interface RuleFilters {
  eventType: string;
  status: "" | "ENABLED" | "DISABLED";
}

export function useMessageRules(filters: RuleFilters) {
  return useQuery({
    queryKey: ["message", "rules", filters.eventType, filters.status] as const,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<MessageRulePage> => {
      const { data } = await client.GET("/message/rules", {
        params: {
          query: {
            page: 1,
            size: 100,
            ...(filters.eventType === "" ? {} : { eventType: filters.eventType }),
            ...(filters.status === "" ? {} : { status: filters.status }),
          },
        },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

export function useMessageRule(ruleKey: string) {
  return useQuery({
    queryKey: ["message", "rule", ruleKey] as const,
    queryFn: async (): Promise<MessageRule> => {
      const { data } = await client.GET("/message/rules/{ruleKey}", {
        params: { path: { ruleKey } },
      });
      return data!;
    },
  });
}

export function useMessageRuleMutations() {
  const qc = useQueryClient();
  const invalidate = () => void qc.invalidateQueries({ queryKey: ["message", "rules"] });
  const create = useMutation({
    mutationFn: async (body: MessageRuleUpsert) => {
      const { data } = await client.POST("/message/rules", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 编辑（ruleKey/eventType 不可改；编辑置回 DISABLED；versionNo 乐观锁冲突 409） */
  const update = useMutation({
    mutationFn: async (args: { ruleKey: string; body: MessageRuleUpsert }) => {
      const { data } = await client.PUT("/message/rules/{ruleKey}", {
        params: { path: { ruleKey: args.ruleKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 发布（version 递增 + 锁定模板当前已发布最高版；与启停两轴正交） */
  const publish = useMutation({
    mutationFn: async (ruleKey: string) => {
      const { data } = await client.POST("/message/rules/{ruleKey}/publish", {
        params: { path: { ruleKey }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 启用（须已发布——locked_template_version 非空判据，未发布 40972） */
  const enable = useMutation({
    mutationFn: async (ruleKey: string) => {
      const { data } = await client.POST("/message/rules/{ruleKey}/enable", {
        params: { path: { ruleKey }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 停用（可逆；已停用幂等） */
  const disable = useMutation({
    mutationFn: async (ruleKey: string) => {
      const { data } = await client.POST("/message/rules/{ruleKey}/disable", {
        params: { path: { ruleKey }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  return { create, update, publish, enable, disable };
}

/** 行 → PUT 载荷（整行回填——PUT 全量语义；ruleKey 与路径一致、eventType 与既有行一致） */
export function ruleUpsertOf(
  rule: MessageRule,
  overrides?: Partial<MessageRuleUpsert>,
): MessageRuleUpsert {
  return {
    ruleKey: rule.ruleKey,
    name: rule.name,
    eventType: rule.eventType,
    scopeFormKey: rule.scopeFormKey ?? null,
    conditionScript: rule.conditionScript ?? null,
    channelKey: rule.channelKey,
    templateKey: rule.templateKey,
    recipientRules: rule.recipientRules,
    ccRules: rule.ccRules ?? null,
    sendMode: rule.sendMode,
    mergeWindowSec: rule.mergeWindowSec ?? null,
    version: rule.versionNo,
    ...overrides,
  };
}

// ---------------------------------------------------------------------------
// 通知模板（N2：版本 + test-send）
// ---------------------------------------------------------------------------

export function useMessageTemplates(channelKey: string) {
  return useQuery({
    queryKey: ["message", "templates", channelKey] as const,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<MessageTemplatePage> => {
      const { data } = await client.GET("/message/templates", {
        params: {
          query: {
            page: 1,
            size: 100,
            ...(channelKey.trim() === "" ? {} : { channelKey: channelKey.trim() }),
          },
        },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

export function useMessageTemplate(templateKey: string | null) {
  return useQuery({
    queryKey: ["message", "template", templateKey ?? ""] as const,
    enabled: templateKey !== null,
    queryFn: async (): Promise<MessageTemplate> => {
      const { data } = await client.GET("/message/templates/{templateKey}", {
        params: { path: { templateKey: templateKey! } },
      });
      return data!;
    },
  });
}

export function useMessageTemplateMutations() {
  const qc = useQueryClient();
  const invalidate = () => void qc.invalidateQueries({ queryKey: ["message", "template"] });
  const invalidateList = () => void qc.invalidateQueries({ queryKey: ["message", "templates"] });
  const create = useMutation({
    mutationFn: async (body: MessageTemplateUpsert) => {
      const { data } = await client.POST("/message/templates", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: () => {
      invalidate();
      invalidateList();
    },
  });
  /** 编辑（仅 DRAFT——PUBLISHED 不可变 40971；PUT 路径权威载荷 templateKey 忽略） */
  const update = useMutation({
    mutationFn: async (args: { templateKey: string; body: MessageTemplateUpsert }) => {
      const { data } = await client.PUT("/message/templates/{templateKey}", {
        params: { path: { templateKey: args.templateKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: () => {
      invalidate();
      invalidateList();
    },
  });
  /** 发布（DRAFT → PUBLISHED 版本冻结） */
  const publish = useMutation({
    mutationFn: async (templateKey: string) => {
      const { data } = await client.POST("/message/templates/{templateKey}/publish", {
        params: { path: { templateKey }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: () => {
      invalidate();
      invalidateList();
    },
  });
  /** 测试发送（直投渠道不经发件箱——零状态机写入零统计；渲染宽松预览回显） */
  const testSend = useMutation({
    mutationFn: async (args: { templateKey: string; body: TestSendRequest }) => {
      const { data } = await client.POST("/message/templates/{templateKey}/test-send", {
        params: {
          path: { templateKey: args.templateKey },
          header: { "Idempotency-Key": idemKey() },
        },
        body: args.body,
      });
      return data!;
    },
  });
  return { create, update, publish, testSend };
}

// ---------------------------------------------------------------------------
// 渠道（D12/D13 能力自动发现——注册资产无新建/删除）
// ---------------------------------------------------------------------------

export function useMessageChannels() {
  return useQuery({
    queryKey: ["message", "channels"] as const,
    queryFn: async (): Promise<MessageChannel[]> => {
      const { data } = await client.GET("/message/channels");
      return data ?? [];
    },
  });
}

export function useMessageChannel(channelKey: string | null) {
  return useQuery({
    queryKey: ["message", "channel", channelKey ?? ""] as const,
    enabled: channelKey !== null && channelKey.trim() !== "",
    queryFn: async (): Promise<MessageChannel> => {
      const { data } = await client.GET("/message/channels/{channelKey}", {
        params: { path: { channelKey: channelKey! } },
      });
      return data!;
    },
  });
}

export function useMessageChannelMutations() {
  const qc = useQueryClient();
  const invalidate = () => void qc.invalidateQueries({ queryKey: ["message", "channel"] });
  const invalidateList = () => void qc.invalidateQueries({ queryKey: ["message", "channels"] });
  /** 配置字段级合并（null 字段保持既有；versionNo 乐观锁冲突 409） */
  const update = useMutation({
    mutationFn: async (args: { channelKey: string; body: MessageChannelUpsert }) => {
      const { data } = await client.PUT("/message/channels/{channelKey}", {
        params: { path: { channelKey: args.channelKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: () => {
      invalidate();
      invalidateList();
    },
  });
  /** 探活（写 kx_msg_health_log + health_status 同事务） */
  const healthCheck = useMutation({
    mutationFn: async (channelKey: string) => {
      const { data } = await client.POST("/message/channels/{channelKey}/health-check", {
        params: { path: { channelKey }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: () => {
      invalidate();
      invalidateList();
      void qc.invalidateQueries({ queryKey: ["message", "channel-health"] });
    },
  });
  return { update, healthCheck };
}

export function useChannelUsage(channelKey: string) {
  return useQuery({
    queryKey: ["message", "channel-usage", channelKey] as const,
    enabled: channelKey.trim() !== "",
    queryFn: async (): Promise<ChannelUsage> => {
      const { data } = await client.GET("/message/channels/{channelKey}/usage", {
        params: { path: { channelKey } },
      });
      return data!;
    },
  });
}

export function useChannelHealthRecords(channelKey: string, pageSize = 20) {
  return useQuery({
    queryKey: ["message", "channel-health", channelKey, pageSize] as const,
    enabled: channelKey.trim() !== "",
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<ChannelHealthRecordPage> => {
      const { data } = await client.GET("/message/channels/{channelKey}/health-records", {
        params: { path: { channelKey }, query: { page: 1, size: pageSize } },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

// ---------------------------------------------------------------------------
// 统计（11 字段口径）
// ---------------------------------------------------------------------------

export function useMessageStats() {
  return useQuery({
    queryKey: ["message", "stats"] as const,
    queryFn: async (): Promise<MessageStatsSummary> => {
      const { data } = await client.GET("/message/stats/summary");
      return data!;
    },
  });
}

// ---------------------------------------------------------------------------
// 审计（三段串联 + 四键检索）
// ---------------------------------------------------------------------------

export interface AuditFilters {
  businessKey: string;
  ruleKey: string;
  channelKey: string;
  status: "" | "PENDING" | "SENDING" | "SENT" | "DEAD";
}

export function useMessageAudit(filters: AuditFilters) {
  return useQuery({
    queryKey: ["message", "audit", filters] as const,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<AuditMessagePage> => {
      const { data } = await client.GET("/message/audit/messages", {
        params: {
          query: {
            page: 1,
            size: 100,
            ...(filters.businessKey.trim() === ""
              ? {}
              : { businessKey: filters.businessKey.trim() }),
            ...(filters.ruleKey.trim() === "" ? {} : { ruleKey: filters.ruleKey.trim() }),
            ...(filters.channelKey.trim() === "" ? {} : { channelKey: filters.channelKey.trim() }),
            ...(filters.status === "" ? {} : { status: filters.status }),
          },
        },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

export function useMessageAuditDetail(id: number | null) {
  return useQuery({
    queryKey: ["message", "audit-detail", id ?? 0] as const,
    enabled: id !== null && Number.isFinite(id),
    retry: false,
    queryFn: async (): Promise<MessageAuditDetail> => {
      const { data } = await client.GET("/message/audit/messages/{id}", {
        params: { path: { id: id! } },
      });
      return data!;
    },
  });
}

// ---------------------------------------------------------------------------
// 死信（重发/丢弃 40973 前置 + CSV 导出旁路信封）
// ---------------------------------------------------------------------------

export function useDeadLetters(handleStatus: "" | "UNHANDLED" | "RESENT" | "DISCARDED") {
  return useQuery({
    queryKey: ["message", "dead-letters", handleStatus] as const,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<DeadLetterPage> => {
      const { data } = await client.GET("/message/dead-letters", {
        params: {
          query: {
            page: 1,
            size: 100,
            ...(handleStatus === "" ? {} : { handleStatus }),
          },
        },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

export function useDeadLetterMutations() {
  const qc = useQueryClient();
  const invalidate = () => {
    void qc.invalidateQueries({ queryKey: ["message", "dead-letters"] });
    void qc.invalidateQueries({ queryKey: ["message", "stats"] });
    void qc.invalidateQueries({ queryKey: ["message", "audit"] });
  };
  /** 人工重发（DEAD→PENDING 复位 + unique_id 不变；前置 DEAD ∧ UNHANDLED 否则 40973） */
  const resend = useMutation({
    mutationFn: async (id: number) => {
      const { data } = await client.POST("/message/dead-letters/{id}/resend", {
        params: { path: { id }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 丢弃（UNHANDLED → DISCARDED——消息行不动保持 DEAD 审计链；重复操作 40973） */
  const discard = useMutation({
    mutationFn: async (id: number) => {
      const { data } = await client.POST("/message/dead-letters/{id}/discard", {
        params: { path: { id }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  return { resend, discard };
}

/** 死信导出 CSV（text/csv 直下载非 JSON 信封——raw fetch 旁路 openapi-fetch JSON 解包） */
export async function exportDeadLettersCsv(
  handleStatus: "" | "UNHANDLED" | "RESENT" | "DISCARDED",
): Promise<Blob> {
  const query = handleStatus === "" ? "" : `?handleStatus=${encodeURIComponent(handleStatus)}`;
  const response = await globalThis.fetch(`/api/message/dead-letters/export${query}`);
  if (!response.ok) {
    throw new Error(`export failed: HTTP ${response.status}`);
  }
  return await response.blob();
}

// ---------------------------------------------------------------------------
// 站内信通知中心（消费面只读 + 已读回执 + 深链）
// ---------------------------------------------------------------------------

export interface NotificationFilters {
  readStatus: "" | "UNREAD" | "READ";
  eventType: string;
}

export function useNotifications(filters: NotificationFilters, page: number, pageSize: number) {
  return useQuery({
    queryKey: ["message", "notifications", filters, page, pageSize] as const,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<NotificationPage> => {
      const { data } = await client.GET("/notifications", {
        params: {
          query: {
            page,
            size: pageSize,
            ...(filters.readStatus === "" ? {} : { readStatus: filters.readStatus }),
            ...(filters.eventType === "" ? {} : { eventType: filters.eventType }),
          },
        },
      });
      return data ?? { items: [], total: 0 };
    },
  });
}

export function useNotificationSummary() {
  return useQuery({
    queryKey: ["message", "notification-summary"] as const,
    queryFn: async (): Promise<NotificationSummary> => {
      const { data } = await client.GET("/notifications/summary");
      return data!;
    },
  });
}

/**
 * 未读角标轮询（AppShell——refetchInterval 30s；页面隐藏免轮询 = TanStack Query 缺省
 * refetchIntervalInBackground false 口径）。读失败静默（角标隐藏不阻塞壳）。
 */
export function useUnreadCount(pollMs = 30_000) {
  return useQuery({
    queryKey: ["message", "unread-count"] as const,
    refetchInterval: pollMs,
    retry: false,
    queryFn: async (): Promise<UnreadCount> => {
      const { data } = await client.GET("/notifications/unread-count");
      return data ?? { count: 0 };
    },
  });
}

export function useNotificationMutations() {
  const qc = useQueryClient();
  const invalidate = () => {
    void qc.invalidateQueries({ queryKey: ["message", "notifications"] });
    void qc.invalidateQueries({ queryKey: ["message", "notification-summary"] });
    void qc.invalidateQueries({ queryKey: ["message", "unread-count"] });
  };
  /** 单条已读回执（三前置条件 UPDATE——重复已读幂等返回 false 不判错） */
  const markRead = useMutation({
    mutationFn: async (id: number) => {
      const { data } = await client.POST("/notifications/{id}/read", {
        params: { path: { id }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 批量已读（body = id 集合 maxItems 200） */
  const batchRead = useMutation({
    mutationFn: async (ids: number[]) => {
      const { data } = await client.POST("/notifications/batch-read", {
        body: { ids },
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  /** 全部已读（当前操作人维度） */
  const readAll = useMutation({
    mutationFn: async () => {
      const { data } = await client.POST("/notifications/read-all", {
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidate,
  });
  return { markRead, batchRead, readAll };
}

export function useJumpTarget(id: number | null) {
  return useQuery({
    queryKey: ["message", "jump-target", id ?? 0] as const,
    enabled: id !== null,
    retry: false,
    queryFn: async (): Promise<JumpTarget> => {
      const { data } = await client.GET("/notifications/{id}/jump-target", {
        params: { path: { id: id! } },
      });
      return data!;
    },
  });
}

/** 深链跳转时序用（点击事件内命令式调用——非渲染期查询；详情读同权越权同码 40406） */
export async function fetchJumpTarget(id: number): Promise<JumpTarget> {
  const { data } = await client.GET("/notifications/{id}/jump-target", {
    params: { path: { id } },
  });
  return data!;
}
