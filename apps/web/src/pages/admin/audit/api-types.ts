// 审计域线格式类型（操作日志三读面消费——本地窄镜像）。
// 类型权威 = packages/api-client/src/gen/audit.d.ts（openapi/audit.yaml C2 批生成物）；
// 本文件按 gen 产物逐形镜像 —— 原因与挂账口径同 pages/messages/api-types.ts：
// @kortex/api-client 包 index 仅导出 design/dispatch 两域（exports 封闭子路径），
// 本批禁改 api-client。挂账：index 增补 auditPaths/auditComponents 导出后本文件收敛为投影别名。
// 字段名/可空性与 gen/audit.d.ts 不一致即视为缺陷。
// 错误码语义：40101/40102/40103 身份头族 / 40400 越权与不存在同码防枚举 / 42201 校验失败。

// ---------- 枚举 ----------

/** 日志类型四值（§2-1-6：DOCUMENT_OP 承接任务动作去任务化 / FORM_DATA / CONFIG / AUDIT_ACCESS） */
export type AuditLogType = "DOCUMENT_OP" | "FORM_DATA" | "CONFIG" | "AUDIT_ACCESS";

export type OpResult = "SUCCESS" | "FAILURE";

/** 数据视角（F-M09-05：审计员全量 / 参与关系自证——缺省降级 PARTICIPANT） */
export type DataScope = "AUDITOR_FULL" | "PARTICIPANT";

// ---------- 行载体 ----------

/** 操作日志行投影（kx_op_log 只追加；update_* 恒等 create_*；流程五列不携带——§2-8） */
export interface OperationLog {
  id: number;
  traceId?: string | null;
  logType: AuditLogType;
  /** 操作类型字典（按 log_type 分组：WO_CREATE/WO_TRANSITION/FORM_DATA_UPDATE…） */
  opType: string;
  opResult: OpResult;
  errorCode?: string | null;
  errorMessage?: string | null;
  actorKey: string;
  actorName: string;
  actorSource: "USER" | "SYSTEM" | "API";
  sourceSystem?: string | null;
  ip?: string | null;
  userAgent?: string | null;
  durationMs?: number | null;
  businessKey?: string | null;
  bizType?: string | null;
  formKey?: string | null;
  formVersion?: number | null;
  createdAt: string;
}

export interface OperationLogPage {
  items: OperationLog[];
  total: number;
  page?: number;
  size?: number;
  totalPages?: number;
  dataScope?: DataScope;
}

/** 操作语义明细（kx_op_detail；脱敏后落库——before/after 均掩码后值） */
export interface OpDetailRow {
  id?: number;
  fieldPath: string;
  fieldLabel?: string | null;
  valueType: string;
  changeType: "ADD" | "UPDATE" | "REMOVE" | "SWITCH";
  beforeValue?: string | null;
  afterValue?: string | null;
  masked?: boolean;
}

/** 表单数据列级变更（kx_form_data_change；业务动态表视角，主记录切换记 __main_row__） */
export interface FormDataChangeRow {
  id?: number;
  tableName: string;
  rowKey: string;
  parentRowKey?: string | null;
  columnName: string;
  fieldPath?: string | null;
  fieldLabel?: string | null;
  changeType: "ROW_INSERT" | "ROW_DELETE" | "COLUMN_UPDATE" | "MAIN_ROW_SWITCH";
  beforeValue?: string | null;
  afterValue?: string | null;
  masked?: boolean;
}

export interface OperationLogDetail {
  log: OperationLog;
  details: OpDetailRow[];
  dataChanges: FormDataChangeRow[];
}

// ---------- 契约 path 面（gen/audit.d.ts paths 窄镜像——createKortexClient 泛型实参） ----------
// 注：契约三个读端点 header 均 required X-Actor-Id（§2-7 数据面纪律）——该头由 api-client
// 中间件集中注入（setActorIdProvider 单点），镜像面置 header?: never 不携带。

export interface AuditPaths {
  "/audit/op-logs": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: {
          page?: number;
          size?: number;
          keyword?: string;
          businessKey?: string;
          actorId?: string;
          logType?: AuditLogType;
          opType?: string;
          traceId?: string;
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
          content: { "application/json": OperationLogPage };
        };
      };
    };
  };
  "/audit/op-logs/{id}": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": OperationLogDetail };
        };
      };
    };
  };
  "/audit/trace-logs/{traceId}": {
    parameters: { query?: never; header?: never; path?: never; cookie?: never };
    get: {
      parameters: {
        query?: never;
        header?: never;
        path: { traceId: string };
        cookie?: never;
      };
      requestBody?: never;
      responses: {
        200: {
          headers: { [name: string]: unknown };
          content: { "application/json": OperationLog[] };
        };
      };
    };
  };
}
