// 人员组织域线格式类型（管理面 /admin/org 页族消费面）。
// 类型权威 = packages/api-client/src/gen/workforce.d.ts（openapi/workforce.yaml W0 携带面生成物）；
// 本文件按 gen 产物逐形镜像 —— 原因：@kortex/api-client 包 index 目前只导出 design/dispatch 两域
// 类型面（exports 也未开放子路径，tsc bundler 解析实证不可达），而本批禁改 packages 其他包。
// 挂账：api-client index 增补 `workforcePaths / workforceComponents` 导出面后（照 dispatchComponents
// 先例），本文件整体收敛为投影别名；字段名/可空性与 gen/workforce.d.ts 不一致即视为缺陷。

// ---------- 枚举（域 §2.3.1：值域权威 = kortex-workforce domain/table 就近 enum） ----------
export type OrgType = "GROUP" | "COMPANY" | "DEPT" | "CREW" | "POSITION";
export type OrgStatus = "ENABLED" | "DISABLED";
export type PersonStatus = "ACTIVE" | "LEAVE" | "RESIGNED";
export type PersonOrgRelType = "PRIMARY" | "CONCURRENT";

// ---------- 组织 ----------
export interface OrgUnit {
  id: number;
  orgKey: string;
  name: string;
  orgType: OrgType;
  parentId?: number | null;
  /** 物化路径 /org_key1/…/org_keyN/（行政树口径，班组树层级不入 path） */
  path: string;
  crewTreeKey?: string | null;
  crewParentId?: number | null;
  sortOrder: number;
  status: OrgStatus;
  dispatchCenterActor?: string | null;
  departureHandoverPolicy: string;
  leaderId?: number | null;
  leaderName?: string | null;
  crewGroupRosterEnabled: boolean;
  /** 乐观锁当前值（请求侧回传字段名 version） */
  versionNo: number;
}

export interface OrgUnitUpsert {
  orgKey: string;
  name: string;
  orgType: OrgType;
  parentId?: number | null;
  crewTreeKey?: string | null;
  crewParentId?: number | null;
  sortOrder: number;
  dispatchCenterActor?: string | null;
  departureHandoverPolicy: string;
  leaderId?: number | null;
  crewGroupRosterEnabled: boolean;
  /** 编辑必带（漏传按 0 处理 → 409 冲突） */
  version?: number | null;
}

export interface OrgMoveRequest {
  version: number;
  /** 空 = 移至根层 */
  targetParentId?: number | null;
}

export interface OrgStatusChangeRequest {
  status: OrgStatus;
  version: number;
}

/** 停用/删除前置检查清单（离职者不入清单、停用子组织不入启用清单） */
export interface OrgBlockingItems {
  persons: { personId: number; username: string; name: string; status: string }[];
  enabledSubOrgs: { orgId: number; orgKey: string; name: string; orgType: string }[];
}

// ---------- 班组树（D17） ----------
export interface CrewTree {
  id: number;
  treeKey: string;
  name: string;
  description?: string | null;
  status: OrgStatus;
  versionNo: number;
}

export interface CrewTreeCreate {
  /** kebab-case ^[a-z0-9]+(-[a-z0-9]+)*$，创建后不可改 */
  treeKey: string;
  name: string;
  description?: string | null;
}

export interface CrewTreeUpdate {
  name: string;
  description?: string | null;
  version: number;
}

export interface CrewTreeWithCount {
  tree: CrewTree;
  crewCount: number;
}

/** 树内班组视图（orgId 承载主键；行政公司配置字段不出现在班组树视角） */
export interface CrewOrgUnit {
  orgId: number;
  orgKey: string;
  name: string;
  orgType: OrgType;
  parentId?: number | null;
  path: string;
  status: OrgStatus;
  leaderId?: number | null;
  leaderName?: string | null;
  crewTreeKey?: string | null;
  crewParentId?: number | null;
  sortOrder: number;
  versionNo: number;
}

// ---------- 人员 ----------
export interface Person {
  id: number;
  username: string;
  employeeNo?: string | null;
  name: string;
  status: PersonStatus;
  superiorId?: number | null;
  homeRegionKey?: string | null;
  serviceRegionKeys: string[];
  mobile?: string | null;
  email?: string | null;
  extJson?: string | null;
  versionNo: number;
}

export interface PersonUpsert {
  username: string;
  employeeNo?: string | null;
  name: string;
  superiorId?: number | null;
  homeRegionKey?: string | null;
  serviceRegionKeys?: string[];
  mobile?: string | null;
  email?: string | null;
  extJson?: string | null;
  /** 编辑必带（漏传按 0 处理 → 409 冲突） */
  version?: number | null;
}

export interface PersonOrgRelation {
  id: number;
  personId: number;
  orgId: number;
  relType: PersonOrgRelType;
}

export interface PersonSkill {
  skillKey: string;
  /** 1–5（越界 42201） */
  level: number;
}

/** 人员详情聚合（组织关系/组织/角色/技能/代理五面） */
export interface PersonDetail {
  person: Person;
  orgRelations: PersonOrgRelation[];
  orgs: OrgUnit[];
  roleIds: number[];
  skills: PersonSkill[];
  proxies: ProxyConfig[];
}

export interface PersonStatusChangeRequest {
  status: PersonStatus;
  version: number;
}

export interface PersonPage {
  items: Person[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
}

/** 人员画像（组织/角色/技能/区域一次聚合；onDuty/workload 供给缺位期 null/缺省） */
export interface PersonProfile {
  personId: number;
  username: string;
  name: string;
  status: PersonStatus;
  employeeNo?: string | null;
  primaryOrgId?: number | null;
  concurrentOrgIds: number[];
  roleIds: number[];
  roleKeys: string[];
  /** 角色名列表（与 roleKeys 同序对齐；键未注册/已删除 → 以键本身占位回退） */
  roleNames: string[];
  skills: PersonSkill[];
  homeRegionKey?: string | null;
  serviceRegionKeys: string[];
  /** 携带 moment 时返回；排班视图缺位期 null（RosterViewStub） */
  onDuty?: boolean | null;
  workload?: WorkloadSnapshot;
}

export interface PersonProfileList {
  profiles: PersonProfile[];
}

// ---------- 代理 ----------
export interface ProxyConfig {
  id: number;
  personId: number;
  proxyPersonId: number;
  startAt: string;
  endAt?: string | null;
  reason?: string | null;
}

export interface ProxyUpsert {
  proxyPersonId: number;
  startAt: string;
  endAt?: string | null;
  reason?: string | null;
}

// ---------- 角色 ----------
export interface Role {
  id: number;
  roleKey: string;
  name: string;
  description?: string | null;
  status: OrgStatus;
}

export interface RoleUpsert {
  /** 创建后不可改 */
  roleKey: string;
  name: string;
  description?: string | null;
  /** create 忽略；update 有值则变更（停用⇄启用可逆） */
  status?: OrgStatus;
}

export interface RolePage {
  items: Role[];
  page: number;
  size: number;
  total: number;
  totalPages: number;
}

// ---------- 负载快照 ----------
export interface WorkloadSnapshot {
  personId: number;
  inFlightCount: number;
  signedCount: number;
  candidateCount: number;
  delegatedCount: number;
  subtaskCount: number;
  lastUpdated: string;
}

export interface WorkloadList {
  workloads: WorkloadSnapshot[];
}

/** 组织关系整体替换（调动语义；≥1 主属/唯一主属/主属非班组 42201；PG 部分唯一索引兜底并发双主属） */
export interface ReplaceOrgRelationsRequest {
  relations: {
    orgId: number;
    relType: PersonOrgRelType;
  }[];
}

/** 角色分配整体替换（批量勾选；存在性校验 42201；同步永不覆盖） */
export interface ReplaceRolesRequest {
  roleIds: number[];
}

// ---------- 错误信封（FieldIssue 字段级明细——errFields 消费面） ----------
export interface FieldIssue {
  field: string;
  message: string;
}

// ---------------------------------------------------------------------------
// 域 paths 面（openapi-fetch Client<Paths> 同构形——仅登记本页族消费端点；
// 形态照 gen/workforce.d.ts 生成物：path 级参数由生成器复制进每个 operation 的 parameters，
// openapi-fetch 只读 operation 自身 parameters——手镜必须逐 op 内联，端点契约语义见
// openapi/workforce.yaml）
// ---------------------------------------------------------------------------

/** openapi-fetch 操作形（本文件局部简写——只承载 2xx 数据面，错误信封走 ApiError 中间件） */
interface Json<T> {
  responses: {
    200: { headers: Record<string, unknown>; content: { "application/json": T } };
  };
}

interface NoContent {
  responses: {
    200: { headers: Record<string, unknown>; content?: never };
  };
}

/** 幂等头（契约 common.yaml IdempotencyKey——创建类写操作） */
interface IdemHeader {
  header?: { "Idempotency-Key"?: string };
}

/** 路径参数 op 形（id: number） */
interface IdParams {
  parameters: { query?: never; header?: never; path: { id: number }; cookie?: never };
}

/** 路径参数 op 形（treeKey: string） */
interface TreeKeyParams {
  parameters: { query?: never; header?: never; path: { treeKey: string }; cookie?: never };
}

export interface WorkforcePaths {
  "/org-units/tree": {
    get: {
      parameters: {
        query?: { parentId?: number; type?: OrgType; keyword?: string };
        header?: never;
        path?: never;
        cookie?: never;
      };
    } & Json<OrgUnit[]>;
  };
  "/org-units": {
    post: {
      parameters: { query?: never } & IdemHeader & { path?: never; cookie?: never };
      requestBody: { content: { "application/json": OrgUnitUpsert } };
    } & Json<OrgUnit>;
  };
  "/org-units/{id}": {
    get: IdParams & Json<OrgUnit>;
    put: IdParams &
      IdemHeader & {
        requestBody: { content: { "application/json": OrgUnitUpsert } };
      } & Json<OrgUnit>;
    delete: IdParams & NoContent;
  };
  "/org-units/{id}/move": {
    post: IdParams & {
      requestBody: { content: { "application/json": OrgMoveRequest } };
    } & Json<OrgUnit>;
  };
  "/org-units/{id}/disable": {
    post: IdParams & {
      requestBody: { content: { "application/json": OrgStatusChangeRequest } };
    } & Json<OrgUnit>;
  };
  "/org-units/{id}/enable": {
    post: IdParams & {
      requestBody: { content: { "application/json": OrgStatusChangeRequest } };
    } & Json<OrgUnit>;
  };
  "/org-units/{id}/blocking-items": {
    get: IdParams & Json<OrgBlockingItems>;
  };
  "/crew-trees": {
    get: {
      parameters: { query?: never; header?: never; path?: never; cookie?: never };
    } & Json<CrewTreeWithCount[]>;
    post: {
      parameters: { query?: never } & IdemHeader & { path?: never; cookie?: never };
      requestBody: { content: { "application/json": CrewTreeCreate } };
    } & Json<CrewTree>;
  };
  "/crew-trees/{treeKey}": {
    get: TreeKeyParams & Json<CrewTree>;
    put: TreeKeyParams & {
      requestBody: { content: { "application/json": CrewTreeUpdate } };
    } & Json<CrewTree>;
    delete: TreeKeyParams & NoContent;
  };
  "/crew-trees/{treeKey}/status": {
    put: TreeKeyParams & {
      requestBody: { content: { "application/json": OrgStatusChangeRequest } };
    } & Json<CrewTree>;
  };
  "/crew-trees/{treeKey}/org-units": {
    get: {
      parameters: {
        query?: { includeDisabled?: boolean };
        header?: never;
        path: { treeKey: string };
        cookie?: never;
      };
    } & Json<CrewOrgUnit[]>;
  };
  "/persons": {
    get: {
      parameters: {
        query?: {
          page?: number;
          size?: number;
          /** field,asc;field,desc（白名单 name/status/employeeNo/createTime） */
          sort?: string;
          /** field:eq|contains:v;…（白名单 name/status/employeeNo/username/orgId） */
          filter?: string;
        };
        header?: never;
        path?: never;
        cookie?: never;
      };
    } & Json<PersonPage>;
    post: {
      parameters: { query?: never } & IdemHeader & { path?: never; cookie?: never };
      requestBody: { content: { "application/json": PersonUpsert } };
    } & Json<Person>;
  };
  "/persons/{id}": {
    get: IdParams & Json<PersonDetail>;
    put: IdParams & {
      requestBody: { content: { "application/json": PersonUpsert } };
    } & Json<Person>;
  };
  "/persons/{id}/status": {
    post: IdParams & {
      requestBody: { content: { "application/json": PersonStatusChangeRequest } };
    } & Json<Person>;
  };
  "/persons/{id}/org-relations": {
    put: IdParams & {
      requestBody: { content: { "application/json": ReplaceOrgRelationsRequest } };
    } & NoContent;
  };
  "/persons/{id}/roles": {
    put: IdParams & {
      requestBody: { content: { "application/json": ReplaceRolesRequest } };
    } & NoContent;
  };
  "/person-profiles": {
    get: {
      parameters: {
        query: { personIds: number[]; moment?: string };
        header?: never;
        path?: never;
        cookie?: never;
      };
    } & Json<PersonProfileList>;
  };
  "/roles": {
    get: {
      parameters: {
        query?: { page?: number; size?: number; sort?: string; filter?: string };
        header?: never;
        path?: never;
        cookie?: never;
      };
    } & Json<RolePage>;
    post: {
      parameters: { query?: never } & IdemHeader & { path?: never; cookie?: never };
      requestBody: { content: { "application/json": RoleUpsert } };
    } & Json<Role>;
  };
  "/roles/{id}": {
    get: IdParams & Json<Role>;
    put: IdParams & {
      requestBody: { content: { "application/json": RoleUpsert } };
    } & Json<Role>;
  };
  "/proxy-configs": {
    get: {
      parameters: {
        query: { personId: number };
        header?: never;
        path?: never;
        cookie?: never;
      };
    } & Json<ProxyConfig[]>;
    post: {
      parameters: {
        query: { personId: number };
      } & IdemHeader & { path?: never; cookie?: never };
      requestBody: { content: { "application/json": ProxyUpsert } };
    } & Json<ProxyConfig>;
  };
  "/proxy-configs/{id}": {
    put: IdParams & {
      requestBody: { content: { "application/json": ProxyUpsert } };
    } & Json<ProxyConfig>;
  };
  "/workloads": {
    get: {
      parameters: {
        query: { personIds: number[] };
        header?: never;
        path?: never;
        cookie?: never;
      };
    } & Json<WorkloadList>;
  };
}
