// 分派规则版本页（/admin/dispatch/rules/$id/versions——版本历史 = 决策追溯；
// versions 族端点 version 降序，当前版本行高亮 + 徽标；只读无操作位）。
import { DataTable, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useParams } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { useDispatchRule, useDispatchRuleVersions } from "./api";
import { ruleStatusLabel, ruleStatusTone, RuleDetailHeader, RuleDetailTabs } from "./rule-shared";
import { ensureDispatchRulesStrings } from "./strings";

const localStyles = stylex.create({
  page: { display: "flex", flexDirection: "column", minWidth: 0 },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    padding: 12,
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

export function DispatchRuleVersionsPage() {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const id = useRuleId();
  const ruleQuery = useDispatchRule(id);
  const versionsQuery = useDispatchRuleVersions(id);

  if (ruleQuery.isPending) {
    return (
      <div {...stylex.props(localStyles.page)}>
        <span {...stylex.props(localStyles.muted)}>{t("dispatchRules.common.loading")}</span>
      </div>
    );
  }
  if (ruleQuery.isError || ruleQuery.data === undefined) {
    return (
      <div {...stylex.props(localStyles.page)}>
        <span {...stylex.props(localStyles.muted)} role="alert">
          {t("dispatchRules.common.notFound")}
        </span>
      </div>
    );
  }

  const rule = ruleQuery.data;
  const versions = versionsQuery.data ?? [];

  return (
    <div {...stylex.props(localStyles.page)}>
      <RuleDetailHeader rule={rule} />
      <RuleDetailTabs active="versions" ruleId={rule.id} />
      <div {...stylex.props(localStyles.card)}>
        <DataTable
          ariaLabel={t("page.admin.dispatchRuleVersions")}
          columns={[
            {
              key: "version",
              label: t("dispatchRules.versions.colVersion"),
              align: "right",
              mono: true,
              render: (row) => (
                <span>
                  {`v${row.version}`}
                  {row.version === rule.version && (
                    <Tag tone="primary">{t("dispatchRules.versions.currentBadge")}</Tag>
                  )}
                </span>
              ),
            },
            {
              key: "status",
              label: t("dispatchRules.versions.colStatus"),
              render: (row) => (
                <Tag tone={ruleStatusTone(row.status)} dot>
                  {ruleStatusLabel(row.status)}
                </Tag>
              ),
            },
            { key: "name", label: t("dispatchRules.versions.colName") },
            { key: "updateBy", label: t("dispatchRules.versions.colUpdateBy") },
            {
              key: "updateTime",
              label: t("dispatchRules.versions.colUpdateTime"),
              render: (row) => (row.updateTime ?? "").slice(0, 16).replace("T", " ") || "—",
            },
          ]}
          rows={versions}
          rowKey={(row) => `${row.version}-${row.versionNo}`}
          loading={versionsQuery.isPending}
          empty={t("dispatchRules.versions.empty")}
        />
      </div>
      {versionsQuery.isError && (
        <div role="alert" {...stylex.props(localStyles.muted)}>
          {t("dispatchRules.common.loadFailed", { message: String(versionsQuery.error) })}
        </div>
      )}
    </div>
  );
}

function useRuleId(): number | null {
  const params = useParams({ strict: false }) as Record<string, string | undefined>;
  const id = Number(params.id);
  return Number.isFinite(id) && id > 0 ? id : null;
}
