// 消息通知域线格式类型（通知中心 /messages + 管理页族消费面——todo-list 任务 9b / 设计文档 §4.1）。
// 类型权威 = packages/api-client/src/gen/message.d.ts（openapi/message.yaml N0–N4 生成物，2196 行）；
// 本文件按 gen 产物逐形镜像 —— 原因与挂账口径同 pages/admin/sla/api-types.ts：
// @kortex/api-client 包 index 未导出 message 域类型面（exports 封闭子路径），本批禁改 api-client。
// 挂账：api-client index 增补 messagePaths/messageComponents 导出面后本文件整体收敛为投影别名；
// 字段名/可空性与 gen/message.d.ts 不一致即视为缺陷。
// 错误码语义（权威 = openapi/message.yaml 端点注 + kortex-message 域）：40970 规则键冲突 /
// 40971 模板发布后不可变 / 40972 规则未发布不可启用 / 40973 死信前置不满足（重复操作同码）/
// 40404 模板缺 / 40405 渠道未注册 / 40406 通知不存在或越权（同码防枚举）/ 40302 审计参与视角拒绝。

// ---------- 接收人规则（oneOf 判别——七分支） ----------
export type RecipientRule =
  | RecipientRuleInitiator
  | RecipientRuleFixedUsers
  | RecipientRuleTaskAssignee
  | RecipientRuleTaskCandidates
  | RecipientRuleDispatchResult
  | RecipientRuleOrgRole
  | RecipientRuleExpression;

export interface RecipientRuleInitiator {
  type: "initiator";
}

export interface RecipientRuleFixedUsers {
  type: "fixed_users";
  /** 人员键（username）集（非空必携——缺/空构造期拒 42220） */
  users: string[];
}

export interface RecipientRuleTaskAssignee {
  type: "task_assignee";
}

export interface RecipientRuleTaskCandidates {
  type: "task_candidates";
}

export interface RecipientRuleDispatchResult {
  /** 分派结果角色键（缺/空构造期拒 42220） */
  type: "dispatch_result";
  roleKey: string;
}

export interface RecipientRuleOrgRole {
  type: "org_role";
  /** 组织键（行政树含自身子树展开） */
  orgKey: string;
  roleKey: string;
}

export interface RecipientRuleExpression {
  type: "expression";
  /** 唯一形态 function evaluate(ctx){...}（异常 = 空集 EMPTY_RECIPIENTS 留痕） */
  script: string;
}

/** 判别键并集（编辑器分支切换——schema oneOf discriminator 投影） */
export const RECIPIENT_RULE_TYPES = [
  "initiator",
  "fixed_users",
  "task_assignee",
  "task_candidates",
  "dispatch_result",
  "org_role",
  "expression",
] as const;

// ---------- 通知规则 ----------
export interface MessageRule {
  ruleKey: string;
  name: string;
  status: "ENABLED" | "DISABLED";
  /** 事件类型锚（MessageEvents wire 值；创建后不可改） */
  eventType: string;
  /** 作用域（NULL=全部；非空 = event.formKey 精确匹配） */
  scopeFormKey?: string | null;
  conditionScript?: string | null;
  channelKey: string;
  templateKey: string;
  /** 发布锁定模板版（非空 = 已发布判据） */
  lockedTemplateVersion?: number | null;
  recipientRules: RecipientRule[];
  ccRules?: RecipientRule[] | null;
  sendMode: "IMMEDIATE" | "MERGE";
  mergeWindowSec?: number | null;
  /** 发布版本（发布递增；新建 0） */
  version: number;
  /** 乐观锁版本（PUT 必填回传，冲突 409） */
  versionNo: number;
  createBy?: string | null;
  createTime?: string | null;
  updateBy?: string | null;
  updateTime?: string | null;
}

export interface MessageRuleUpsert {
  ruleKey: string;
  name: string;
  eventType: string;
  scopeFormKey?: string | null;
  conditionScript?: string | null;
  channelKey: string;
  templateKey: string;
  recipientRules: RecipientRule[];
  ccRules?: RecipientRule[] | null;
  sendMode: "IMMEDIATE" | "MERGE";
  mergeWindowSec?: number | null;
  /** PUT 必填（乐观锁——冲突 409） */
  version?: number;
}

export interface MessageRulePage {
  items: MessageRule[];
  total: number;
  page?: number;
  size?: number;
}

// ---------- 通知模板 ----------
export interface MessageTemplate {
  templateKey: string;
  version: number;
  channelKey: string;
  /** {{key}} 占位渲染 */
  title: string;
  body: string;
  status: "DRAFT" | "PUBLISHED";
  createBy?: string | null;
  createTime?: string | null;
  updateBy?: string | null;
  updateTime?: string | null;
}

export interface MessageTemplateUpsert {
  /** POST 必携；PUT 路径权威，载荷值忽略 */
  templateKey: string;
  channelKey: string;
  title: string;
  body: string;
}

export interface MessageTemplatePage {
  items: MessageTemplate[];
  total: number;
  page?: number;
  size?: number;
}

export interface TestSendRequest {
  /** 接收人人员键（username） */
  recipientId: string;
  /** 样例上下文（宽松渲染未知键保留原样可排查） */
  sampleContext?: Record<string, unknown>;
}

export interface TestSendResult {
  success: boolean;
  channelKey: string;
  title: string;
  body: string;
  /** 运行态失败 errorCode 字符串（不占五位码段） */
  errorCode?: string | null;
}

// ---------- 统计摘要（11 字段口径） ----------
export interface MessageStatsSummary {
  total: number;
  pending: number;
  sending: number;
  /** PENDING ∧ retry_count > 0（退避重试中） */
  retrying: number;
  sentLast24h: number;
  dead: number;
  /** 死信 UNHANDLED 待处置数 */
  deadUnhandled: number;
  /** 今日（UTC 日界）SENT 数 */
  sentToday: number;
  /** 24h 尝试成功率（尝试链口径；无尝试 = null） */
  successRate24h?: number | null;
  /** 24h 新建合并行数（MERGE 抑制观测量） */
  mergedLast24h: number;
  /** 今日按渠道发送分布（channelKey → count） */
  sentTodayByChannel: { [key: string]: number };
}

// ---------- 渠道 ----------
export interface MessageChannel {
  channelKey: string;
  /** CORE / PLUGIN:<id>:<version>——一期恒 CORE */
  source: string;
  name: string;
  /** C-36 渲染失败回退渲染目标（空 = 原文兜底） */
  defaultTemplateKey?: string | null;
  /** JSON Schema 载体（fields[]，encrypted=true 字段标记加密——配置页按 schema 渲染） */
  configSchema?: Record<string, unknown> | null;
  rateLimitPerMin: number;
  retryMax: number;
  /** 硬约束 < 悬挂回收窗 300s */
  sendTimeoutSec: number;
  status: "ENABLED" | "DISABLED";
  healthStatus: "OK" | "FAULT" | "UNKNOWN";
  lastHealthAt?: string | null;
  versionNo: number;
  createBy?: string | null;
  createTime?: string | null;
  updateBy?: string | null;
  updateTime?: string | null;
}

export interface MessageChannelUpsert {
  name?: string | null;
  defaultTemplateKey?: string | null;
  rateLimitPerMin?: number | null;
  retryMax?: number | null;
  sendTimeoutSec?: number | null;
  status?: "ENABLED" | "DISABLED" | null;
  /** 乐观锁版本（PUT 必填，冲突 409） */
  versionNo: number;
}

export interface ChannelHealthResult {
  channelKey: string;
  healthy: boolean;
  /** 明细（脱敏） */
  detail?: string | null;
  checkedAt: string;
}

export interface ChannelUsage {
  channelKey: string;
  ruleCount: number;
  templateCount: number;
  deliverySentLast24h: number;
  deliveryFailedLast24h: number;
}

export interface ChannelHealthRecord {
  channelKey: string;
  healthy: boolean;
  detail?: string | null;
  /** 探活发起人（SYSTEM = 定时探活预留） */
  checkedBy?: string | null;
  checkedAt: string;
}

export interface ChannelHealthRecordPage {
  items: ChannelHealthRecord[];
  total: number;
  page?: number;
  size?: number;
}

// ---------- 审计（三段串联） ----------
export interface AuditMessage {
  id: number;
  businessKey?: string | null;
  eventId: string;
  /** 三层幂等第二层（四键检索锚——审计串联键） */
  uniqueId?: string;
  traceId?: string | null;
  ruleKey: string;
  ruleVersion: number;
  templateKey: string;
  templateVersion: number;
  channelKey: string;
  recipientId: string;
  recipientName?: string | null;
  recipientType: "TO" | "CC";
  title: string;
  /** 渲染产物（详情面携带，列表 null） */
  body?: string | null;
  /** 合并行窗口幂等锚（独立行 null） */
  mergeGroupKey?: string | null;
  status: "PENDING" | "SENDING" | "SENT" | "DEAD";
  sendingSince?: string | null;
  retryCount: number;
  maxRetry: number;
  nextAttemptAt?: string | null;
  /** 运行态错误留痕（errorCode: message） */
  lastError?: string | null;
  sentAt?: string | null;
  manualResent: boolean;
  /** 冗余事件维度（事件行清理后 null） */
  eventType?: string | null;
  eventOccurredAt?: string | null;
  actorUsername?: string | null;
  createTime: string;
  updateTime?: string;
}

export interface AuditMessagePage {
  items: AuditMessage[];
  total: number;
  page?: number;
  size?: number;
}

export interface AuditEventSegment {
  eventId: string;
  eventType: string;
  occurredAt: string;
  actorSnapshot?: string | null;
  traceId?: string | null;
  businessKey?: string | null;
  formKey?: string | null;
  taskId?: string | null;
  status: "PENDING_MATCH" | "MATCHED" | "FAILED";
  /** 匹配摘要（ruleKey:N / NO_RULE / EMPTY_RECIPIENTS / TEMPLATE_MISSING 词表） */
  matchResult?: string | null;
  matchError?: string | null;
  matchRetryCount: number;
}

export interface SendAttempt {
  attemptNo: number;
  result: "SUCCESS" | "FAIL";
  errorCode?: string | null;
  errorMessage?: string | null;
  sentAt: string;
}

export interface MessageAuditDetail {
  message: AuditMessage;
  event?: AuditEventSegment | null;
  /** 尝试链升序 */
  attempts: SendAttempt[];
  /** 站内信回执反查（idempotent_id = unique_id） */
  readStatus?: string | null;
  readAt?: string | null;
}

// ---------- 死信 ----------
export interface DeadLetter {
  id: number;
  messageId: number;
  uniqueId: string;
  eventId: string;
  businessKey?: string | null;
  ruleKey: string;
  channelKey: string;
  recipientId: string;
  title: string;
  /** 最后失败原因（errorCode: message） */
  failReason: string;
  retryCount: number;
  deadAt: string;
  handleStatus: "UNHANDLED" | "RESENT" | "DISCARDED";
  handledBy?: string | null;
  handleNote?: string | null;
  handleTime?: string | null;
  /** 首次死亡时刻（再死亡保持） */
  createTime: string;
}

export interface DeadLetterPage {
  items: DeadLetter[];
  total: number;
  page?: number;
  size?: number;
}

// ---------- 站内信（通知中心） ----------
export interface Notification {
  id: number;
  recipientId: string;
  title: string;
  content: string;
  /** 列表类型筛选锚 */
  eventType: string;
  /** 源单据定位 */
  businessKey?: string | null;
  /** 深链类型（现役恒 DETAIL——task_id 推导随任务面批启用） */
  targetType: "START" | "TODO" | "DETAIL";
  taskId?: string | null;
  sourceLink?: string | null;
  readStatus: "UNREAD" | "READ";
  readAt?: string | null;
  createTime: string;
}

export interface NotificationPage {
  items: Notification[];
  total: number;
  page?: number;
  size?: number;
}

export interface NotificationSummary {
  total: number;
  unread: number;
  groups: { eventType: string; total: number; unread: number }[];
}

export interface UnreadCount {
  count: number;
}

export interface BatchReadRequest {
  /** 契约上限 200 */
  ids: number[];
}

export interface BatchReadResult {
  /** 推进条数（已读态幂等不计） */
  updated: number;
}

/** 深链解析四元组（前端据此路由——现役 DETAIL 单形态） */
export interface JumpTarget {
  targetType: "START" | "TODO" | "DETAIL";
  businessKey?: string | null;
  taskId?: string | null;
  sourceLink?: string | null;
}

// ---------- 域路径面（openapi-fetch Client<Paths> 同构——逐 path 镜像 gen/message.d.ts） ----------
export interface MessagePaths {
  "/message/rules": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: {
          page?: number;
          size?: number;
          eventType?: string;
          status?: "ENABLED" | "DISABLED";
        };
        header?: never;
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageRulePage };
        };
      };
    };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path?: never;
        cookie?: never;
      };
      requestBody: { content: { "application/json": MessageRuleUpsert } };
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": MessageRule } };
      };
    };
  };
  "/message/rules/{ruleKey}": {
    parameters: { query?: never; header?: never; path: { ruleKey: string }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { ruleKey: string }; cookie?: never };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": MessageRule } };
      };
    };
    put: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { ruleKey: string };
        cookie?: never;
      };
      requestBody: { content: { "application/json": MessageRuleUpsert } };
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": MessageRule } };
      };
    };
  };
  "/message/rules/{ruleKey}/publish": {
    parameters: { query?: never; header?: never; path: { ruleKey: string }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { ruleKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": MessageRule } };
      };
    };
  };
  "/message/rules/{ruleKey}/enable": {
    parameters: { query?: never; header?: never; path: { ruleKey: string }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { ruleKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": MessageRule } };
      };
    };
  };
  "/message/rules/{ruleKey}/disable": {
    parameters: { query?: never; header?: never; path: { ruleKey: string }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { ruleKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": MessageRule } };
      };
    };
  };
  "/message/templates": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: { page?: number; size?: number; channelKey?: string };
        header?: never;
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageTemplatePage };
        };
      };
    };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path?: never;
        cookie?: never;
      };
      requestBody: { content: { "application/json": MessageTemplateUpsert } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageTemplate };
        };
      };
    };
  };
  "/message/templates/{templateKey}": {
    parameters: { query?: never; header?: never; path: { templateKey: string }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { templateKey: string }; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageTemplate };
        };
      };
    };
    put: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { templateKey: string };
        cookie?: never;
      };
      requestBody: { content: { "application/json": MessageTemplateUpsert } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageTemplate };
        };
      };
    };
  };
  "/message/templates/{templateKey}/publish": {
    parameters: { query?: never; header?: never; path: { templateKey: string }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { templateKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageTemplate };
        };
      };
    };
  };
  "/message/templates/{templateKey}/test-send": {
    parameters: { query?: never; header?: never; path: { templateKey: string }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { templateKey: string };
        cookie?: never;
      };
      requestBody: { content: { "application/json": TestSendRequest } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": TestSendResult };
        };
      };
    };
  };
  "/message/stats/summary": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path?: never; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageStatsSummary };
        };
      };
    };
  };
  "/message/channels": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path?: never; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageChannel[] };
        };
      };
    };
  };
  "/message/channels/{channelKey}": {
    parameters: { query?: never; header?: never; path: { channelKey: string }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { channelKey: string }; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageChannel };
        };
      };
    };
    put: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { channelKey: string };
        cookie?: never;
      };
      requestBody: { content: { "application/json": MessageChannelUpsert } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageChannel };
        };
      };
    };
  };
  "/message/channels/{channelKey}/health-check": {
    parameters: { query?: never; header?: never; path: { channelKey: string }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { channelKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": ChannelHealthResult };
        };
      };
    };
  };
  "/message/channels/{channelKey}/usage": {
    parameters: { query?: never; header?: never; path: { channelKey: string }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { channelKey: string }; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": ChannelUsage };
        };
      };
    };
  };
  "/message/channels/{channelKey}/health-records": {
    parameters: { query?: never; header?: never; path: { channelKey: string }; cookie?: never };
    get: {
      parameters: {
        query?: { page?: number; size?: number };
        header?: never;
        path: { channelKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": ChannelHealthRecordPage };
        };
      };
    };
  };
  "/message/audit/messages": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: {
          page?: number;
          size?: number;
          businessKey?: string;
          recipientId?: string;
          ruleKey?: string;
          channelKey?: string;
          status?: "PENDING" | "SENDING" | "SENT" | "DEAD";
          createdFrom?: string;
          createdTo?: string;
        };
        header?: never;
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": AuditMessagePage };
        };
      };
    };
  };
  "/message/audit/messages/{id}": {
    parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": MessageAuditDetail };
        };
      };
    };
  };
  "/message/dead-letters": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: {
          page?: number;
          size?: number;
          handleStatus?: "UNHANDLED" | "RESENT" | "DISCARDED";
        };
        header?: never;
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": DeadLetterPage };
        };
      };
    };
  };
  "/message/dead-letters/export": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: { handleStatus?: "UNHANDLED" | "RESENT" | "DISCARDED" };
        header?: never;
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "text/csv": string } };
      };
    };
  };
  "/message/dead-letters/{id}/resend": {
    parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { id: number };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": number } };
      };
    };
  };
  "/message/dead-letters/{id}/discard": {
    parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { id: number };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": boolean } };
      };
    };
  };
  "/notifications": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: {
          page?: number;
          size?: number;
          eventType?: string;
          readStatus?: "UNREAD" | "READ";
          createdFrom?: string;
          createdTo?: string;
        };
        header?: never;
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": NotificationPage };
        };
      };
    };
  };
  "/notifications/summary": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path?: never; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": NotificationSummary };
        };
      };
    };
  };
  "/notifications/unread-count": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path?: never; cookie?: never };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": UnreadCount } };
      };
    };
  };
  "/notifications/{id}": {
    parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": Notification };
        };
      };
    };
  };
  "/notifications/{id}/read": {
    parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { id: number };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": boolean } };
      };
    };
  };
  "/notifications/batch-read": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path?: never;
        cookie?: never;
      };
      requestBody: { content: { "application/json": BatchReadRequest } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": BatchReadResult };
        };
      };
    };
  };
  "/notifications/read-all": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": BatchReadResult };
        };
      };
    };
  };
  "/notifications/{id}/jump-target": {
    parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": JumpTarget } };
      };
    };
  };
}
