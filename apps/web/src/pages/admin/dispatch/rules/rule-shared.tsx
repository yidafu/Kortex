// 分派规则详情壳（PageHeader + RouteTabs——概览/版本两页签 = 子路由目标路径，
// 路由布局方案模板 B「页签 = 子路由」；状态 Tag 色映射照 UI 规范 §6 启停两轴行：
// 已发布 success / 已停用 muted / 草稿 draft 虚线）。
import { PageHeader, RouteTabs } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { i18next } from "@kortex/i18n";
import type { dispatchComponents } from "@kortex/api-client";
import type { DispatchRule, DispatchRuleStatus } from "./api";
import { ensureDispatchRulesStrings } from "./strings";

export type ConditionNode = dispatchComponents["schemas"]["ConditionNode"];
export type ConditionLeafOp = dispatchComponents["schemas"]["ConditionLeafOp"];

/** 叶子比较符 → 文案键（detail/editor 共用——8 算子中文映射单源） */
export const leafOpKeys: Record<ConditionLeafOp, string> = {
  eq: "opEq",
  ne: "opNe",
  gt: "opGt",
  ge: "opGe",
  lt: "opLt",
  le: "opLe",
  in: "opIn",
  contains: "opContains",
};

/** 状态 → Tag 色映射（§6 启停两轴：发布/启用 success · 停用 muted · 草稿 draft 虚线） */
export function ruleStatusTone(status: DispatchRuleStatus): "success" | "muted" | "draft" {
  if (status === "PUBLISHED") return "success";
  if (status === "DISABLED") return "muted";
  return "draft";
}

/** 规则状态中文映射（§7.4 枚举一律中文映射——键段已随页面注册，i18next 直取免 hook 约束） */
export function ruleStatusLabel(status: DispatchRuleStatus): string {
  ensureDispatchRulesStrings();
  if (status === "PUBLISHED") return i18next.t("dispatchRules.detail.statusPUBLISHED");
  if (status === "DISABLED") return i18next.t("dispatchRules.detail.statusDISABLED");
  return i18next.t("dispatchRules.detail.statusDRAFT");
}

export const detailStyles = stylex.create({
  page: { display: "flex", flexDirection: "column", minWidth: 0 },
  kvGrid: {
    display: "grid",
    gap: "8px 24px",
    gridTemplateColumns: "repeat(2, minmax(0, 1fr))",
    "@media (max-width: 1279px)": { gridTemplateColumns: "minmax(0, 1fr)" },
  },
  kvItem: { display: "flex", flexDirection: "column", gap: 2, minWidth: 0 },
  kvLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  kvValue: { fontSize: 13, minWidth: 0, overflowWrap: "anywhere" },
  muted: { color: "var(--kx-fg-muted)" },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  scriptBlock: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    maxWidth: "100%",
    overflowX: "auto",
    padding: "10px 12px",
    whiteSpace: "pre-wrap",
  },
  stepCard: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 8,
    padding: "12px 14px",
  },
  stepHead: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  chipRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  condGroup: {
    borderLeft: "2px solid var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 6,
    paddingLeft: 12,
  },
  condLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  condLeaf: { fontSize: 12.5 },
  actions: { alignItems: "center", display: "flex", gap: 8 },
});

/** 详情/版本两页共享的页头（标题 + 状态 + 规则键 + 返回；主操作由调用方给 actions） */
export function RuleDetailHeader({ rule, actions }: { rule: DispatchRule; actions?: ReactNode }) {
  const { t } = useTranslation();
  ensureDispatchRulesStrings();
  const navigate = useNavigate();
  return (
    <PageHeader
      title={rule.name}
      status={{ label: ruleStatusLabel(rule.status), tone: ruleStatusTone(rule.status) }}
      badge={rule.ruleKey}
      desc={`v${rule.version} · ${t("dispatchRules.detail.updateTime")} ${rule.updateTime ?? "—"}`}
      backLabel={t("dispatchRules.detail.backToList")}
      onBack={() => {
        void navigate({ to: "/admin/dispatch/rules" });
      }}
      actions={actions}
    />
  );
}

/** 详情/版本两页共享的子路由页签（activeKey 区分当前页；切页签改 URL——§5.2） */
export function RuleDetailTabs({
  active,
  ruleId,
}: {
  active: "overview" | "versions";
  ruleId: number;
}) {
  const { t } = useTranslation();
  ensureDispatchRulesStrings();
  const navigate = useNavigate();
  const overviewTo = `/admin/dispatch/rules/${ruleId}`;
  const versionsTo = `/admin/dispatch/rules/${ruleId}/versions`;
  return (
    <RouteTabs
      ariaLabel={t("dispatchRules.detail.tabOverview")}
      activeKey={active}
      onNavigate={(to) => {
        void navigate({ to });
      }}
      tabs={[
        { key: "overview", label: t("dispatchRules.detail.tabOverview"), to: overviewTo },
        { key: "versions", label: t("dispatchRules.detail.tabVersions"), to: versionsTo },
      ]}
    />
  );
}

/** 结构化条件树只读渲染（详情视图 + 编辑器深层锁定提示共用） */
export function ConditionNodeView({ node }: { node: ConditionNode }) {
  const { t } = useTranslation();
  if (node.op === "AND" || node.op === "OR") {
    return (
      <div {...stylex.props(detailStyles.condGroup)}>
        <span {...stylex.props(detailStyles.condLabel)}>
          {node.op === "AND" ? t("dispatchRules.detail.condAnd") : t("dispatchRules.detail.condOr")}
        </span>
        {node.children.map((child, index) => (
          <ConditionNodeView key={index} node={child} />
        ))}
      </div>
    );
  }
  if (node.op === "NOT") {
    return (
      <div {...stylex.props(detailStyles.condGroup)}>
        <span {...stylex.props(detailStyles.condLabel)}>{t("dispatchRules.detail.condNot")}</span>
        <ConditionNodeView node={node.child} />
      </div>
    );
  }
  return (
    <div {...stylex.props(detailStyles.condLeaf)}>
      <span {...stylex.props(detailStyles.mono)}>{node.var}</span>{" "}
      {t(`dispatchRules.detail.${leafOpKeys[node.op as ConditionLeafOp]}`)}{" "}
      <span {...stylex.props(detailStyles.mono)}>{formatValue(node.value)}</span>
    </div>
  );
}

export function formatValue(value: unknown): string {
  if (value === null || value === undefined) return "—";
  if (Array.isArray(value)) return value.map((item) => formatValue(item)).join(" · ");
  if (typeof value === "object") return JSON.stringify(value);
  return String(value);
}
