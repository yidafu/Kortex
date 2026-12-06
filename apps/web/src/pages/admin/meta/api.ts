import { ApiError, createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import type {
  DictItemCreate,
  DictItemMove,
  DictItemUpdate,
  StatusChangeRequest,
  WoTypeCreate,
  WoTypeUpdate,
} from "./api-types";

// 字典与工单类型管理页 API 层（照 pages/design/tables/api.ts 口径：Query 键族 +
// mutation onSuccess 定向 invalidate；幂等头随创建类写操作手动携带）。
// 后端行为权威 = kortex-design dict/wotype 子域（C1 落码，错误码 40437/40438/42230-42236）。

// "/api" = 平台包谓词前缀（vite 代理同源）；fetch 走运行时 globalThis 求值（测试桩兼容，client.ts 注）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

/** 错误 → 文案（code 附加为 `消息（422xx）`，照 use-launch-session errText 口径） */
export function errText(err: unknown): string {
  if (err instanceof ApiError) return `${err.message}（${err.code}）`;
  if (err instanceof Error) return err.message;
  return String(err);
}

// ---------------------------------------------------------------------------
// Query 族
// ---------------------------------------------------------------------------

/** 字典类型清单（管理端单页上限 200——表单域核心设计 §5.2；触顶由调用方显式警示；
 * 详情页归并消费全量档，清单页分页面请用 useDictTypesPage） */
export function useDictTypes() {
  return useQuery({
    queryKey: ["dict-types"],
    queryFn: async () => {
      const { data } = await client.GET("/dict-types", {
        params: { query: { page: 1, size: 200 } },
      });
      return data?.items ?? [];
    },
  });
}

/** 字典类型分页查询（清单页服务端分页——契约 listDictTypes 带 page/size/keyword，
 * Page 载体 total 随响应带出；keyword 服务端检索 dict_key/名称） */
export function useDictTypesPage(page: number, pageSize: number, keyword = "") {
  const kw = keyword.trim();
  return useQuery({
    queryKey: ["dict-types", "page", page, pageSize, kw],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<
      import("@kortex/api-client").components["schemas"]["DictTypePage"]
    > => {
      const { data } = await client.GET("/dict-types", {
        params: { query: { page, size: pageSize, ...(kw === "" ? {} : { keyword: kw }) } },
      });
      return data ?? { items: [], page, size: pageSize, total: 0, totalPages: 0 };
    },
  });
}

/** 字典项清单（平铺全量含停用——树由 parentCode 前端组装；includeDisabled 恒真） */
export function useDictItems(dictKey: string | null) {
  return useQuery({
    queryKey: ["dict-items", dictKey],
    enabled: dictKey !== null,
    queryFn: async () => {
      const { data } = await client.GET("/dict-types/{dictKey}/items", {
        params: { path: { dictKey: dictKey! }, query: { includeDisabled: true } },
      });
      return data ?? [];
    },
  });
}

/** 工单类型树（FULL 全量一次取——树由 parentCode 前端组装；source 筛选客户端过滤） */
export function useWoTypeTree() {
  return useQuery({
    queryKey: ["wo-types"],
    queryFn: async () => {
      const { data } = await client.GET("/wo-types", { params: { query: { mode: "FULL" } } });
      return data ?? [];
    },
  });
}

/** 类型归属表单（R10 单值绑定反查；未绑定 data null——信封中间件解包后即 null） */
export function useWoTypeBoundForm(typeCode: string | null) {
  return useQuery({
    queryKey: ["wo-type-form", typeCode],
    enabled: typeCode !== null,
    queryFn: async () => {
      const { data } = await client.GET("/wo-types/{typeCode}/form", {
        params: { path: { typeCode: typeCode! } },
      });
      return data ?? null;
    },
  });
}

// ---------------------------------------------------------------------------
// Mutation 族（字典类型）
// ---------------------------------------------------------------------------

export function useDictTypeMutations() {
  const qc = useQueryClient();
  const invalidateTypes = () => void qc.invalidateQueries({ queryKey: ["dict-types"] });
  const create = useMutation({
    mutationFn: async (body: {
      dictKey: string;
      name: string;
      description?: string | null;
      structure: "FLAT" | "TREE";
    }) => {
      const { data } = await client.POST("/dict-types", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateTypes,
  });
  const update = useMutation({
    mutationFn: async (args: {
      dictKey: string;
      body: { name?: string | null } & { version: number };
    }) => {
      const { data } = await client.PUT("/dict-types/{dictKey}", {
        params: { path: { dictKey: args.dictKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateTypes,
  });
  /** 停用返回引用清单提示不阻断（DictTypeStatusResult.references） */
  const changeStatus = useMutation({
    mutationFn: async (args: { dictKey: string; body: StatusChangeRequest }) => {
      const { data } = await client.POST("/dict-types/{dictKey}/status", {
        params: { path: { dictKey: args.dictKey } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateTypes,
  });
  return { create, update, changeStatus };
}

// ---------------------------------------------------------------------------
// Mutation 族（字典项）——启停后同 key 族缓存整族翻新，不赌操作项恰为当前选中
// 类型（原仓审计 FE-DESIGN-09 纪律承袭）
// ---------------------------------------------------------------------------

export function useDictItemMutations() {
  const qc = useQueryClient();
  const invalidateItems = () => void qc.invalidateQueries({ queryKey: ["dict-items"] });
  const create = useMutation({
    mutationFn: async (args: { dictKey: string; body: DictItemCreate }) => {
      const { data } = await client.POST("/dict-types/{dictKey}/items", {
        params: { path: { dictKey: args.dictKey }, header: { "Idempotency-Key": idemKey() } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateItems,
  });
  const update = useMutation({
    mutationFn: async (args: { dictKey: string; itemCode: string; body: DictItemUpdate }) => {
      const { data } = await client.PUT("/dict-types/{dictKey}/items/{itemCode}", {
        params: { path: { dictKey: args.dictKey, itemCode: args.itemCode } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateItems,
  });
  const move = useMutation({
    mutationFn: async (args: { dictKey: string; itemCode: string; body: DictItemMove }) => {
      const { data } = await client.POST("/dict-types/{dictKey}/items/{itemCode}/move", {
        params: { path: { dictKey: args.dictKey, itemCode: args.itemCode } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateItems,
  });
  return { create, update, move };
}

// ---------------------------------------------------------------------------
// Mutation 族（工单类型）
// ---------------------------------------------------------------------------

export function useWoTypeMutations() {
  const qc = useQueryClient();
  const invalidateTree = () => void qc.invalidateQueries({ queryKey: ["wo-types"] });
  const create = useMutation({
    mutationFn: async (body: WoTypeCreate) => {
      const { data } = await client.POST("/wo-types", {
        body,
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
    onSuccess: invalidateTree,
  });
  /** 仅 name/sortNo/version——编码与前缀结构性不可变（不在请求体） */
  const update = useMutation({
    mutationFn: async (args: { typeCode: string; body: WoTypeUpdate }) => {
      const { data } = await client.PUT("/wo-types/{typeCode}", {
        params: { path: { typeCode: args.typeCode } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateTree,
  });
  const changeStatus = useMutation({
    mutationFn: async (args: { typeCode: string; body: StatusChangeRequest }) => {
      const { data } = await client.POST("/wo-types/{typeCode}/status", {
        params: { path: { typeCode: args.typeCode } },
        body: args.body,
      });
      return data!;
    },
    onSuccess: invalidateTree,
  });
  return { create, update, changeStatus };
}
