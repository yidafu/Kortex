// 搭建向导页签（R14-j：步骤条硬锁的序列引导运行形态——行动清单 + 当前步聚焦卡；
// 达标判据「当前就绪」口径由 session.ts 推导；⑤ 走完进入发布序列落回自由模式）。
import { Button, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import type { DerivedStep, StepKey } from "../session";

const styles = stylex.create({
  list: { display: "flex", flexDirection: "column", gap: 8 },
  row: {
    alignItems: "center",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    gap: 12,
    justifyContent: "space-between",
    minHeight: 40,
    paddingInline: 12,
  },
  rowCurrent: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
  },
  rowLocked: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    opacity: 0.6,
  },
  rowPlain: { borderColor: "var(--kx-border)" },
  name: { alignItems: "center", display: "flex", gap: 8, fontSize: 13 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
  focusHint: { color: "var(--kx-fg)", fontSize: 13, marginTop: 8 },
});

export interface WizardPanelProps {
  steps: readonly DerivedStep[];
  /** 向导当前聚焦步（第一个未达标步；全达标 = 发布就绪） */
  focusKey: StepKey;
  unlockedThrough: number;
  onOpenDesigner: () => void;
  onOpenTables: () => void;
  onOpenFormList: () => void;
  onFinish: () => void;
}

export function WizardPanel({
  steps,
  focusKey,
  unlockedThrough,
  onOpenDesigner,
  onOpenTables,
  onOpenFormList,
  onFinish,
}: WizardPanelProps) {
  const { t } = useTranslation();
  const focus = steps.find((step) => step.key === focusKey);
  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 16, minWidth: 0 }}>
      <Panel
        title={t("modeling.wizardFocus")}
        hint={focus?.hintKey !== undefined ? t(focus.hintKey) : undefined}
      >
        {focus !== undefined && (
          <>
            <div {...stylex.props(styles.focusHint)}>{t(focus.labelKey)}</div>
            {focus.key === "table" && (
              <div style={{ marginTop: 12 }}>
                <Button variant="primary" size="sm" onClick={onOpenTables}>
                  {t("modeling.wizardActionTables")}
                </Button>
              </div>
            )}
            {focus.key === "type" && (
              <div style={{ marginTop: 12 }}>
                <Button variant="primary" size="sm" onClick={onOpenFormList}>
                  {t("modeling.wizardActionFormList")}
                </Button>
              </div>
            )}
            {focus.key === "form" && (
              <div style={{ marginTop: 12 }}>
                <Button variant="primary" size="sm" onClick={onOpenDesigner}>
                  {t("modeling.wizardActionDesigner")}
                </Button>
              </div>
            )}
            {focus.key === "release" && (
              <div style={{ marginTop: 12 }}>
                <Button variant="primary" size="sm" onClick={onFinish}>
                  {t("modeling.wizardFinish")}
                </Button>
              </div>
            )}
          </>
        )}
      </Panel>
      <Panel title={t("modeling.wizardTitle")} hint={t("modeling.wizardLocked")}>
        <div {...stylex.props(styles.list)}>
          {steps.map((step, index) => {
            const locked = index > unlockedThrough;
            return (
              <div
                key={step.key}
                {...stylex.props(
                  styles.row,
                  step.key === focusKey && styles.rowCurrent,
                  locked && styles.rowLocked,
                  !locked && step.key !== focusKey && styles.rowPlain,
                )}
              >
                <span {...stylex.props(styles.name)}>
                  <span
                    aria-hidden="true"
                    style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}
                  >
                    {index + 1}
                  </span>
                  {t(step.labelKey)}
                  {step.hintKey !== undefined && !locked && (
                    <span {...stylex.props(styles.hint)}>· {t(step.hintKey)}</span>
                  )}
                </span>
                {step.state === "done" ? (
                  <Tag tone="success" dot>
                    {t("modeling.wizardCondOk")}
                  </Tag>
                ) : locked ? (
                  <Tag tone="muted">🔒</Tag>
                ) : (
                  <Tag tone="warning" dot>
                    {t("modeling.wizardCondTodo")}
                  </Tag>
                )}
              </div>
            );
          })}
        </div>
      </Panel>
    </div>
  );
}
