// 工单状态机动作矩阵（WB5 操作批启用——R11 六态命令面 UI 承载）。按 docStatus 呈现候选动作：
// 待派单 = 指派/取消 · 待接单 = 接单/退回池/转派/取消 · 处理中 = 办结/转派/取消 ·
// 待审批 = 待办指引 · 终态 = 无。呈现只做候选过滤，权威 = 后端资格 guard（40302）与闸位互斥（40928）——拒绝经
// toast 透出，不前端复制状态机（§2-2 写护栏）。命令面 = POST /form-data/{businessKey}/actions
// （Idempotency-Key 必填——common.yaml 平台公共参数）。
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { ApiError } from "@kortex/api-client";
import { Button, Dialog, Input, Select, toast } from "@kortex/ui";
import { usePersonsPage } from "../../../admin/org/api";
import {
  postOrderAction,
  type WorkOrderActionRequest,
  type WorkOrderActionResult,
  type WorkOrderStatus,
} from "../../runtime-client";

const bar = { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 } as const;
const fieldCol = { display: "flex", flexDirection: "column", gap: 6, marginBottom: 12 } as const;
const fieldLabel = { color: "var(--kx-fg-muted)", fontSize: 12 } as const;

type ActionKind = "DISPATCH" | "ACCEPT" | "RETURN_TO_POOL" | "TRANSFER" | "CLOSE" | "CANCEL";

/** docStatus → 候选动作集（状态机迁移表呈现投影；终态空集） */
function actionsOf(status: WorkOrderStatus | undefined): ActionKind[] {
  switch (status) {
    case "PENDING_DISPATCH":
      return ["DISPATCH", "CANCEL"];
    case "PENDING_ACCEPT":
      return ["ACCEPT", "RETURN_TO_POOL", "TRANSFER", "CANCEL"];
    case "PROCESSING":
      return ["CLOSE", "TRANSFER", "CANCEL"];
    default:
      return [];
  }
}

interface ActionDef {
  kind: ActionKind;
  labelKey: string;
  primary?: boolean;
}

const ACTION_DEFS: Record<ActionKind, ActionDef> = {
  DISPATCH: { kind: "DISPATCH", labelKey: "workbench.orderActions.opDISPATCH", primary: true },
  ACCEPT: { kind: "ACCEPT", labelKey: "workbench.orderActions.opACCEPT", primary: true },
  RETURN_TO_POOL: { kind: "RETURN_TO_POOL", labelKey: "workbench.orderActions.opRETURN_TO_POOL" },
  TRANSFER: { kind: "TRANSFER", labelKey: "workbench.orderActions.opTRANSFER" },
  CLOSE: { kind: "CLOSE", labelKey: "workbench.orderActions.opCLOSE", primary: true },
  CANCEL: { kind: "CANCEL", labelKey: "workbench.orderActions.opCANCEL" },
};

/** 弹框表单需求面（person = 指派目标；closeReason = 关闭原因枚举；reason 都可选） */
function needsPerson(kind: ActionKind): boolean {
  return kind === "DISPATCH" || kind === "TRANSFER";
}

export function OrderActions(props: { businessKey: string; docStatus?: WorkOrderStatus }) {
  const { t } = useTranslation();
  const queryClient = useQueryClient();
  const [dialogKind, setDialogKind] = useState<ActionKind | null>(null);
  const [targetActor, setTargetActor] = useState("");
  const [closeReason, setCloseReason] = useState("RESOLVED");
  const [reason, setReason] = useState("");

  // 指派/转派候选人（ACTIVE 在册——username 即 actor id；管理页清单复用同键缓存）
  const persons = usePersonsPage({
    page: 1,
    pageSize: 100,
    filters: { status: "ACTIVE", keyword: "" },
  });
  const personOptions = (persons.data?.items ?? []).map((person) => ({
    value: person.username,
    label: `${person.name}（${person.username}）`,
  }));

  const action = useMutation({
    mutationFn: async (body: WorkOrderActionRequest): Promise<WorkOrderActionResult> =>
      postOrderAction(props.businessKey, body),
    onSuccess: (result, body) => {
      toast(
        t("workbench.orderActions.actionSuccess", {
          action: t(`workbench.orderActions.op${body.action}`),
          from: result.fromStatus,
          to: result.toStatus,
        }),
        "success",
      );
      void queryClient.invalidateQueries({ queryKey: ["order-detail", props.businessKey] });
      void queryClient.invalidateQueries({ queryKey: ["orders"] });
      setDialogKind(null);
      setReason("");
      setTargetActor("");
    },
    onError: (err, body) => {
      const detail = err instanceof ApiError ? `${err.message}（${err.code}）` : String(err);
      toast(
        t("workbench.orderActions.actionFailed", {
          action: t(`workbench.orderActions.op${body.action}`),
          message: detail,
        }),
        "danger",
      );
    },
  });

  const submit = (): void => {
    if (dialogKind === null) return;
    const body: WorkOrderActionRequest = { action: dialogKind };
    if (needsPerson(dialogKind) && targetActor !== "") body.targetHandlerActor = targetActor;
    if (dialogKind === "CLOSE")
      body.closeReason = closeReason as WorkOrderActionRequest["closeReason"];
    if (reason.trim() !== "") body.reason = reason.trim();
    action.mutate(body);
  };

  const actions = actionsOf(props.docStatus);

  return (
    <div style={bar}>
      {props.docStatus === "PENDING_APPROVAL" && (
        <span style={fieldLabel}>{t("workbench.orderActions.pendingApprovalHint")}</span>
      )}
      {actions.map((kind) => {
        const def = ACTION_DEFS[kind];
        const needsInput =
          needsPerson(kind) || kind === "CLOSE" || kind === "CANCEL" || kind === "RETURN_TO_POOL";
        if (needsInput) {
          return (
            <Button
              key={kind}
              size="sm"
              variant={def.primary ? "primary" : "secondary"}
              onClick={() => {
                setTargetActor("");
                setReason("");
                setCloseReason("RESOLVED");
                setDialogKind(kind);
              }}
            >
              {t(def.labelKey)}
            </Button>
          );
        }
        return (
          <Button
            key={kind}
            size="sm"
            variant={def.primary ? "primary" : "secondary"}
            disabled={action.isPending}
            onClick={() => action.mutate({ action: kind })}
          >
            {t(def.labelKey)}
          </Button>
        );
      })}
      <Dialog
        open={dialogKind !== null}
        onOpenChange={(open) => {
          if (!open) setDialogKind(null);
        }}
        title={dialogKind !== null ? t(ACTION_DEFS[dialogKind].labelKey) : ""}
        width={480}
        footer={
          <>
            <Button size="sm" onClick={() => setDialogKind(null)}>
              {t("workbench.orderActions.actionCancel")}
            </Button>
            <Button
              size="sm"
              variant="primary"
              disabled={
                action.isPending || (needsPerson(dialogKind ?? "CLOSE") && targetActor === "")
              }
              onClick={submit}
            >
              {t("workbench.orderActions.actionSubmit")}
            </Button>
          </>
        }
      >
        {dialogKind !== null && (
          <div>
            {needsPerson(dialogKind) && (
              <div style={fieldCol}>
                <span style={fieldLabel}>{t("workbench.orderActions.actionTargetHandler")}</span>
                <Select
                  value={targetActor}
                  onChange={setTargetActor}
                  ariaLabel={t("workbench.orderActions.actionPickPerson")}
                  placeholder={t("workbench.orderActions.actionPickPerson")}
                  options={personOptions}
                />
              </div>
            )}
            {dialogKind === "CLOSE" && (
              <div style={fieldCol}>
                <span style={fieldLabel}>{t("workbench.orderActions.actionCloseReason")}</span>
                <Select
                  value={closeReason}
                  onChange={setCloseReason}
                  ariaLabel={t("workbench.orderActions.actionCloseReason")}
                  options={[
                    { value: "RESOLVED", label: t("workbench.orderActions.closeRESOLVED") },
                    { value: "OTHER", label: t("workbench.orderActions.closeOTHER") },
                  ]}
                />
              </div>
            )}
            <div style={fieldCol}>
              <span style={fieldLabel}>{t("workbench.orderActions.actionReason")}</span>
              <Input
                ariaLabel={t("workbench.orderActions.actionReason")}
                value={reason}
                onChange={setReason}
                placeholder={t("workbench.orderActions.actionReasonPlaceholder")}
              />
            </div>
            {dialogKind === "CLOSE" && (
              <p style={{ ...fieldLabel, margin: 0 }}>
                {t("workbench.orderActions.closeGateHint")}
              </p>
            )}
          </div>
        )}
      </Dialog>
    </div>
  );
}
