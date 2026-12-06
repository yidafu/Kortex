import { ApiError, createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type {
  CrewOrgUnit,
  CrewTree,
  CrewTreeCreate,
  CrewTreeUpdate,
  CrewTreeWithCount,
  OrgBlockingItems,
  OrgMoveRequest,
  OrgStatusChangeRequest,
  OrgType,
  OrgUnit,
  OrgUnitUpsert,
  Person,
  PersonDetail,
  PersonPage,
  PersonProfile,
  PersonStatusChangeRequest,
  PersonUpsert,
  ProxyConfig,
  ReplaceOrgRelationsRequest,
  ReplaceRolesRequest,
  ProxyUpsert,
  RolePage,
  RoleUpsert,
  WorkforcePaths,
  WorkloadSnapshot,
} from "./api-types";

// 人员组织域管理面 API 层（/admin/org 页族——后端 kortex-workforce W0–W3 已就绪，纯前端消费）。
// Query 键族前缀 ["workforce", …]（apps/web 既有键族无碰撞——2026-11-17 grep 核对）；
// 分页走契约 Page/SizeParam 服务端分页（照 pages/admin/meta 口径）；幂等头随创建类写操作携带。
// 错误码语义：40910 停用阻断（blocking-items 预览同源）/ 42210 移动守卫 / 40911 班组树删除阻断 /
// 42201 校验失败（data 承载字段级明细）/ 40902 乐观锁冲突 / 40901 状态机拒绝。

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容）。
// paths 面 = 本目录 api-types 手镜 gen/workforce.d.ts（api-client index 未导出 workforce 域——文件头注记）。
const client = createKortexClient<WorkforcePaths>("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

/** 错误 → 文案（code 附加为 `消息（409xx）`，照 admin/meta api errText 口径） */
export function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}

// ---------------------------------------------------------------------------
// 组织（W1）
// ---------------------------------------------------------------------------

/** 组织树层取数（parentId 懒加载——根层传 null；带过滤走全库检索含停用，本页不带过滤。
 * enabled = 层可见性（树节点折叠态不取数） */
export function useOrgLayer(parentId: number | null, enabled = true) {
  return useQuery({
    queryKey: ["workforce", "org-tree", parentId],
    enabled,
    queryFn: async (): Promise<OrgUnit[]> => {
      const { data } = await client.GET("/org-units/tree", {
        params: { query: parentId === null ? {} : { parentId } },
      });
      return data ?? [];
    },
  });
}

/** 组织单元详情（右侧操作区数据源） */
export function useOrgUnit(id: number | null) {
  return useQuery({
    queryKey: ["workforce", "org-unit", id],
    enabled: id !== null,
    queryFn: async (): Promise<OrgUnit | null> => {
      const { data } = await client.GET("/org-units/{id}", { params: { path: { id: id! } } });
      return data ?? null;
    },
  });
}

/** 停用/删除前置检查清单预览（40910 数据面——阻断详情呈现用） */
export function useOrgBlockingItems(id: number | null) {
  return useQuery({
    queryKey: ["workforce", "org-blocking-items", id],
    enabled: id !== null,
    queryFn: async (): Promise<OrgBlockingItems | null> => {
      const { data } = await client.GET("/org-units/{id}/blocking-items", {
        params: { path: { id: id! } },
      });
      return data ?? null;
    },
  });
}

export function useOrgMutations() {
  const qc = useQueryClient();
  /** 树/详情/阻断清单同族翻新——移动后 path 变化波及全部已加载层 */
  const invalidateOrg = () => {
    void qc.invalidateQueries({ queryKey: ["workforce", "org-tree"] });
    void qc.invalidateQueries({ queryKey: ["workforce", "org-unit"] });
    void qc.invalidateQueries({ queryKey: ["workforce", "org-blocking-items"] });
  };
  const create = useMutation({
    mutationFn: async (args: { body: OrgUnitUpsert }) => {
      const { data } = await client.POST("/org-units", {
        body: args.body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateOrg,
  });
  const update = useMutation({
    mutationFn: async (args: { id: number; body: OrgUnitUpsert }) => {
      const { data } = await client.PUT("/org-units/{id}", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateOrg,
  });
  /** 移动子树（禁移入自身/自身子孙 42210——前端弹框先预检，后端兜底同语义） */
  const move = useMutation({
    mutationFn: async (args: { id: number; body: OrgMoveRequest }) => {
      const { data } = await client.POST("/org-units/{id}/move", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateOrg,
  });
  /** 停用（在册人员或启用中子组织非零 → 40910 + 清单） */
  const disable = useMutation({
    mutationFn: async (args: { id: number; body: OrgStatusChangeRequest }) => {
      const { data } = await client.POST("/org-units/{id}/disable", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateOrg,
  });
  const enable = useMutation({
    mutationFn: async (args: { id: number; body: OrgStatusChangeRequest }) => {
      const { data } = await client.POST("/org-units/{id}/enable", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateOrg,
  });
  /** 硬删除（存在子组织/挂靠人员 → 42201 字段级阻断） */
  const remove = useMutation({
    mutationFn: async (args: { id: number }) => {
      await client.DELETE("/org-units/{id}", { params: { path: { id: args.id } } });
      return true;
    },
    onSuccess: invalidateOrg,
  });
  return { create, update, move, disable, enable, remove };
}

// ---------------------------------------------------------------------------
// 班组树（W1，D17）
// ---------------------------------------------------------------------------

export function useCrewTrees() {
  return useQuery({
    queryKey: ["workforce", "crew-trees"],
    queryFn: async (): Promise<CrewTreeWithCount[]> => {
      const { data } = await client.GET("/crew-trees");
      return data ?? [];
    },
  });
}

/** 班组树单条（详情页数据源——40410 CREW_TREE_NOT_FOUND） */
export function useCrewTree(treeKey: string | null) {
  return useQuery({
    queryKey: ["workforce", "crew-tree", treeKey],
    enabled: treeKey !== null,
    queryFn: async (): Promise<CrewTree | null> => {
      const { data } = await client.GET("/crew-trees/{treeKey}", {
        params: { path: { treeKey: treeKey! } },
      });
      return data ?? null;
    },
  });
}

export function useCrewTreeOrgUnits(treeKey: string | null) {
  return useQuery({
    queryKey: ["workforce", "crew-tree-org-units", treeKey],
    enabled: treeKey !== null,
    queryFn: async (): Promise<CrewOrgUnit[]> => {
      const { data } = await client.GET("/crew-trees/{treeKey}/org-units", {
        params: { path: { treeKey: treeKey! }, query: { includeDisabled: true } },
      });
      return data ?? [];
    },
  });
}

export function useCrewTreeMutations() {
  const qc = useQueryClient();
  const invalidateTrees = () => {
    void qc.invalidateQueries({ queryKey: ["workforce", "crew-trees"] });
    void qc.invalidateQueries({ queryKey: ["workforce", "crew-tree-org-units"] });
  };
  const create = useMutation({
    mutationFn: async (body: CrewTreeCreate) => {
      const { data } = await client.POST("/crew-trees", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateTrees,
  });
  const update = useMutation({
    mutationFn: async (args: { treeKey: string; body: CrewTreeUpdate }) => {
      const { data } = await client.PUT("/crew-trees/{treeKey}", {
        params: { path: { treeKey: args.treeKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateTrees,
  });
  /** 删除（树内有班组 → 40911 + 班组键清单 take(10)） */
  const remove = useMutation({
    mutationFn: async (treeKey: string) => {
      await client.DELETE("/crew-trees/{treeKey}", { params: { path: { treeKey } } });
      return true;
    },
    onSuccess: invalidateTrees,
  });
  /** 停用/启用（停用 = 整树退出分派候选，班组行状态不变，可逆） */
  const changeStatus = useMutation({
    mutationFn: async (args: { treeKey: string; body: OrgStatusChangeRequest }) => {
      const { data } = await client.PUT("/crew-trees/{treeKey}/status", {
        params: { path: { treeKey: args.treeKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateTrees,
  });
  return { create, update, remove, changeStatus };
}

// ---------------------------------------------------------------------------
// 人员（W2）
// ---------------------------------------------------------------------------

/** 人员过滤（列表页 DSL 形——filter 白名单 name/status/employeeNo/username/orgId；
 * orgId 仅 eq 主属∪兼职命中——契约 listPersons 注记） */
export interface PersonFilters {
  status: "" | Person["status"];
  keyword: string;
  /** 组织深链（组织架构页「查看在册人员」）——orgId:eq:{id} */
  orgId?: string;
}

export const EMPTY_PERSON_FILTERS: PersonFilters = { status: "", keyword: "" };

/** filter DSL 组装（status:eq:X；keyword → name:contains:kw——keyword 单字段口径，hint 注明） */
export function personFilterOf(filters: PersonFilters): string | undefined {
  const parts: string[] = [];
  if (filters.status !== "") parts.push(`status:eq:${filters.status}`);
  const keyword = filters.keyword.trim();
  if (keyword !== "") parts.push(`name:contains:${keyword}`);
  // orgId 容错 String()（硬加载深链无 validateSearch 装配下可能解析为 number——测试桩形态）
  const orgId =
    filters.orgId === undefined || filters.orgId === null ? "" : String(filters.orgId).trim();
  if (orgId !== "") parts.push(`orgId:eq:${orgId}`);
  return parts.length > 0 ? parts.join(";") : undefined;
}

export function usePersonsPage(args: { page: number; pageSize: number; filters: PersonFilters }) {
  const { page, pageSize, filters } = args;
  return useQuery({
    queryKey: [
      "workforce",
      "persons",
      "page",
      page,
      pageSize,
      filters.status,
      filters.keyword,
      filters.orgId ?? "",
    ],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<PersonPage> => {
      const { data } = await client.GET("/persons", {
        params: { query: { page, size: pageSize, filter: personFilterOf(filters) } },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

/** 人员详情聚合（五面：person/orgRelations+orgs/roleIds/skills/proxies） */
export function usePersonDetail(id: number | null) {
  return useQuery({
    queryKey: ["workforce", "person", id],
    enabled: id !== null,
    queryFn: async (): Promise<PersonDetail | null> => {
      const { data } = await client.GET("/persons/{id}", { params: { path: { id: id! } } });
      return data ?? null;
    },
  });
}

/** 人员画像（roleNames 面——moment 携带时附 onDuty；RosterView 缺位期 null） */
export function usePersonProfile(id: number | null) {
  return useQuery({
    queryKey: ["workforce", "person-profile", id],
    enabled: id !== null,
    queryFn: async (): Promise<PersonProfile | null> => {
      const { data } = await client.GET("/person-profiles", {
        params: { query: { personIds: [id!], moment: new Date().toISOString() } },
      });
      return data?.profiles[0] ?? null;
    },
  });
}

/** 负载快照（无快照者不出现——不落假 0） */
export function useWorkloads(personIds: number[], enabled = true) {
  return useQuery({
    queryKey: ["workforce", "workloads", personIds],
    enabled: enabled && personIds.length > 0,
    queryFn: async (): Promise<WorkloadSnapshot[]> => {
      const { data } = await client.GET("/workloads", {
        params: { query: { personIds } },
      });
      return data?.workloads ?? [];
    },
  });
}

export function usePersonMutations() {
  const qc = useQueryClient();
  const invalidatePersons = () => {
    void qc.invalidateQueries({ queryKey: ["workforce", "persons"] });
    void qc.invalidateQueries({ queryKey: ["workforce", "person"] });
    void qc.invalidateQueries({ queryKey: ["workforce", "person-profile"] });
  };
  /** 新增人员（恒 ACTIVE；username/工号唯一 42201） */
  const create = useMutation({
    mutationFn: async (body: PersonUpsert) => {
      const { data } = await client.POST("/persons", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidatePersons,
  });
  /** 编辑人员（username 不可改；version 乐观锁） */
  const update = useMutation({
    mutationFn: async (args: { id: number; body: PersonUpsert }) => {
      const { data } = await client.PUT("/persons/{id}", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidatePersons,
  });
  /** 状态变迁（同态/RESIGNED 源 40901；离职不可逆——二次确认在前端） */
  const changeStatus = useMutation({
    mutationFn: async (args: { id: number; body: PersonStatusChangeRequest }) => {
      const { data } = await client.POST("/persons/{id}/status", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidatePersons,
  });
  /** 组织关系整体替换（人员新建页一次录入——调动语义；≥1 主属 42201 字段级回显） */
  const replaceOrgRelations = useMutation({
    mutationFn: async (args: { id: number; body: ReplaceOrgRelationsRequest }) => {
      await client.PUT("/persons/{id}/org-relations", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return true;
    },
    onSuccess: invalidatePersons,
  });
  /** 角色分配整体替换（存在性校验 42201） */
  const replaceRoles = useMutation({
    mutationFn: async (args: { id: number; body: ReplaceRolesRequest }) => {
      await client.PUT("/persons/{id}/roles", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return true;
    },
    onSuccess: invalidatePersons,
  });
  return { create, update, changeStatus, replaceOrgRelations, replaceRoles };
}

// ---------------------------------------------------------------------------
// 角色（W3）
// ---------------------------------------------------------------------------

export function useRolesPage(page: number, pageSize: number) {
  return useQuery({
    queryKey: ["workforce", "roles", "page", page, pageSize],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<RolePage> => {
      const { data } = await client.GET("/roles", { params: { query: { page, size: pageSize } } });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

export function useRoleMutations() {
  const qc = useQueryClient();
  const invalidateRoles = () => void qc.invalidateQueries({ queryKey: ["workforce", "roles"] });
  /** 新增（role_key 不可改；重复 42201；create 忽略 status 入参） */
  const create = useMutation({
    mutationFn: async (body: RoleUpsert) => {
      const { data } = await client.POST("/roles", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateRoles,
  });
  /** 编辑（update 有值才变更 status；停用⇄启用可逆） */
  const update = useMutation({
    mutationFn: async (args: { id: number; body: RoleUpsert }) => {
      const { data } = await client.PUT("/roles/{id}", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateRoles,
  });
  return { create, update };
}

// ---------------------------------------------------------------------------
// 代理配置（W3）
// ---------------------------------------------------------------------------

export function useProxyConfigs(personId: number | null) {
  return useQuery({
    queryKey: ["workforce", "proxy-configs", personId],
    enabled: personId !== null,
    queryFn: async (): Promise<ProxyConfig[]> => {
      const { data } = await client.GET("/proxy-configs", {
        params: { query: { personId: personId! } },
      });
      return data ?? [];
    },
  });
}

export function useProxyMutations() {
  const qc = useQueryClient();
  const invalidateProxies = () =>
    void qc.invalidateQueries({ queryKey: ["workforce", "proxy-configs"] });
  /** 新增（区间互斥：重叠/代理人非在职/起止倒序 42201；23P01 排他约束兜底——前端先预检） */
  const create = useMutation({
    mutationFn: async (args: { personId: number; body: ProxyUpsert }) => {
      const { data } = await client.POST("/proxy-configs", {
        params: {
          query: { personId: args.personId },
          header: { "Idempotency-Key": idemKey() },
        },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateProxies,
  });
  /** 编辑（排除自身后重叠校验；23P01 兜底） */
  const update = useMutation({
    mutationFn: async (args: { id: number; body: ProxyUpsert }) => {
      const { data } = await client.PUT("/proxy-configs/{id}", {
        params: { path: { id: args.id } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateProxies,
  });
  return { create, update };
}

/** 代理区间重叠判定（前端预检——与后端 listOverlapping 同式：start < other.end && end > other.start；
 * end null = 长期开放段）。排除 excludeId（编辑场景排除自身）。 */
export function proxyOverlaps(
  existing: ProxyConfig[],
  candidate: { startAt: string; endAt?: string | null },
  excludeId?: number,
): boolean {
  return existing.some((other) => {
    if (excludeId !== undefined && other.id === excludeId) return false;
    const otherEnd = other.endAt ?? "9999-12-31T23:59:59.000Z";
    const candidateEnd = candidate.endAt ?? "9999-12-31T23:59:59.000Z";
    return candidate.startAt < otherEnd && candidateEnd > other.startAt;
  });
}

// ---------------------------------------------------------------------------
// 班组树工具（层级组装——crew_parent_id 树内父子）
// ---------------------------------------------------------------------------

/** 树内班组层级子节点（crewParentId 邻接表——渲染排序按 sortOrder 升序） */
export function crewChildrenOf(all: CrewOrgUnit[], parentId: number | null): CrewOrgUnit[] {
  return all
    .filter((unit) => (unit.crewParentId ?? null) === parentId)
    .sort((a, b) => a.sortOrder - b.sortOrder || a.orgId - b.orgId);
}

/** 组织树层排序（sortOrder 升序 + id 稳定序） */
export function orgLayerSorted(layer: OrgUnit[]): OrgUnit[] {
  return [...layer].sort((a, b) => a.sortOrder - b.sortOrder || a.id - b.id);
}

/** 层级矩阵默认值（域 §2.4.1 WorkforceSupport 内置常量镜像——key = 子类型，value = 允许父类型集） */
export const ALLOWED_PARENTS: Record<OrgType, OrgType[]> = {
  GROUP: ["GROUP"],
  COMPANY: ["GROUP", "COMPANY"],
  DEPT: ["COMPANY", "DEPT"],
  CREW: ["COMPANY", "DEPT"],
  POSITION: ["DEPT", "CREW"],
};

/** 根层允许类型（roots=GROUP,COMPANY） */
export const ROOT_ORG_TYPES: OrgType[] = ["GROUP", "COMPANY"];

/** 给定父类型可挂子类型（矩阵反演；根层 = roots） */
export function allowedChildTypes(parentType: OrgType | null): OrgType[] {
  if (parentType === null) return ROOT_ORG_TYPES;
  return (Object.keys(ALLOWED_PARENTS) as OrgType[]).filter((child) =>
    (ALLOWED_PARENTS[child] ?? []).includes(parentType),
  );
}

/** 班组树头例外放行判据（CREW 无行政父 + crew_tree_key 非空——树头建班组走 crews 页） */
export function isCrewTreeHead(unit: OrgUnit): boolean {
  return unit.orgType === "CREW" && unit.parentId === null && unit.crewTreeKey !== null;
}

export type { CrewTree };
