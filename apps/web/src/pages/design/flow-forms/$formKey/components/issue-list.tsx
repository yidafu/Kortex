// issue 分组呈现（R15 §12.2 FlowFormIssue 通用渲染——checkId/severity/step/定位键/message；
// 校验端点（#10/#11 issues 载荷）就绪后零改动接真：本组件只认数据面，不认端点）。
import { KeyCap, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { groupIssuesByStep, type IssueLike } from "../../session";

const styles = stylex.create({
  group: { display: "flex", flexDirection: "column", gap: 6 },
  groupHead: { color: "var(--kx-fg-muted)", fontSize: 12, fontWeight: 600 },
  issue: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    flexWrap: "wrap",
    fontSize: 12.5,
    gap: 6,
    paddingBottom: 6,
  },
  message: { color: "var(--kx-fg)" },
});

export function IssueList({ issues }: { issues: readonly IssueLike[] }) {
  const { t } = useTranslation();
  const groups = groupIssuesByStep(issues);
  return (
    <div>
      {groups.map((group) => (
        <div key={group.step} {...stylex.props(styles.group)}>
          <span {...stylex.props(styles.groupHead)}>
            {t("flowForms.issueStepGroup", { step: group.step })}
          </span>
          {group.issues.map((issue, index) => (
            <div key={`${issue.checkId}-${index}`} {...stylex.props(styles.issue)}>
              <Tag tone={issue.severity === "ERROR" ? "danger" : "warning"} dot>
                {issue.severity === "ERROR"
                  ? t("flowForms.issueSeverityError")
                  : t("flowForms.issueSeverityWarn")}
              </Tag>
              <KeyCap tone="muted">{issue.checkId}</KeyCap>
              {issue.nodeKey != null && <KeyCap>{issue.nodeKey}</KeyCap>}
              {issue.blockKey != null && <KeyCap>{issue.blockKey}</KeyCap>}
              {issue.fieldKey != null && <KeyCap>{issue.fieldKey}</KeyCap>}
              {issue.tableName != null && <KeyCap>{issue.tableName}</KeyCap>}
              <span {...stylex.props(styles.message)}>{issue.message}</span>
            </div>
          ))}
        </div>
      ))}
    </div>
  );
}
