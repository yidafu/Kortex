// 发布结果弹框（200 载荷语义——校验不过不报 4xx；issues 按 checkId 分组呈现，§2-8）。
import { Dialog, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import type { PublishResult } from "../hooks/use-form-page-actions";

const styles = stylex.create({
  group: { marginBottom: 12 },
  groupTitle: {
    alignItems: "center",
    display: "flex",
    fontSize: 13,
    fontWeight: 600,
    gap: 8,
    marginBottom: 4,
  },
  issue: { alignItems: "baseline", display: "flex", fontSize: 12.5, gap: 8, padding: "3px 0" },
  field: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  ok: { color: "var(--kx-success)", fontSize: 13 },
});

export function PublishResultDialog({
  result,
  onClose,
}: {
  result: PublishResult | null;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  if (result === null) return null;
  const issues = result.issues ?? [];
  const groups = new Map<string, PublishResult["issues"]>();
  for (const issue of issues) {
    const bucket = groups.get(issue.checkId) ?? [];
    bucket.push(issue);
    groups.set(issue.checkId, bucket);
  }
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={result.published ? "发布成功" : "发布校验未过"}
      hint={result.published ? `v${result.version ?? ""}` : `${issues.length} 项问题`}
      width={640}
      footer={<span {...stylex.props(styles.ok)}>{t("modeling.wizardCondOk")}</span>}
    >
      {result.published ? (
        <div {...stylex.props(styles.ok)}>
          版本 v{result.version ?? "?"} 已占用，可进入渲染与运行态。
        </div>
      ) : (
        [...groups.entries()].map(([checkId, bucket]) => (
          <div key={checkId} {...stylex.props(styles.group)}>
            <div {...stylex.props(styles.groupTitle)}>
              <Tag tone={(bucket?.[0]?.level ?? "ERROR") === "WARN" ? "warning" : "danger"} dot>
                {checkId}
              </Tag>
              <span style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}>
                {bucket?.length ?? 0} 项
              </span>
            </div>
            {(bucket ?? []).map((issue, index) => (
              <div key={`${issue.fieldKey ?? ""}/${index}`} {...stylex.props(styles.issue)}>
                {issue.fieldKey != null && (
                  <span {...stylex.props(styles.field)}>{issue.fieldKey}</span>
                )}
                <span>{issue.message}</span>
              </div>
            ))}
          </div>
        ))
      )}
    </Dialog>
  );
}
