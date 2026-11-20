import type { JumpTarget } from "./api-types";

// 深链解析（jump-target 四元组 → 前端路由——纯函数供组件与测试双消费）。
// 跳转时序：点击通知 → jump-target 解析 → markNotificationRead 幂等已读 → navigate。
// 值域口径（契约现役 DETAIL 单形态；START 随发起面批、TODO 任务锚随任务面批启用）：
// DETAIL + businessKey → /workbench/orders/$businessKey（WB5 详情页已落位——runtime-client.ts）；
// DETAIL 无 businessKey → sourceLink 仅当安全内部路径（"/" 单斜杠起、非 "//" 协议相对、无空白）；
// TODO → 同 DETAIL（工单详情对应段；taskId 段锚随任务面批，先落单据详情主视图）；
// TODO 无 businessKey → 降级不跳（taskId 透出提示，通知中心内不崩）；
// START → /workbench/launch（发起面）。

export type JumpRoute =
  | { kind: "order-detail"; businessKey: string }
  | { kind: "launch" }
  | { kind: "internal-link"; path: string }
  | {
      kind: "invalid";
      reason: "jumpDegradedDetail" | "jumpDegradedTarget" | "jumpTodoNoBusiness";
      taskId?: string;
    };

/** 安全内部路径判定（sourceLink 兜底——仅站内相对路径放行，协议相对/空白/外链一律拒） */
export function isSafeInternalPath(link: string | null | undefined): link is string {
  if (link === null || link === undefined) return false;
  if (!link.startsWith("/")) return false;
  if (link.startsWith("//")) return false;
  return !/\s/.test(link);
}

function businessKeyOf(target: JumpTarget): string | null {
  const key = target.businessKey?.trim() ?? "";
  return key === "" ? null : key;
}

/** jump-target 四元组 → 路由指令（解析失败恒返回 invalid 降级指令，调用方提示不跳不崩） */
export function resolveJumpTarget(target: JumpTarget | null | undefined): JumpRoute {
  if (target === null || target === undefined) {
    return { kind: "invalid", reason: "jumpDegradedDetail" };
  }
  const businessKey = businessKeyOf(target);
  if (target.targetType === "START") {
    return { kind: "launch" };
  }
  if (target.targetType === "TODO") {
    if (businessKey !== null) return { kind: "order-detail", businessKey };
    return {
      kind: "invalid",
      reason: "jumpTodoNoBusiness",
      taskId: target.taskId ?? undefined,
    };
  }
  if (target.targetType === "DETAIL") {
    if (businessKey !== null) return { kind: "order-detail", businessKey };
    if (isSafeInternalPath(target.sourceLink)) {
      return { kind: "internal-link", path: target.sourceLink };
    }
    return { kind: "invalid", reason: "jumpDegradedDetail" };
  }
  return { kind: "invalid", reason: "jumpDegradedTarget" };
}
