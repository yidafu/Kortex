// 会话发布页签（/design/modeling/$typeCode/release——就绪检查与发布序列卡，R14-f 序列引导；
// 发布走各段管线（表结构审核通道 / 表单发布 / 流程表单联合发布），不合并管线）。
import { useNavigate } from "@tanstack/react-router";
import { Button, KeyCap, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useModelingSession } from "../session-context";

const styles = stylex.create({
  list: { display: "flex", flexDirection: "column", gap: 8 },
  row: {
    alignItems: "center",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    gap: 12,
    justifyContent: "space-between",
    minHeight: 40,
    paddingInline: 12,
  },
  rowDone: {
    backgroundColor: "var(--kx-success-soft)",
    borderColor: "color-mix(in srgb, var(--kx-success) 30%, transparent)",
  },
  name: { alignItems: "center", display: "flex", gap: 8, fontSize: 13 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12 },
  assets: { display: "flex", flexDirection: "column", gap: 8, fontSize: 12.5 },
  note: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

export function ModelingSessionRelease() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const session = useModelingSession();
  const { steps, formKey, processDefKey } = session;

  const deepLinkOf = (stepKey: string): (() => void) | undefined => {
    if (stepKey === "table") {
      return () => void navigate({ to: "/design/tables" });
    }
    if (stepKey === "form") {
      return session.openDesigner;
    }
    if (stepKey === "flow" && formKey !== null) {
      return () => {
        if (processDefKey !== null) {
          void navigate({ href: `/design/modeling/${session.typeCode}/flow` });
        } else {
          void navigate({ to: "/design/flow-forms/$formKey", params: { formKey } });
        }
      };
    }
    return undefined;
  };

  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 12, minWidth: 0 }}>
      <Panel title={t("design.modeling.releaseTitle")} hint={t("modeling.releaseSeqDetail")}>
        <div {...stylex.props(styles.assets)}>
          <div>
            <span {...stylex.props(styles.hint)}>{t("modeling.readinessAsset")}: </span>
            <KeyCap tone="violet">{session.typeCode}</KeyCap>{" "}
            {formKey !== null && <KeyCap>{formKey}</KeyCap>}
          </div>
          <div {...stylex.props(styles.note)}>{t("modeling.releaseSequence")}</div>
        </div>
      </Panel>
      <Panel title={t("modeling.stepRelease")} hint={t("design.modeling.releaseSeqHint")}>
        <div {...stylex.props(styles.list)}>
          {steps.map((step) => {
            const open = deepLinkOf(step.key);
            return (
              <div
                key={step.key}
                {...stylex.props(styles.row, step.state === "done" && styles.rowDone)}
              >
                <span {...stylex.props(styles.name)}>
                  {t(step.labelKey)}
                  {step.hintKey !== undefined && (
                    <span {...stylex.props(styles.hint)}>· {t(step.hintKey)}</span>
                  )}
                </span>
                {step.state === "done" ? (
                  <Tag tone="success" dot>
                    {t("modeling.wizardCondOk")}
                  </Tag>
                ) : (
                  <Tag tone={step.state === "blocked" ? "danger" : "warning"} dot>
                    {step.state === "blocked" ? "阻断" : "待处理"}
                  </Tag>
                )}
                {open !== undefined && step.state !== "done" && (
                  <Button size="sm" onClick={open}>
                    {t("design.modeling.releaseStepOpen")}
                  </Button>
                )}
              </div>
            );
          })}
        </div>
      </Panel>
    </div>
  );
}
