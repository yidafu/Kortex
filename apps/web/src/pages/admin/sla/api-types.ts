// SLA 域线格式类型（管理面 /admin/sla 页族消费面）。
// 类型权威 = packages/api-client/src/gen/sla.d.ts（openapi/sla.yaml S0 携带面生成物）；
// 本文件按 gen 产物逐形镜像 —— 原因：@kortex/api-client 包 index 目前只导出 design/dispatch
// 两域类型面（exports 也未开放子路径，tsc bundler 解析实证不可达），而本批禁改 packages 其他包。
// 挂账：api-client index 增补 `slaPaths / slaComponents` 导出面后（照 dispatchComponents
// 先例），本文件整体收敛为投影别名；字段名/可空性与 gen/sla.d.ts 不一致即视为缺陷。
// 错误码语义（权威 = openapi/sla.yaml + kortex-sla SlaErrorCodes.kt，2026-11-17 后端核对）：
// 40993 SLA 策略键冲突（POST）/ 40994 SLA 策略乐观锁冲突（PUT·DELETE version）/
// 40954 升级链键冲突（POST）/ 40955 升级链乐观锁冲突（PUT·DELETE version）/ 42278 档位值域非法。

// ---------- 枚举 ----------
export type SlaClockType = "DURATION" | "AT" | "ABSOLUTE";
export type TtoBreachAction = "REMIND" | "ESCALATION" | "AUTO_ASSIGN" | "RECALL_REDISPATCH";
export type TriggerType = "TTO_BREACH" | "TTR_BREACH" | "TASK_DWELL" | "DOC_DWELL";
export type TargetType =
  | "ROLE"
  | "ORG"
  | "SUPERVISOR"
  | "REGION_DISPATCH_CENTER"
  | "COMPANY_DISPATCH_CENTER";
export type TargetRelativeTo = "INITIATOR" | "CURRENT_HANDLER";
export type DeadlineRowStatus = "ACTIVE" | "INVALID";
export type WorkOrderDocStatus =
  | "PENDING_APPROVAL"
  | "PENDING_DISPATCH"
  | "PENDING_ACCEPT"
  | "PROCESSING"
  | "CLOSED"
  | "CANCELLED";
export type DeadlineConclusion = "NONE" | "ON_TIME" | "OVERDUE";
export type DeadlineMark = "NONE" | "URGED" | "OVERDUE" | "BREACHED";
export type TaskClockStatus = "RUNNING" | "STOPPED";
export type ExecutionStatus = "SUCCESS" | "FAILED" | "SKIPPED";
export type ExecutionObjectType = "TASK" | "DOC";

// ---------- 时限口径 / 暂停规则 ----------
export interface SlaClockConfig {
  type: SlaClockType;
  /** type=DURATION 必填（ISO-8601，如 PT2H） */
  duration?: string;
  /** type=AT 必填（HH:mm） */
  at?: string;
}

export interface SlaPauseConfig {
  /** 挂起暂停（恒 true——false 资产毒化 422 拒） */
  suspended: boolean;
  /** 委托中是否计时（false=计时） */
  delegate: boolean;
  /** 等待态是否计时（false=计时） */
  waiting: boolean;
}

// ---------- SLA 策略 ----------
export interface SlaPolicy {
  slaKey: string;
  name: string;
  enabled: boolean;
  tto: SlaClockConfig;
  ttr: SlaClockConfig;
  calendarKey?: string | null;
  pause: SlaPauseConfig;
  ttoBreachAction: TtoBreachAction;
  escalationKey?: string | null;
  description?: string | null;
  /** 乐观锁版本（PUT/DELETE 携带，冲突 40994） */
  versionNo: number;
  updateTime?: string | null;
}

export interface SlaPolicyUpsert {
  /** ^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$（创建后不可改） */
  slaKey: string;
  name: string;
  enabled: boolean;
  tto: SlaClockConfig;
  ttr: SlaClockConfig;
  calendarKey?: string | null;
  pause: SlaPauseConfig;
  ttoBreachAction: TtoBreachAction;
  escalationKey?: string | null;
  description?: string | null;
  /** PUT 必填（乐观锁——冲突 40994） */
  version?: number;
}

// ---------- 升级链 ----------
export interface EscalationTier {
  triggerType: TriggerType;
  /** TASK_DWELL/DOC_DWELL 必填（ISO-8601 时长）；TTO/TTR_BREACH 忽略 */
  threshold?: string;
  /** 内置动作键（大写七键）∪ 插件动作键（小写连字符） */
  action: string;
  actionParams?: { [key: string]: string };
  target: {
    type: TargetType;
    /** type=ROLE|ORG 必填（角色键/组织键） */
    ref?: string | null;
    /** type=SUPERVISOR 必填（≥1——防自批上级链第 N 级） */
    level?: number | null;
    /** 缺省 INITIATOR */
    relativeTo?: TargetRelativeTo | null;
  };
  /** null = 幂等一次不重复 */
  repeatIntervalMinutes?: number | null;
}

export interface EscalationPolicy {
  escalationKey: string;
  name: string;
  enabled: boolean;
  /** 1..20 档（空/超 20 拒 42278） */
  tiers: EscalationTier[];
  /** null = 平台配置缺省 15min */
  minGapMinutes?: number | null;
  /** null = 平台配置缺省 240min */
  repeatIntervalMinutes?: number | null;
  description?: string | null;
  /** 乐观锁版本（PUT/DELETE 携带，冲突 40955） */
  versionNo: number;
  updateTime?: string | null;
}

export interface EscalationPolicyUpsert {
  escalationKey: string;
  name: string;
  enabled: boolean;
  tiers: EscalationTier[];
  minGapMinutes?: number | null;
  repeatIntervalMinutes?: number | null;
  description?: string | null;
  /** PUT 必填（乐观锁——冲突 40955） */
  version?: number;
}

// ---------- 档位执行记录（实现随 S4——后端未到批 = 50101 显式可辨） ----------
export interface EscalationExecution {
  id: number;
  escalationKey: string;
  objectType: ExecutionObjectType;
  objectKey: string;
  businessKey?: string | null;
  tierIndex: number;
  triggerType: TriggerType;
  action: string;
  targets?: string[] | null;
  status: ExecutionStatus;
  detail?: string | null;
  executedAt: string;
}

export interface EscalationExecutionPage {
  items: EscalationExecution[];
  total: number;
  page?: number;
  size?: number;
}

// ---------- 单据时限（S2 已实现） ----------
export interface DocumentDeadline {
  businessKey: string;
  slaKey?: string | null;
  status: DeadlineRowStatus;
  docStatus: WorkOrderDocStatus;
  deadlineAt?: string | null;
  dueAt?: string | null;
  conclusion: DeadlineConclusion;
  deadlineMark: DeadlineMark;
  suspended?: boolean;
  urgeDeadlineAt?: string | null;
  overdueAt?: string | null;
  escalatedAt?: string | null;
  updateTime?: string | null;
}

// ---------- 任务级 TTO 时钟（随 S6 任务面供给批——契约先行 50101） ----------
export interface TaskDeadlineRecord {
  taskId: string;
  businessKey: string;
  instanceId: string;
  nodeKey?: string | null;
  slaKey: string;
  startedAt: string;
  signedAt?: string | null;
  stoppedAt?: string | null;
  conclusion?: "ON_TIME" | "OVERDUE" | "NONE" | null;
  escalatedAt?: string | null;
  ttoType: "DURATION" | "AT";
  ttoValue: string;
  remindCount?: number;
  lastRemindAt?: string | null;
  status: TaskClockStatus;
}

// ---------- 域路径面（openapi-fetch Client<Paths> 同构——逐 path 镜像 gen/sla.d.ts） ----------
export interface SlaPaths {
  "/sla-policies": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path?: never; cookie?: never };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": SlaPolicy[] } };
      };
    };
    post: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path?: never;
        cookie?: never;
      };
      requestBody: { content: { "application/json": SlaPolicyUpsert } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": SlaPolicy };
        };
      };
    };
  };
  "/sla-policies/{slaKey}": {
    parameters: { query?: never; header?: never; path: { slaKey: string }; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { slaKey: string }; cookie?: never };
      requestBody?: never;
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": SlaPolicy } };
      };
    };
    put: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { slaKey: string };
        cookie?: never;
      };
      requestBody: { content: { "application/json": SlaPolicyUpsert } };
      responses: {
        200: { headers: { [name: string]: unknown }; content: { "application/json": SlaPolicy } };
      };
    };
    delete: {
      parameters: {
        query: { version: number };
        header?: { "Idempotency-Key"?: string };
        path: { slaKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": Record<string, unknown> };
        };
      };
    };
  };
  "/escalation-policies": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path?: never; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": EscalationPolicy[] };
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
      requestBody: { content: { "application/json": EscalationPolicyUpsert } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": EscalationPolicy };
        };
      };
    };
  };
  "/escalation-policies/{escalationKey}": {
    parameters: {
      query?: never;
      header?: never;
      path: { escalationKey: string };
      cookie?: never;
    };
    get: {
      parameters: {
        query?: never;
        header?: never;
        path: { escalationKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": EscalationPolicy };
        };
      };
    };
    put: {
      parameters: {
        query?: never;
        header?: { "Idempotency-Key"?: string };
        path: { escalationKey: string };
        cookie?: never;
      };
      requestBody: { content: { "application/json": EscalationPolicyUpsert } };
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": EscalationPolicy };
        };
      };
    };
    delete: {
      parameters: {
        query: { version: number };
        header?: { "Idempotency-Key"?: string };
        path: { escalationKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": Record<string, unknown> };
        };
      };
    };
  };
  "/escalation-executions": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: {
          businessKey?: string;
          escalationKey?: string;
          page?: number;
          size?: number;
        };
        header?: never;
        path?: never;
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": EscalationExecutionPage };
        };
      };
    };
  };
  "/documents/{businessKey}/deadline": {
    parameters: { query?: never; header?: never; path: { businessKey: string }; cookie?: never };
    get: {
      parameters: {
        query?: never;
        header?: never;
        path: { businessKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": DocumentDeadline };
        };
      };
    };
  };
  "/documents/{businessKey}/task-deadlines": {
    parameters: { query?: never; header?: never; path: { businessKey: string }; cookie?: never };
    get: {
      parameters: {
        query?: never;
        header?: never;
        path: { businessKey: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": TaskDeadlineRecord[] };
        };
      };
    };
  };
}
