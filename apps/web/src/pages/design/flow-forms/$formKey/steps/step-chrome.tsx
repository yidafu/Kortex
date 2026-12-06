// 七步工作台步骤通用骨架件（视觉层收口——2026-12-02 页面实装优先级裁定）。
// StepIntro = 步头（序号徽标 + 标题 + 说明 + 右侧动作/就绪态）；ReadinessCard = 右栏「本步达标」卡
// （readiness 单步 + 步内派生检查项）；Rail* = 左右栏资产行/键值行的统一密度。
// 只做呈现，不承载数据推导——步内检查项由各步计算后传入。
import { ListRow, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";

const styles = stylex.create({
  intro: {
    alignItems: "flex-start",
    display: "flex",
    gap: 12,
    minWidth: 0,
  },
  stepNo: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-primary)",
    display: "inline-flex",
    flexShrink: 0,
    fontSize: 13,
    fontWeight: 700,
    height: 30,
    justifyContent: "center",
    marginTop: 1,
    width: 30,
  },
  introBody: { display: "flex", flexDirection: "column", gap: 3, minWidth: 0 },
  eyebrow: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    letterSpacing: "0.06em",
    textTransform: "uppercase",
  },
  title: { fontSize: 18, fontWeight: 600, lineHeight: 1.3, margin: 0 },
  desc: { color: "var(--kx-fg-muted)", fontSize: 12.5, lineHeight: 1.65, margin: 0 },
  actions: { alignItems: "center", display: "flex", flexShrink: 0, gap: 8 },
  spacer: { flex: 1 },
  checkRow: {
    alignItems: "flex-start",
    borderBottom: "1px dashed var(--kx-border)",
    display: "flex",
    gap: 8,
    padding: "7px 0",
    ":last-child": { borderBottomStyle: "none" },
  },
  checkIcon: {
    alignItems: "center",
    borderRadius: 999,
    display: "inline-flex",
    flexShrink: 0,
    fontSize: 10,
    fontWeight: 700,
    height: 16,
    justifyContent: "center",
    marginTop: 1,
    width: 16,
  },
  checkOk: { backgroundColor: "var(--kx-success-soft)", color: "var(--kx-success)" },
  checkBad: { backgroundColor: "var(--kx-danger-soft)", color: "var(--kx-danger)" },
  checkWarn: { backgroundColor: "var(--kx-warning-soft)", color: "var(--kx-warning)" },
  checkText: { display: "flex", flexDirection: "column", gap: 1, minWidth: 0 },
  checkLabel: { fontSize: 12.5, lineHeight: 1.5 },
  checkHint: { color: "var(--kx-fg-muted)", fontSize: 11.5, lineHeight: 1.5 },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 11.5,
    lineHeight: 1.6,
    marginTop: 4,
    padding: "7px 9px",
  },
  readyRow: { alignItems: "center", display: "flex", gap: 6 },
  kvRow: {
    alignItems: "flex-start",
    display: "flex",
    fontSize: 12.5,
    gap: 10,
    justifyContent: "space-between",
    lineHeight: 1.55,
    padding: "4px 0",
  },
  kvLabel: { color: "var(--kx-fg-muted)", flexShrink: 0 },
  kvValue: { minWidth: 0, textAlign: "right", wordBreak: "break-word" },
  railMain: { display: "flex", flexDirection: "column", gap: 2, minWidth: 0 },
  railTitle: { overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" },
  railSub: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  railMeta: { alignItems: "center", display: "flex", flexShrink: 0, gap: 4 },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12, padding: "10px 0" },
});

export type CheckState = "ok" | "bad" | "warn";

export interface StepCheck {
  label: string;
  state: CheckState;
  hint?: string;
}

/** 步头：序号 + 标题 + 说明 + 右侧动作（视觉基线统一，各步不再手写标题排版） */
export function StepIntro({
  step,
  title,
  description,
  actions,
}: {
  step: number;
  title: string;
  description?: string;
  actions?: ReactNode;
}) {
  return (
    <div {...stylex.props(styles.intro)}>
      <span {...stylex.props(styles.stepNo)}>{step}</span>
      <div {...stylex.props(styles.introBody)}>
        <span {...stylex.props(styles.eyebrow)}>{`STEP ${step} / 7`}</span>
        <h2 {...stylex.props(styles.title)}>{title}</h2>
        {description !== undefined && description !== "" && (
          <p {...stylex.props(styles.desc)}>{description}</p>
        )}
      </div>
      <div {...stylex.props(styles.spacer)} />
      {actions !== undefined && <div {...stylex.props(styles.actions)}>{actions}</div>}
    </div>
  );
}

/** 右栏「本步达标」卡：readiness 单步态 + 步内派生检查项（绿=满足 / 红=未满足 / 黄=提醒） */
export function ReadinessCard({
  ready,
  reason,
  checks = [],
  note,
}: {
  ready: boolean;
  reason: string;
  checks?: readonly StepCheck[];
  note?: string;
}) {
  const { t } = useTranslation();
  // 服务端 readiness 为权威；本地派生检查出现 bad 时降级「待完成」——避免头行已满足而检查项飘红的矛盾呈现
  const effectiveReady = ready && checks.every((check) => check.state !== "bad");
  return (
    <Panel
      title={t("flowForms.srTitle")}
      hint={t("flowForms.srHint")}
      actions={
        <Tag tone={effectiveReady ? "success" : "warning"} dot>
          {effectiveReady ? t("flowForms.srReady") : t("flowForms.srBlocked")}
        </Tag>
      }
    >
      {!ready && reason !== "" && (
        <div {...stylex.props(styles.note)}>{t("flowForms.stepNotReady", { reason })}</div>
      )}
      {checks.length === 0 ? (
        <div {...stylex.props(styles.readyRow)}>
          <span
            aria-hidden="true"
            {...stylex.props(styles.checkIcon, effectiveReady ? styles.checkOk : styles.checkBad)}
          >
            {effectiveReady ? "✓" : "!"}
          </span>
          <span>{effectiveReady ? t("flowForms.srAllDone") : t("flowForms.srPending")}</span>
        </div>
      ) : (
        checks.map((check) => (
          <div key={check.label} {...stylex.props(styles.checkRow)}>
            <span
              aria-hidden="true"
              {...stylex.props(
                styles.checkIcon,
                check.state === "ok"
                  ? styles.checkOk
                  : check.state === "warn"
                    ? styles.checkWarn
                    : styles.checkBad,
              )}
            >
              {check.state === "ok" ? "✓" : check.state === "warn" ? "!" : "×"}
            </span>
            <span {...stylex.props(styles.checkText)}>
              <span {...stylex.props(styles.checkLabel)}>{check.label}</span>
              {check.hint !== undefined && (
                <span {...stylex.props(styles.checkHint)}>{check.hint}</span>
              )}
            </span>
          </div>
        ))
      )}
      {note !== undefined && note !== "" && <div {...stylex.props(styles.note)}>{note}</div>}
    </Panel>
  );
}

/** 右栏键值行（表详情 / 字段属性 / 节点属性共用） */
export function KvRow({ label, value }: { label: ReactNode; value: ReactNode }) {
  return (
    <div {...stylex.props(styles.kvRow)}>
      <span {...stylex.props(styles.kvLabel)}>{label}</span>
      <span {...stylex.props(styles.kvValue)}>{value}</span>
    </div>
  );
}

/** 左栏资产行（表 / 节点 / 块共用；两行密度 + 右侧 meta 槽） */
export function RailRow({
  title,
  sub,
  meta,
  active = false,
  onClick,
}: {
  title: ReactNode;
  sub?: ReactNode;
  meta?: ReactNode;
  active?: boolean;
  onClick?: () => void;
}) {
  return (
    <ListRow selected={active} onClick={onClick}>
      <span {...stylex.props(styles.railMain)}>
        <span {...stylex.props(styles.railTitle)}>{title}</span>
        {sub !== undefined && <span {...stylex.props(styles.railSub)}>{sub}</span>}
      </span>
      <span {...stylex.props(styles.railMeta)}>{meta}</span>
    </ListRow>
  );
}

export function RailEmpty({ text }: { text: string }) {
  return <div {...stylex.props(styles.empty)}>{text}</div>;
}
