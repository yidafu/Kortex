/**
 * 节点级脱敏消费辅助（M05 §4.5 mask_policy 渲染侧承接）：
 * - 路径集：pkg.maskPolicy → 掩码字段路径集（主表字段键 / 子表 `父.子` 路径），
 *   状态机（engine/field-states）据此落只读、提交管线（pipeline）据此剔除；
 * - 服务端已按注册表规则掩码出口值（原值不出口），前端不解释规则内容、不复算掩码。
 */

import type { MaskPolicyEntry, RenderPackage } from "./schema";

/** 掩码字段路径集（maskPolicy 缺席 = 空集零开销） */
export function maskPathsOf(pkg: RenderPackage): ReadonlySet<string> {
  const entries: readonly MaskPolicyEntry[] | undefined = pkg.maskPolicy;
  if (!entries || entries.length === 0) return new Set();
  return new Set(entries.map((entry) => entry.fieldPath).filter((path) => path !== ""));
}
