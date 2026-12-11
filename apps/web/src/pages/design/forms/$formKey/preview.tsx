// 表单预览填报页（P4.1 渲染路由挂载——P4 表单页原型 S=720 居中窄幅；FD6 本地组装 + 提交试算回显，
// 不落库不触发建表/发布；渲染器 C5 批的消费落点）。
import {
  DynamicForm,
  createBatchDictLoader,
  createHttpDictLoader,
  defaultWidgetMapOf,
} from "@kortex/form-runtime";
import type { SubmitPayload } from "@kortex/form-runtime";
import { useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { useParams } from "@tanstack/react-router";
import { createKortexClient } from "@kortex/api-client";
import { Empty, Panel, toast } from "@kortex/ui";
import {
  assemblePreviewPackage,
  layoutBlocksOf,
  layoutFieldSpansOf,
  wireRowsToModelRows,
} from "../../../../lib/designer-preview";

const client = createKortexClient("/api");

const styles = stylex.create({
  wrap: {
    display: "flex",
    justifyContent: "center",
    minHeight: 0,
    overflowY: "auto",
    padding: "16px 24px",
  },
  card: { width: 720, maxWidth: "100%" },
  title: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

export function FormPreviewFillPage() {
  const { t } = useTranslation();
  void t;
  const { formKey } = useParams({ from: "/design/forms/$formKey/preview" });
  const formDef = useQuery({
    queryKey: ["form", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}", { params: { path: { formKey } } });
      return data ?? null;
    },
  });
  const fields = useQuery({
    queryKey: ["form-fields", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/fields", {
        params: { path: { formKey } },
      });
      return data ?? [];
    },
  });
  const formMeta = useQuery({
    queryKey: ["form-meta"],
    queryFn: async () => {
      const { data } = await client.GET("/form-meta");
      return data;
    },
  });
  // 块目录（R13 C7：layout 行 blocks 段——预览按块分节；空目录 = 渲染零变化）
  const layout = useQuery({
    queryKey: ["form-layout", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/layout", {
        params: { path: { formKey } },
      });
      return { blocks: layoutBlocksOf(data), spans: layoutFieldSpansOf(data) };
    },
  });
  const pkg = useMemo(() => {
    if (formDef.data == null || fields.data === undefined || layout.data === undefined) return null;
    return assemblePreviewPackage(
      formDef.data,
      wireRowsToModelRows(fields.data),
      layout.data.blocks,
      layout.data.spans,
    );
  }, [formDef.data, fields.data, layout.data]);

  if (pkg === null) {
    return (
      <div {...stylex.props(styles.wrap)}>
        <div {...stylex.props(styles.card)}>
          <Panel title={formDef.data?.name ?? formKey}>
            <Empty text="…" />
          </Panel>
        </div>
      </div>
    );
  }
  return (
    <div {...stylex.props(styles.wrap)}>
      <div {...stylex.props(styles.card)}>
        <Panel
          title={formDef.data?.name ?? formKey}
          hint={<span {...stylex.props(styles.title)}>v{formDef.data?.currentVersion ?? 0}</span>}
        >
          <DynamicForm
            pkg={pkg}
            defaultWidgets={
              formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined
            }
            dictLoader={createHttpDictLoader({ baseUrl: "/api" })}
            dictBatchLoader={createBatchDictLoader({ baseUrl: "/api" })}
            submitLabel="提交试算"
            onSubmit={async (payload: SubmitPayload) => {
              toast(`试算回显：${Object.keys(payload.main).length} 字段（预览不落库）`, "success");
            }}
          />
        </Panel>
      </div>
    </div>
  );
}
