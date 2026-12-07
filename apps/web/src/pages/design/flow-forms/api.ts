// 流程表单工作台 API 层（R15 §12.1 /flow-forms 族 14 端点——契约单源 packages/api-client gen/design.d.ts）。
// Query 键对齐表单设计器核心设计 §2-5 键表口径；mutation 不入表，onSuccess 定向 invalidate。
// "/api" = 平台包谓词前缀（vite 代理同源；tables/api.ts 同款口径）。
import { ApiError, createKortexClient } from "@kortex/api-client";
import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";

// fetch 走运行时 globalThis 求值（测试桩兼容，client.ts 注）
const client = createKortexClient("/api");

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

type Schemas = import("@kortex/api-client").components["schemas"];

export type FlowFormSummary = Schemas["FlowFormSummary"];
export type FlowFormPage = Schemas["FlowFormPage"];
export type FlowFormDetail = Schemas["FlowFormDetail"];
export type TableGroupView = Schemas["TableGroupView"];
export type TableGroupSave = Schemas["TableGroupSave"];
export type ProcessLinkRequest = Schemas["ProcessLinkRequest"];
export type ProcessLinkView = Schemas["ProcessLinkView"];
export type NodeBindingView = Schemas["NodeBindingView"];
export type NodeBindingSave = Schemas["NodeBindingSave"];
export type NodeDispatchView = Schemas["NodeDispatchView"];
export type NodeDispatchSave = Schemas["NodeDispatchSave"];
export type WorkOrderDispatchSpec = Schemas["WorkOrderDispatchSpec"];
export type WorkOrderDispatchRequest = Schemas["WorkOrderDispatchRequest"];
export type FlowFormValidationReport = Schemas["FlowFormValidationReport"];
export type ReleaseResult = Schemas["ReleaseResult"];
export type ReleaseSummary = Schemas["ReleaseSummary"];
export type PreviewView = Schemas["PreviewView"];
export type FormFieldRow = Schemas["FormFieldRow"];

/** 50101 占位端点判定（R15-2/3/4 未落位端点——页面降级横幅载体） */
export function isNotImplementedError(err: unknown): boolean {
  return err instanceof ApiError && err.code === 50101;
}

/** 乐观锁冲突判定（40902 表组 CAS / 40980 流程草稿 CAS——§11.4 三锁族） */
export function isConflictError(err: unknown): boolean {
  return err instanceof ApiError && (err.code === 40902 || err.code === 40980);
}

/** 业务错误读码（非 ApiError = undefined） */
export function errorCodeOf(err: unknown): number | undefined {
  return err instanceof ApiError ? err.code : undefined;
}

/** 流程表单清单（#1——分页 + status/woType 筛选；501 占位期页面降级横幅。
 * pageSize 入参供 Pagination 每页条数控件回传；翻页 = queryKey 变化真实 refetch） */
export function useFlowForms(params: {
  page: number;
  pageSize: number;
  status?: string;
  woType?: string;
}) {
  return useQuery({
    queryKey: [
      "flow-forms",
      params.page,
      params.pageSize,
      params.status ?? "",
      params.woType ?? "",
    ],
    placeholderData: keepPreviousData,
    queryFn: async (): Promise<FlowFormPage> => {
      const { data } = await client.GET("/flow-forms", {
        params: {
          query: {
            page: params.page,
            size: params.pageSize,
            status: params.status,
            woType: params.woType,
          },
        },
      });
      return (
        data ?? { items: [], page: params.page, size: params.pageSize, total: 0, totalPages: 0 }
      );
    },
  });
}

/** 工作台聚合详情（#2——form + tableGroup + blocks + process + bindings + dispatch + readiness；
 * enabled = false 时挂起（建模工作台流程页签在无绑定表单会话里不取数——键族与工作台共享缓存） */
export function useFlowForm(formKey: string, enabled = true) {
  return useQuery({
    queryKey: ["flow-form", formKey],
    enabled,
    queryFn: async () => {
      const { data } = await client.GET("/flow-forms/{formKey}", {
        params: { path: { formKey } },
      });
      return data ?? null;
    },
  });
}

/** 表组草稿写族（#3/#4——读投影 + 全量替换保存；CAS 40902 冲突横幅由页面消费 isConflictError） */
/** 表组草稿读投影（#3——独立导出供冲突刷新通道复用；hook 与事件驱动刷新同源） */
export async function fetchTableGroup(formKey: string): Promise<TableGroupView> {
  const { data } = await client.GET("/flow-forms/{formKey}/table-group", {
    params: { path: { formKey } },
  });
  // 空表组缺省投影 = versionNo 0（首存 CAS 期望值基线）
  return data ?? { tables: [], versionNo: 0 };
}

export function useTableGroup(formKey: string) {
  return useQuery({
    queryKey: ["flow-form-table-group", formKey],
    queryFn: () => fetchTableGroup(formKey),
  });
}

export function useTableGroupMutation(formKey: string) {
  const qc = useQueryClient();
  const save = useMutation({
    mutationFn: async (body: TableGroupSave) => {
      const { data } = await client.PUT("/flow-forms/{formKey}/table-group", {
        params: { path: { formKey } },
        body,
      });
      return data!;
    },
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["flow-form-table-group", formKey] });
      void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
    },
  });
  return { save };
}

/** 流程创建/绑定（#5——1:1 绑定 + createIfAbsent 建定义；42201 已绑他流程冲突） */
export function useProcessLinkMutation(formKey: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: ProcessLinkRequest) => {
      const { data } = await client.PUT("/flow-forms/{formKey}/process", {
        params: { path: { formKey } },
        body,
      });
      return data!;
    },
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
    },
  });
}

/** 流程解绑（#5 补——DRAFT 限定，已发布 40927 拒；未绑幂等；换绑前必经步） */
export function useProcessUnlinkMutation(formKey: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async () => {
      await client.DELETE("/flow-forms/{formKey}/process", {
        params: { path: { formKey } },
      });
    },
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
    },
  });
}

/** 节点绑定批量保存（#7——全量替换 + 流程草稿 CAS 40980；期望值源 = detail.processDraftVersionNo） */
export function useNodeBindingsMutation(formKey: string) {
  const qc = useQueryClient();
  const save = useMutation({
    mutationFn: async (body: NodeBindingSave) => {
      const { data } = await client.PUT("/flow-forms/{formKey}/node-bindings", {
        params: { path: { formKey } },
        body,
      });
      return data!;
    },
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
    },
  });
  return { save };
}

/** 节点分派批量保存（#9——步骤管道 + 组合规则全量替换 + CAS 40980） */
export function useNodeDispatchersMutation(formKey: string) {
  const qc = useQueryClient();
  const save = useMutation({
    mutationFn: async (body: NodeDispatchSave) => {
      const { data } = await client.PUT("/flow-forms/{formKey}/node-dispatchers", {
        params: { path: { formKey } },
        body,
      });
      return data!;
    },
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
    },
  });
  return { save };
}

export function useWorkOrderDispatchDraft(formKey: string, enabled: boolean) {
  return useQuery({
    queryKey: ["flow-form-work-order-dispatch", formKey],
    enabled,
    queryFn: async () => {
      // 先读 CAS 版本，避免把较新的版本号与较旧的分派草稿配对。
      const path = { formKey };
      const { data: form } = await client.GET("/forms/{formKey}", { params: { path } });
      const { data: detail } = await client.GET("/flow-forms/{formKey}", { params: { path } });
      if (form == null || detail == null) return null;
      return { versionNo: form.versionNo, spec: detail.workOrderDispatch ?? null };
    },
  });
}

export function useWorkOrderDispatchMutation(formKey: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: async (body: WorkOrderDispatchRequest) => {
      const { data } = await client.PUT("/flow-forms/{formKey}/work-order-dispatch", {
        params: { path: { formKey } },
        body,
      });
      return data!;
    },
    onSuccess: (result) => {
      qc.setQueryData(["flow-form-work-order-dispatch", formKey], result);
      void qc.invalidateQueries({ queryKey: ["flow-form", formKey] });
      void qc.invalidateQueries({ queryKey: ["form", formKey] });
    },
  });
}

/** 发布前校验（#10——R15-4 落位前 501 占位；按钮禁用态注记由页面承载，钩子先备位） */
export function useValidateMutation(formKey: string) {
  return useMutation({
    mutationFn: async (scope?: string) => {
      const { data } = await client.POST("/flow-forms/{formKey}/validate", {
        params: { path: { formKey } },
        body: { scope: scope ?? null },
      });
      return data!;
    },
  });
}

/** 联合发布（#11——Idempotency-Key 必选；R15-4 落位前同上备位） */
export function usePublishMutation(formKey: string) {
  return useMutation({
    mutationFn: async () => {
      const { data } = await client.POST("/flow-forms/{formKey}/publish", {
        params: { path: { formKey }, header: { "Idempotency-Key": idemKey() } },
      });
      return data!;
    },
  });
}

/** 发布历史（#12——分页倒序；501 占位期空态注记） */
export function useFlowFormReleases(formKey: string) {
  return useQuery({
    queryKey: ["flow-form-releases", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/flow-forms/{formKey}/releases", {
        params: { path: { formKey }, query: { page: 1, size: 20 } },
      });
      return data ?? { items: [], page: 1, size: 20, total: 0, totalPages: 0 };
    },
  });
}

export function useFlowFormReleaseDetail(formKey: string, releaseVersion: number | null) {
  return useQuery({
    queryKey: ["flow-form-release", formKey, releaseVersion],
    enabled: releaseVersion !== null,
    queryFn: async () => {
      const { data } = await client.GET("/flow-forms/{formKey}/releases/{releaseVersion}", {
        params: { path: { formKey, releaseVersion: releaseVersion! } },
      });
      return data ?? null;
    },
  });
}

/** 设计态按节点预览（#14——501 占位期面板空态注记） */
export function useFlowFormPreview(
  formKey: string,
  params: { nodeKey?: string; viewMode?: string },
  enabled: boolean,
) {
  return useQuery({
    queryKey: ["flow-form-preview", formKey, params.nodeKey ?? "", params.viewMode ?? ""],
    enabled,
    queryFn: async () => {
      const { data } = await client.GET("/flow-forms/{formKey}/preview", {
        params: {
          path: { formKey },
          query: { nodeKey: params.nodeKey, viewMode: params.viewMode },
        },
      });
      return data ?? null;
    },
  });
}

/** 草稿字段行（#步③ 字段呈现消费——复用既有 /forms/{formKey}/fields 端点；键与 modeling/api.ts 同源共享缓存） */
export function useFormFields(formKey: string, enabled: boolean) {
  return useQuery({
    queryKey: ["form-fields", formKey],
    enabled,
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/fields", {
        params: { path: { formKey } },
      });
      return data ?? [];
    },
  });
}
