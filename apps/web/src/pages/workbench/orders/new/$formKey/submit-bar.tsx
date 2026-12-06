// 提交操作条（第二步宿主侧：手动暂存 / 自动暂存态提示 / 草稿恢复标记 / 幂等会话提示）。
// 提交按钮 = 渲染器内置提交位（DynamicForm H3 宿主管线——beforeSubmit 标题守卫 +
// onSubmit 网络提交，本条不重复承载提交钮）。
import { Button, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";

const styles = stylex.create({
  bar: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    padding: "8px 12px",
  },
  status: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  spacer: { flex: 1 },
});

export function SubmitBar(props: {
  onBack: () => void;
  onSave: () => void;
  savedAt: string | null;
  autoSaveArmed: boolean;
  savePending: boolean;
  restored: boolean;
  dirty: boolean;
  sessionKey: string;
}) {
  const { t } = useTranslation();
  const { onBack, onSave, savedAt, autoSaveArmed, savePending, restored, dirty, sessionKey } =
    props;
  return (
    <div {...stylex.props(styles.bar)}>
      <Button size="sm" onClick={onBack}>
        {t("workbench.launchForm.back")}
      </Button>
      <Button size="sm" variant="secondary" disabled={savePending} onClick={onSave}>
        {savePending ? "…" : t("workbench.launchForm.saveDraft")}
      </Button>
      <div {...stylex.props(styles.status)}>
        {savedAt !== null ? (
          <Tag tone="primary">{t("workbench.launchForm.savedAt", { time: savedAt })}</Tag>
        ) : null}
        {autoSaveArmed ? (
          <span {...stylex.props(styles.muted)}>{t("workbench.launchForm.autoSaveOn")}</span>
        ) : null}
        {restored ? <Tag tone="warning">{t("workbench.launchForm.draftRestored")}</Tag> : null}
        {dirty && !savePending ? <Tag tone="muted">●</Tag> : null}
      </div>
      <div {...stylex.props(styles.spacer)} />
      <span {...stylex.props(styles.muted)} title={sessionKey}>
        idem: {sessionKey.slice(0, 8)}
      </span>
    </div>
  );
}
