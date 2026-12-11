// 预览弹框（服务端 dry-run：POST /forms/{formKey}/preview 按当前编辑态组装渲染包 + 保存前 issues；
// 不落库、不触发建表/发布。渲染仍走同一 DynamicForm；提交试算 = 本地 toast 回显）。
import {
  DynamicForm,
  coerceRenderPackage,
  createBatchDictLoader,
  createHttpDictLoader,
  defaultWidgetMapOf,
} from "@kortex/form-runtime";
import type { FormDesignSchema, SubmitPayload } from "@kortex/form-runtime";
import { fieldsToRows, fieldSpansOf } from "@kortex/form-designer";
import { useQuery } from "@tanstack/react-query";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { createKortexClient } from "@kortex/api-client";
import { Dialog, Empty, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";

const client = createKortexClient("/api");

const styles = stylex.create({
  issues: {
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-warning)",
    fontSize: 12,
    marginBottom: 10,
    padding: "6px 10px",
  },
  issueList: { margin: 0, paddingInlineStart: 18 },
});

export function PreviewDialog({
  formKey,
  formVersion,
  schema,
  onClose,
}: {
  formKey: string;
  formVersion: number;
  schema: FormDesignSchema;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  void t;
  const formMeta = useQuery({
    queryKey: ["form-meta"],
    queryFn: async () => {
      const { data } = await client.GET("/form-meta");
      return data;
    },
  });
  // 当前编辑态作为 dry-run 载荷（不落库；fields 行 + blocks/fieldSpans）
  const request = useMemo(
    () => ({
      fields: fieldsToRows(schema.fields),
      layout: { blocks: schema.blocks ?? [], fieldSpans: fieldSpansOf(schema.fields) },
    }),
    [schema],
  );
  const preview = useQuery({
    queryKey: ["form-preview", formKey, request],
    queryFn: async () => {
      const { data } = await client.POST("/forms/{formKey}/preview", {
        params: { path: { formKey } },
        body: request,
      });
      return data ?? null;
    },
    staleTime: Number.POSITIVE_INFINITY,
  });
  const pkg = useMemo(() => {
    const raw = preview.data?.renderPackage;
    if (raw === undefined || raw === null) return null;
    return coerceRenderPackage(raw, "START", {
      defaultWidgets: formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined,
    });
  }, [preview.data, formMeta.data]);
  const issues = preview.data?.issues ?? [];
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title="预览"
      hint={`服务端 dry-run · 当前草稿 · v${formVersion}`}
      width={760}
    >
      {preview.isPending ? (
        <Empty text="…" />
      ) : preview.isError ? (
        <Empty text="预览请求失败——请检查后端状态后重试" />
      ) : pkg === null ? (
        <Empty text="预览不可用（无字段或渲染包无法组装）" />
      ) : (
        <>
          {issues.length > 0 && (
            <div {...stylex.props(styles.issues)}>
              <div>保存前校验发现 {issues.length} 项问题（预览仍可继续）</div>
              <ul {...stylex.props(styles.issueList)}>
                {issues.map((issue, index) => (
                  <li key={`${issue.field}-${index}`}>
                    {issue.field}：{issue.message}
                  </li>
                ))}
              </ul>
            </div>
          )}
          <DynamicForm
            pkg={pkg}
            defaultWidgets={
              formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined
            }
            dictLoader={createHttpDictLoader({ baseUrl: "/api" })}
            dictBatchLoader={createBatchDictLoader({ baseUrl: "/api" })}
            submitLabel="提交试算"
            onSubmit={async (payload: SubmitPayload) => {
              toast(`试算回显：${Object.keys(payload.main).length} 字段（不落库）`, "success");
            }}
          />
        </>
      )}
    </Dialog>
  );
}
