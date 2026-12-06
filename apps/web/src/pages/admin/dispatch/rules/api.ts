// 分派规则页族 API 层（照 pages/admin/dispatch/dispatchers/api.ts 口径：Query 键族 + mutation
// 定向 invalidate；写操作携幂等键，错误经信封中间件抛 ApiError）。
// Query 键族 ["dispatch-rules", …]（dispatch 页族既有键 grep 核对：仅 ["dispatch-dispatchers"] 占用）。
import {
  ApiError,
  createKortexClient,
  type dispatchComponents,
  type dispatchPaths,
} from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";

/** 契约 wire 类型直采（零本地副本——gen/dispatch.d.ts 单一来源） */
export type DispatchRule = dispatchComponents["schemas"]["DispatchRule"];
export type DispatchRulePage = dispatchComponents["schemas"]["DispatchRulePage"];
export type DispatchRuleStatus = dispatchComponents["schemas"]["DispatchRuleStatus"];
export type DispatchRuleUpsert = dispatchComponents["schemas"]["DispatchRuleUpsert"];
export type DispatchRuleMutationResult =
  dispatchComponents["schemas"]["DispatchRuleMutationResult"];
export type DispatcherCatalogItem = dispatchComponents["schemas"]["DispatcherCatalogItem"];
export type RegionList = dispatchComponents["schemas"]["RegionList"];

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容）
const client = createKortexClient<dispatchPaths>("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

/** 错误 → 文案（code 附加为 `消息（409xx）`——errText 同口径） */
export function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}

export interface RuleFilters {
  keyword: string;
  status: "" | DispatchRuleStatus;
}

/** 规则分页（keyword 按 rule_key 模糊；status 过滤——契约 Page/SizeParam 服务端分页） */
export function useDispatchRulesPage(
  filters: RuleFilters,
  page: number,
  pageSize: number,
  showE2E: boolean,
) {
  return useQuery({
    queryKey: ["dispatch-rules", "list", filters, page, pageSize, showE2E] as const,
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<DispatchRulePage> => {
      const { data } = await client.GET("/dispatch-rules", {
        params: {
          query: {
            page,
            size: pageSize,
            ...(filters.keyword.trim() === "" ? {} : { keyword: filters.keyword.trim() }),
            ...(filters.status === "" ? {} : { status: filters.status }),
          },
        },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 1 };
    },
  });
}

/** 规则详情（404 同形信封——retry: false 防 404 重试抖动） */
export function useDispatchRule(id: number | null) {
  return useQuery({
    queryKey: ["dispatch-rules", "detail", id ?? 0] as const,
    enabled: id !== null && Number.isFinite(id),
    retry: false,
    queryFn: async (): Promise<DispatchRule> => {
      const { data } = await client.GET("/dispatch-rules/{id}", {
        params: { path: { id: id! } },
      });
      return data!;
    },
  });
}

/** 规则版本历史（决策追溯——version 降序） */
export function useDispatchRuleVersions(id: number | null) {
  return useQuery({
    queryKey: ["dispatch-rules", "versions", id ?? 0] as const,
    enabled: id !== null && Number.isFinite(id),
    queryFn: async (): Promise<DispatchRule[]> => {
      const { data } = await client.GET("/dispatch-rules/{id}/versions", {
        params: { path: { id: id! } },
      });
      return data ?? [];
    },
  });
}

/** 分派器目录（新建弹框首步分派器下拉——零硬编码，目录页同源） */
export function useDispatchersForPick(enabled: boolean) {
  return useQuery({
    queryKey: ["dispatch-rules", "dispatcher-pick"] as const,
    enabled,
    queryFn: async (): Promise<DispatcherCatalogItem[]> => {
      const { data } = await client.GET("/dispatch-dispatchers");
      return data ?? [];
    },
  });
}

/** 区域列表全集（geoListKeys 选项源——列表数小，契约全量返回） */
export function useRegionListsForPick(enabled: boolean) {
  return useQuery({
    queryKey: ["dispatch-rules", "region-list-pick"] as const,
    enabled,
    queryFn: async (): Promise<RegionList[]> => {
      const { data } = await client.GET("/region-lists");
      return data ?? [];
    },
  });
}

export function useDispatchRuleMutations() {
  const queryClient = useQueryClient();
  const invalidateList = () => {
    void queryClient.invalidateQueries({ queryKey: ["dispatch-rules", "list"] });
    void queryClient.invalidateQueries({ queryKey: ["dispatch-dispatchers"] });
  };
  const invalidateRule = (id: number) => {
    void queryClient.invalidateQueries({ queryKey: ["dispatch-rules", "detail", id] });
    void queryClient.invalidateQueries({ queryKey: ["dispatch-rules", "versions", id] });
    invalidateList();
  };
  /** 新建草稿（零前置创建；同 rule_key 至多一个活动草稿 40934） */
  const create = useMutation({
    mutationFn: async (body: DispatchRuleUpsert) => {
      const { data } = await client.POST("/dispatch-rules", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateList,
  });
  /** 草稿更新（已发布不可修改 40935；versionNo 乐观锁 40902——保存前客户端预检镜像 42255/42254） */
  const update = useMutation({
    mutationFn: async (args: { id: number; body: DispatchRuleUpsert }) => {
      const { data } = await client.PUT("/dispatch-rules/{id}", {
        params: { path: { id: args.id }, header: { "Idempotency-Key": idemKey() } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: (rule) => invalidateRule(rule.id),
  });
  /** 发布（草稿 → 已发布锁版；前置校验 422xx 逐项提示 / 40435 解析器未注册或停用） */
  const publish = useMutation({
    mutationFn: async (id: number) => {
      const { data } = await client.POST("/dispatch-rules/{id}/publish", {
        params: { path: { id }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: (rule) => invalidateRule(rule.id),
  });
  /** 停用（可逆；返回影响提示） */
  const disable = useMutation({
    mutationFn: async (id: number) => {
      const { data } = await client.POST("/dispatch-rules/{id}/disable", {
        params: { path: { id } },
      });
      return data!;
    },
    onSuccess: (result) => invalidateRule(result.rule.id),
  });
  /** 恢复启用 */
  const enable = useMutation({
    mutationFn: async (id: number) => {
      const { data } = await client.POST("/dispatch-rules/{id}/enable", {
        params: { path: { id } },
      });
      return data!;
    },
    onSuccess: (rule) => invalidateRule(rule.id),
  });
  /** 复制（新 rule_key、初始版本 1、草稿——F-M06-02） */
  const copy = useMutation({
    mutationFn: async (args: { id: number; newRuleKey: string }) => {
      const { data } = await client.POST("/dispatch-rules/{id}/copy", {
        params: { path: { id: args.id }, header: { "Idempotency-Key": idemKey() } },
        body: { newRuleKey: args.newRuleKey },
      });
      return data!;
    },
    onSuccess: invalidateList,
  });
  /** 删除草稿（仅草稿可删——已发布 40935 / 被绑定引用 40936） */
  const remove = useMutation({
    mutationFn: async (id: number) => {
      await client.DELETE("/dispatch-rules/{id}", { params: { path: { id } } });
      return true;
    },
    onSuccess: () => invalidateList(),
  });
  return { create, update, publish, disable, enable, copy, remove };
}
