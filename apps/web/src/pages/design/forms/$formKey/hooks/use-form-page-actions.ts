// 资产级动作编排（保存与发布数据流——发布恒 200 载荷 {published, version?, issues[]} 非 4xx；
// 另存不继承绑定与版本快照 M03；定稿 = 字段冻结语义 + 空容器闸 A-P2-05；全部前置 flushDraft）。
import { emptyContainerKeys } from "@kortex/form-designer";
import type { FormDesignSchema } from "@kortex/form-runtime";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useCallback } from "react";
import { useNavigate } from "@tanstack/react-router";
import { createKortexClient } from "@kortex/api-client";
import { toast } from "@kortex/ui";
import { actionFailureText, useFormStatusAction } from "../../status-actions";

const client = createKortexClient("/api");

export interface PublishIssue {
  checkId: string;
  level: string;
  fieldKey?: string | null;
  message: string;
}

export interface PublishResult {
  published: boolean;
  version?: number | null;
  issues?: PublishIssue[] | null;
}

/** 中后置审批闸声明条目（design.yaml PublishConfigView.approvalGates 同构） */
export type ApprovalGateDeclaration = {
  gate: "PRE" | "COMPLETION" | "TERMINATION" | "TRANSFER" | "RETURN_ORDER" | "REPORT";
  approvalKey: string;
};

/** 发布声明载体（design.yaml PublishConfigView 同构——发布时声明锁定；宿主合并下发） */
export interface PublishConfigDeclaration {
  dataWriteKey?: string | null;
  dataWriteScript?: string | null;
  dataReadKey?: string | null;
  slaKey?: string | null;
  escalationKey?: string | null;
  approvalKey?: string | null;
  /** 中后置审批闸声明（[{gate, approvalKey}]；空数组 = 未声明）*/
  approvalGates?: ApprovalGateDeclaration[];
}

export function useFormPageActions(
  formKey: string,
  _schema: FormDesignSchema | null,
  flushDraft: () => Promise<void>,
) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();

  const publish = useMutation({
    mutationFn: async (publishConfig?: PublishConfigDeclaration): Promise<PublishResult> => {
      await flushDraft();
      // publishConfig 缺省 = 沿用库现值（后端零破坏语义）；非空 = 声明锁定整视图落库
      const { data } = await client.POST("/forms/{formKey}/publish", {
        params: { path: { formKey } },
        ...(publishConfig === undefined ? {} : { body: { publishConfig } }),
      });
      return (data ?? { published: false, issues: [] }) as PublishResult;
    },
    onSuccess: (result) => {
      if (result.published) {
        toast(`发布成功，版本 v${result.version ?? "?"}`, "success");
        void queryClient.invalidateQueries({ queryKey: ["form", formKey] });
        void queryClient.invalidateQueries({ queryKey: ["form-versions", formKey] });
      }
      // published=false → PublishResultDialog 按 checkId 分组呈现（200 载荷语义，调用方消费返回值）
    },
    onError: (error) => {
      toast(actionFailureText(error, "发布"), "danger");
    },
  });

  const saveAs = useMutation({
    mutationFn: async () => {
      await flushDraft();
      const { data } = await client.POST("/forms/{formKey}/copy", {
        params: { path: { formKey }, header: { "Idempotency-Key": idemKey() } },
      });
      return data;
    },
    onSuccess: (created) => {
      void queryClient.invalidateQueries({ queryKey: ["forms"] });
      if (created !== undefined && created !== null) {
        toast(`已另存为 ${created.formKey}`, "success");
        void navigate({ to: "/design/forms/$formKey", params: { formKey: created.formKey } });
      }
    },
    onError: () => {
      toast("另存失败", "danger");
    },
  });

  /** 定稿前置闸：无列子表容器拦截（emptyContainerKeys——A-P2-05）+ flushDraft；后真定稿 */
  const finalize = useCallback(
    (schemaLocal: FormDesignSchema | null): { blocked: string[] } | Promise<unknown> => {
      const empty = emptyContainerKeys(schemaLocal?.fields ?? []);
      if (empty.length > 0) {
        toast("存在无列子表容器，先为其添加列再定稿", "danger");
        return { blocked: empty };
      }
      return (async () => {
        try {
          await flushDraft();
          await client.POST("/forms/{formKey}/fields/finalize", {
            params: { path: { formKey }, header: { "Idempotency-Key": idemKey() } },
          });
          toast("字段已定稿", "success");
          void queryClient.invalidateQueries({ queryKey: ["form", formKey] });
          void queryClient.invalidateQueries({ queryKey: ["form-fields", formKey] });
        } catch (error) {
          toast(actionFailureText(error, "定稿"), "danger");
        }
      })();
    },
    [flushDraft, formKey, queryClient],
  );

  // 启停（停用前先 flushDraft——与发布/定稿同口径；DISABLED 只读态不会再产生脏草稿）
  const { mutate: changeStatus } = useFormStatusAction(flushDraft);
  const disable = useCallback(() => {
    changeStatus({ formKey, action: "disable" });
  }, [changeStatus, formKey]);
  const enable = useCallback(() => {
    changeStatus({ formKey, action: "enable" });
  }, [changeStatus, formKey]);

  return { publish, saveAs, finalize, disable, enable };
}

function idemKey(): string {
  return typeof crypto !== "undefined" && "randomUUID" in crypto
    ? crypto.randomUUID()
    : `${Date.now()}`;
}
