// 预览弹框（FD6：前端本地组装——当前草稿 schema + bindingRef 占位 designer-preview + START 全字段
// 可编辑 + 提交 toast 试算回显，不落库不触发建表/发布）。
import {
  DynamicForm,
  createBatchDictLoader,
  createHttpDictLoader,
  defaultWidgetMapOf,
} from "@kortex/form-runtime";
import type { FormDesignSchema, RenderPackage, SubmitPayload } from "@kortex/form-runtime";
import { useQuery } from "@tanstack/react-query";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { createKortexClient } from "@kortex/api-client";
import { Dialog, toast } from "@kortex/ui";
import { leafPaths } from "../../../../../lib/designer-preview";

const client = createKortexClient("/api");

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
  const pkg: RenderPackage = useMemo(() => {
    const paths = leafPaths(schema.fields);
    return {
      bindingRef: { processDefKey: "designer-preview", processVersion: 0, nodeKey: "preview" },
      formRef: { formKey, formVersion, schemaVersion: 0 },
      nodeContext: {
        viewMode: "START",
        isHandler: true,
        displayFields: paths,
        editableFields: paths,
      },
      form: schema,
      data: { main: {} },
    };
  }, [formKey, formVersion, schema]);
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title="预览"
      hint="当前草稿 · 试算不落库"
      width={760}
    >
      <DynamicForm
        pkg={pkg}
        defaultWidgets={formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined}
        dictLoader={createHttpDictLoader({ baseUrl: "/api" })}
        dictBatchLoader={createBatchDictLoader({ baseUrl: "/api" })}
        submitLabel="提交试算"
        onSubmit={async (payload: SubmitPayload) => {
          toast(`试算回显：${Object.keys(payload.main).length} 字段（不落库）`, "success");
        }}
      />
    </Dialog>
  );
}
