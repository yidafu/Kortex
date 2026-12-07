// 工单更新弹框（WB5 操作批启用——operations.update 面承载：处置上报等 PROCESSING 编辑时点）。
// 渲染输入 = START 视角组装（assembleStartPackage——发起页同源；draftMain 槽位承载当前单据
// formData 回填），提交 = PUT /form-data/{businessKey}（FormDataSubmitRequest 同构；幂等键
// 会话单例——失败原键重试同单，发起页 sessionKey 同款纪律）。
import { createKortexClient } from "@kortex/api-client";
import {
  DynamicForm,
  createBatchDictLoader,
  createHttpDictLoader,
  defaultWidgetMapOf,
  type DynamicFormHandle,
  type RenderPackage,
  type SubmitPayload,
} from "@kortex/form-runtime";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useMemo, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { ApiError } from "@kortex/api-client";
import { Button, Dialog, toast } from "@kortex/ui";
import { updateOrder } from "../../runtime-client";
import { assembleStartPackage, layoutBlocksOf } from "../new/use-render-input";

const designClient = createKortexClient("/api");
const dictLoader = createHttpDictLoader({ baseUrl: "/api" });
const dictBatchLoader = createBatchDictLoader({ baseUrl: "/api" });

const styles = stylex.create({
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  holder: { maxHeight: "60vh", overflowY: "auto" },
});

function errText(err: unknown): string {
  return err instanceof ApiError ? `${err.message}（${err.code}）` : String(err);
}

type RowOperationFlags = NonNullable<SubmitPayload["rowOperations"]>[string];

/** FE flags 形 → BE op 数组形（parseSubmitPayload 同名同形——删除行/主记录切换是唯一消费语义） */
function rowOperationsWireOf(
  flags: SubmitPayload["rowOperations"],
): Array<{ subtableKey: string; op: string; rowIds: number[] }> {
  if (flags === undefined) return [];
  const ops: Array<{ subtableKey: string; op: string; rowIds: number[] }> = [];
  for (const [subtableKey, flag] of Object.entries(flags) as Array<[string, RowOperationFlags]>) {
    if (flag.deletedRowIds !== undefined && flag.deletedRowIds.length > 0) {
      ops.push({ subtableKey, op: "DELETE", rowIds: flag.deletedRowIds });
    }
    if (flag.primarySwitch === true && flag.rowIds !== undefined && flag.rowIds.length > 0) {
      ops.push({ subtableKey, op: "PRIMARY_SWITCH", rowIds: flag.rowIds });
    }
  }
  return ops;
}

/** wire payload → 更新载荷（发起页 submitWireOf 同构——主表 + 子表行集 + clearedKeys + 行操作透传） */
function submitWireOf(payload: SubmitPayload): Record<string, unknown> {
  const wire: Record<string, unknown> = {
    main: payload.main,
    subtables: payload.subtables.map((sub) => ({ key: sub.key, rows: sub.rows })),
  };
  if (payload.clearedKeys !== undefined && payload.clearedKeys.length > 0) {
    wire["clearedKeys"] = payload.clearedKeys;
  }
  const rowOperations = rowOperationsWireOf(payload.rowOperations);
  if (rowOperations.length > 0) {
    wire["rowOperations"] = rowOperations;
  }
  return wire;
}

export function OrderUpdateDialog(props: {
  businessKey: string;
  formKey: string;
  main: Record<string, unknown>;
  open: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const formRef = useRef<DynamicFormHandle | null>(null);
  // 幂等键绑编辑会话：进弹框一次生成（useState 惰性单例）；失败原键重试同单
  const [sessionKey] = useState(() =>
    typeof crypto !== "undefined" && "randomUUID" in crypto
      ? crypto.randomUUID()
      : `upd-${Date.now()}`,
  );
  const [submitting, setSubmitting] = useState(false);

  const formMeta = useQuery({
    queryKey: ["form-meta"],
    enabled: props.open,
    queryFn: async () => {
      const { data } = await designClient.GET("/form-meta");
      return data;
    },
  });
  const defaultWidgets =
    formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined;

  const formDef = useQuery({
    queryKey: ["order-render-form", props.formKey],
    enabled: props.open && props.formKey !== "",
    queryFn: async () => {
      const { data } = await designClient.GET("/forms/{formKey}", {
        params: { path: { formKey: props.formKey } },
      });
      return data ?? null;
    },
  });
  const fields = useQuery({
    queryKey: ["order-render-fields", props.formKey],
    enabled: props.open && props.formKey !== "",
    queryFn: async () => {
      const { data } = await designClient.GET("/forms/{formKey}/fields", {
        params: { path: { formKey: props.formKey } },
      });
      return data ?? [];
    },
  });
  const layout = useQuery({
    queryKey: ["order-render-layout", props.formKey],
    enabled: props.open && props.formKey !== "",
    queryFn: async () => {
      const { data } = await designClient.GET("/forms/{formKey}/layout", {
        params: { path: { formKey: props.formKey } },
      });
      return data;
    },
  });

  const pkg = useMemo<RenderPackage | null>(() => {
    if (formDef.data == null || fields.data === undefined || layout.data === undefined) return null;
    return assembleStartPackage({
      formDef: formDef.data,
      rows: fields.data,
      blocks: layoutBlocksOf(layout.data),
      draftMain: props.main,
      draftSchemaVersion: formDef.data.currentVersion,
    });
  }, [formDef.data, fields.data, layout.data, props.main]);

  const doSubmit = (payload: SubmitPayload): void => {
    if (submitting) return;
    setSubmitting(true);
    updateOrder(
      props.businessKey,
      { formKey: props.formKey, payload: submitWireOf(payload) },
      sessionKey,
    )
      .then((result) => {
        toast(
          t("workbench.orderActions.updateOk", { version: `v${result.docVersion ?? "?"}` }),
          "success",
        );
        void queryClient.invalidateQueries({ queryKey: ["order-detail", props.businessKey] });
        props.onClose();
      })
      .catch((err) => {
        toast(t("workbench.orderActions.updateFailed", { message: errText(err) }), "danger");
      })
      .finally(() => {
        setSubmitting(false);
      });
  };

  return (
    <Dialog
      open={props.open}
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={t("workbench.orderActions.updateTitle")}
      width={640}
      footer={
        <>
          <Button size="sm" onClick={props.onClose}>
            {t("workbench.orderActions.actionCancel")}
          </Button>
          <Button
            size="sm"
            variant="primary"
            disabled={submitting || pkg === null}
            onClick={() => formRef.current?.submit()}
          >
            {t("workbench.orderActions.actionSubmit")}
          </Button>
        </>
      }
    >
      <div {...stylex.props(styles.holder)}>
        <p {...stylex.props(styles.muted)}>{t("workbench.orderActions.updateHint")}</p>
        {pkg === null ? (
          <span {...stylex.props(styles.muted)}>…</span>
        ) : (
          <DynamicForm
            key={`${props.businessKey}:${props.formKey}`}
            pkg={pkg}
            defaultWidgets={defaultWidgets}
            dictLoader={dictLoader}
            dictBatchLoader={dictBatchLoader}
            showSubmit={false}
            ref={(handle) => {
              formRef.current = handle;
            }}
            onSubmit={(payload) => doSubmit(payload)}
          />
        )}
      </div>
    </Dialog>
  );
}
