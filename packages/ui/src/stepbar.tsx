// 建模步骤条（R14 业务建模工作台旅程脊柱——UI 规范 §7 stepbar 组件 + 表单设计器核心设计 §2-11-1/§2-11-4）。
// 三形态同源：完整条（工作台中区顶部，五态 done/current/todo/blocked/warn，warn 可与 done 叠加）/
// 迷你态（画布会话上下文条内五 chip 位置指示）/ 硬锁向导形（mode="wizard"：未解锁步 locked 渲染，
// 组件同源仅态集收敛）。blocked 步点击语义（依赖提示 + 深链依赖面）由调用方处理——本组件只上报点击。
import * as stylex from "@stylexjs/stylex";

export type StepbarState = "done" | "current" | "todo" | "blocked" | "warn";

export interface StepbarStep {
  key: string;
  label: string;
  state: StepbarState;
  /** 跨域预检命中角标（可与 done 叠加——§2-11-1；一期恒缺省） */
  warn?: boolean;
  /** blocked 依赖提示文案（title/aria 供读） */
  blockedHint?: string;
}

const styles = stylex.create({
  bar: {
    alignItems: "center",
    display: "flex",
    gap: 4,
    maxHeight: 40,
    minHeight: 32,
    minWidth: 0,
    overflowX: "auto",
  },
  item: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    cursor: "pointer",
    display: "inline-flex",
    flexShrink: 0,
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 6,
    padding: "3px 8px",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 1 },
  },
  label: {
    color: "var(--kx-fg)",
    whiteSpace: "nowrap",
  },
  labelMuted: { color: "var(--kx-fg-muted)" },
  labelCurrent: {
    color: "var(--kx-primary)",
    fontWeight: 600,
  },
  labelDone: { color: "var(--kx-fg)" },
  labelBlocked: { color: "var(--kx-danger)" },
  labelWarn: { color: "var(--kx-warning)" },
  locked: {
    cursor: "default",
    opacity: 0.6,
    ":hover": { backgroundColor: "transparent" },
  },
  connector: {
    backgroundColor: "var(--kx-border)",
    display: "inline-block",
    flexShrink: 0,
    height: 1,
    width: 16,
  },
  stateIcon: {
    alignItems: "center",
    display: "inline-flex",
    flexShrink: 0,
    height: 16,
    justifyContent: "center",
    width: 16,
  },
  warnBadge: {
    color: "var(--kx-warning)",
    fontSize: 12,
    lineHeight: 1,
    marginLeft: -2,
  },
  stepIndex: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  // ---- 迷你态（§7：五 chip + › 分隔；高 38 会话上下文条内） ----
  mini: {
    alignItems: "center",
    display: "flex",
    gap: 6,
    minWidth: 0,
  },
  chip: {
    alignItems: "center",
    display: "inline-flex",
    flexShrink: 0,
    fontSize: 12,
    gap: 3,
    whiteSpace: "nowrap",
  },
  chipCurrent: { fontWeight: 600 },
  chipLocked: { opacity: 0.6 },
  chipSep: {
    color: "var(--kx-fg-muted)",
    flexShrink: 0,
    fontSize: 12,
  },
});

// ---- 内联状态图标（§1.5 图标名目承 lucide 语义；一期内联 SVG 不引依赖——最小图标集） ----
const iconProps = (view: number) => ({
  "aria-hidden": true as const,
  fill: "none",
  height: view,
  stroke: "currentColor",
  strokeLinecap: "round" as const,
  strokeLinejoin: "round" as const,
  strokeWidth: 2,
  viewBox: "0 0 24 24",
  width: view,
});

function DoneIcon() {
  return (
    <svg {...iconProps(14)} stroke="var(--kx-success)">
      <path d="M20 6 9 17l-5-5" />
    </svg>
  );
}

function CurrentIcon() {
  return (
    <svg {...iconProps(14)}>
      <circle cx="12" cy="12" fill="var(--kx-primary)" r="5" stroke="none" />
    </svg>
  );
}

function TodoIcon() {
  return (
    <svg {...iconProps(14)} stroke="var(--kx-fg-muted)">
      <circle cx="12" cy="12" r="8" />
    </svg>
  );
}

function BlockedIcon() {
  return (
    <svg {...iconProps(14)} stroke="var(--kx-danger)">
      <circle cx="12" cy="12" r="9" />
      <path d="m5.6 5.6 12.8 12.8" />
    </svg>
  );
}

function WarnIcon() {
  return (
    <svg {...iconProps(14)} stroke="var(--kx-warning)">
      <path d="M10.3 3.8 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.8a2 2 0 0 0-3.4 0Z" />
      <path d="M12 9v4" />
      <path d="M12 17h.01" />
    </svg>
  );
}

function LockIcon() {
  return (
    <svg {...iconProps(14)} stroke="var(--kx-fg-muted)">
      <rect height="10" rx="2" width="16" x="4" y="11" />
      <path d="M8 11V7a4 4 0 0 1 8 0v4" />
    </svg>
  );
}

function stateIcon(state: StepbarState) {
  switch (state) {
    case "done":
      return <DoneIcon />;
    case "current":
      return <CurrentIcon />;
    case "blocked":
      return <BlockedIcon />;
    case "warn":
      return <WarnIcon />;
    default:
      return <TodoIcon />;
  }
}

const stateLabelStyle = {
  done: styles.labelDone,
  current: styles.labelCurrent,
  todo: styles.labelMuted,
  blocked: styles.labelBlocked,
  warn: styles.labelWarn,
} as const;

export interface StepbarProps {
  steps: readonly StepbarStep[];
  /** 硬锁向导模式（R14-j）：index > unlockedThrough 的步渲染 locked（lock 图标 + 禁点 + 降不透明度） */
  mode?: "free" | "wizard";
  /** 向导已解锁到的步 index（含）；默认 -1 = 仅第 0 步解锁 */
  unlockedThrough?: number;
  /** 步点击（blocked 依赖提示 / 正常导航；locked 步不上报） */
  onStepClick?: (step: StepbarStep, index: number) => void;
  ariaLabel?: string;
}

/** 完整步骤条（工作台中区顶部；自由模式五态 / 向导模式 done·current·locked） */
export function Stepbar({
  steps,
  mode = "free",
  unlockedThrough = -1,
  onStepClick,
  ariaLabel = "建模步骤",
}: StepbarProps) {
  return (
    <nav aria-label={ariaLabel} {...stylex.props(styles.bar)}>
      {steps.map((step, index) => {
        const locked = mode === "wizard" && index > unlockedThrough;
        return (
          <span
            key={step.key}
            style={{ display: "inline-flex", alignItems: "center", gap: 4, minWidth: 0 }}
          >
            {index > 0 && <span aria-hidden="true" {...stylex.props(styles.connector)} />}
            <button
              type="button"
              disabled={locked}
              aria-disabled={locked || undefined}
              title={locked ? "先完成当前步" : step.blockedHint}
              onClick={() => {
                if (!locked) onStepClick?.(step, index);
              }}
              {...stylex.props(styles.item, locked && styles.locked)}
            >
              <span aria-hidden="true" {...stylex.props(styles.stateIcon)}>
                {locked ? <LockIcon /> : stateIcon(step.state)}
              </span>
              <span style={{ display: "inline-flex", alignItems: "baseline", gap: 3 }}>
                <span aria-hidden="true" {...stylex.props(styles.stepIndex)}>
                  {index + 1}
                </span>
                <span
                  {...stylex.props(
                    styles.label,
                    // 硬锁向导：locked 步统一 muted（lock 图标 + 降不透明度）——底层资产态（blocked 等）
                    // 不再透传文字色，防「未解锁」误渲染成 danger 红过载（UI 规范 §7 R14-j locked 口径）
                    locked ? styles.labelMuted : stateLabelStyle[step.state],
                  )}
                >
                  {step.label}
                </span>
              </span>
              {step.warn === true && !locked && (
                <span aria-label="存在跨域预警" {...stylex.props(styles.warnBadge)}>
                  ⚠
                </span>
              )}
            </button>
          </span>
        );
      })}
    </nav>
  );
}

export interface StepbarMiniProps {
  steps: readonly StepbarStep[];
  /** 迷你态 current 高亮步 key（跟随画布所在步——§2-11-1） */
  currentKey: string;
  /** 向导形（R14-j）：后续未解锁 chip 渲染锁定形 + warn 角标收敛隐藏 */
  wizard?: boolean;
  unlockedThrough?: number;
  /** chip 点击（默认非交互——导航主权留工作台完整 stepbar） */
  onStepClick?: (step: StepbarStep, index: number) => void;
}

/** 迷你步骤条（画布会话上下文条内：五 chip 位置指示 + warn 角标；不做 blocked 深链——§7） */
export function StepbarMini({
  steps,
  currentKey,
  wizard = false,
  unlockedThrough = -1,
  onStepClick,
}: StepbarMiniProps) {
  return (
    <div aria-label="建模步骤（迷你）" role="navigation" {...stylex.props(styles.mini)}>
      {steps.map((step, index) => {
        const locked = wizard && index > unlockedThrough;
        const current = step.key === currentKey;
        return (
          <span
            key={step.key}
            style={{ display: "inline-flex", alignItems: "center", gap: 6, minWidth: 0 }}
          >
            {index > 0 && (
              <span aria-hidden="true" {...stylex.props(styles.chipSep)}>
                ›
              </span>
            )}
            <span
              title={locked ? "先完成当前步" : step.blockedHint}
              onClick={
                onStepClick !== undefined && !locked
                  ? () => {
                      onStepClick(step, index);
                    }
                  : undefined
              }
              {...stylex.props(
                styles.chip,
                current && styles.chipCurrent,
                locked && styles.chipLocked,
              )}
              style={{
                color: current ? "var(--kx-primary)" : "var(--kx-fg-muted)",
                cursor: onStepClick !== undefined && !locked ? "pointer" : "default",
                display: "inline-flex",
                alignItems: "center",
                gap: 3,
              }}
            >
              <span aria-hidden="true" {...stylex.props(styles.stateIcon)}>
                {locked ? <LockIcon /> : stateIcon(step.state)}
              </span>
              {step.label}
              {step.warn === true && !locked && (
                <span aria-hidden="true" {...stylex.props(styles.warnBadge)}>
                  ⚠
                </span>
              )}
            </span>
          </span>
        );
      })}
    </div>
  );
}
