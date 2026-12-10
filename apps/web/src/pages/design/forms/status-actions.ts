// 表单启停动作（设计器元条 + 清单页共用）：
// POST /forms/{formKey}/disable | /enable 两条具名 path（openapi-fetch 不做模板路径推断——
// 变量路径会丢类型，故按 action 分支调用）；40927 = 状态机前置变化，提示刷新而不是重试。
import { ApiError, createKortexClient } from "@kortex/api-client";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { toast } from "@kortex/ui";

const client = createKortexClient("/api");

export type FormStatusAction = "disable" | "enable";

export async function changeFormStatus(formKey: string, action: FormStatusAction): Promise<void> {
  if (action === "disable") {
    await client.POST("/forms/{formKey}/disable", { params: { path: { formKey } } });
    return;
  }
  await client.POST("/forms/{formKey}/enable", { params: { path: { formKey } } });
}

/** 动作失败文案（40927 状态机 / 40425 不存在 / 其余带码；不吞服务端 message） */
export function actionFailureText(error: unknown, verb: string): string {
  if (error instanceof ApiError) {
    if (error.code === 40927) {
      return `${verb}失败：表单状态已变化（无草稿变更或当前状态不允许），请刷新后重试`;
    }
    if (error.code === 40425) return `${verb}失败：表单不存在`;
    return `${verb}失败（${error.code}）：${error.message}`;
  }
  return `${verb}失败：${error instanceof Error ? error.message : String(error)}`;
}

/**
 * 启停 mutation（清单页无脏草稿；设计器页传 before = flushDraft，先落盘再停用）。
 * 成功后同时失效 form 详情与清单；失败按 action 呈现。
 */
export function useFormStatusAction(before?: () => Promise<void>) {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async ({ formKey, action }: { formKey: string; action: FormStatusAction }) => {
      if (before !== undefined) await before();
      await changeFormStatus(formKey, action);
    },
    onSuccess: (_data, vars) => {
      toast(vars.action === "disable" ? "表单已停用" : "表单已启用", "success");
      void queryClient.invalidateQueries({ queryKey: ["form", vars.formKey] });
      void queryClient.invalidateQueries({ queryKey: ["forms"] });
    },
    onError: (error, vars) => {
      toast(actionFailureText(error, vars.action === "disable" ? "停用" : "启用"), "danger");
    },
  });
}
