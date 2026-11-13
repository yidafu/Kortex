// 弹窗基线（UI 规范 §1.6 浮层档：圆角 12 + 浮层阴影 + 遮罩；§5 禁则——弹窗只承载临时任务；
// 行为原语 = Radix Dialog，视觉层 StyleX + token——§8）。
import { Dialog as RadixDialog } from "radix-ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

// 遮罩色未单设 token（§1 双轨边界）——承稿面遮罩值 rgba(15,23,42,.4)，随本文修订批决定是否补 token
const styles = stylex.create({
  overlay: {
    backgroundColor: "rgba(15, 23, 42, 0.4)",
    inset: 0,
    position: "fixed",
    zIndex: 100,
  },
  content: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 12,
    boxShadow: "var(--kx-shadow-pop)",
    color: "var(--kx-fg)",
    display: "flex",
    flexDirection: "column",
    left: "50%",
    maxHeight: "min(84vh, 860px)",
    maxWidth: "92vw",
    position: "fixed",
    top: "50%",
    transform: "translate(-50%, -50%)",
    width: 560,
    zIndex: 101,
    ":focusVisible": { outline: "none" },
  },
  header: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 8,
    justifyContent: "space-between",
    paddingBottom: 12,
    paddingInline: 16,
    paddingTop: 16,
  },
  title: {
    fontSize: 14,
    fontWeight: 600,
    margin: 0,
  },
  hint: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  close: {
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    fontSize: 14,
    height: 24,
    lineHeight: 1,
    padding: 0,
    width: 24,
    ":hover": { backgroundColor: "var(--kx-surface-2)", color: "var(--kx-fg)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 1 },
  },
  body: {
    minHeight: 0,
    overflowY: "auto",
    padding: 16,
  },
  footer: {
    alignItems: "center",
    borderTop: "1px solid var(--kx-border)",
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
    paddingBottom: 16,
    paddingInline: 16,
  },
});

export interface DialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  title: ReactNode;
  /** 标题右侧 12px muted 提示（表单 key / 版本号等上下文） */
  hint?: ReactNode;
  children: ReactNode;
  footer?: ReactNode;
  /** 内容区宽度（默认 560；宽表单/绑定编辑器可加宽） */
  width?: number;
}

export function Dialog({
  open,
  onOpenChange,
  title,
  hint,
  children,
  footer,
  width = 560,
}: DialogProps) {
  return (
    <RadixDialog.Root open={open} onOpenChange={onOpenChange}>
      <RadixDialog.Portal>
        <RadixDialog.Overlay {...stylex.props(styles.overlay)} />
        <RadixDialog.Content {...stylex.props(styles.content)} style={{ width }}>
          <div {...stylex.props(styles.header)}>
            <div style={{ display: "flex", alignItems: "baseline", gap: 8, minWidth: 0 }}>
              <RadixDialog.Title {...stylex.props(styles.title)}>{title}</RadixDialog.Title>
              {hint !== undefined && (
                <RadixDialog.Description {...stylex.props(styles.hint)}>
                  {hint}
                </RadixDialog.Description>
              )}
            </div>
            <RadixDialog.Close {...stylex.props(styles.close)} aria-label="关闭">
              ×
            </RadixDialog.Close>
          </div>
          <div {...stylex.props(styles.body)}>{children}</div>
          {footer !== undefined && <div {...stylex.props(styles.footer)}>{footer}</div>}
        </RadixDialog.Content>
      </RadixDialog.Portal>
    </RadixDialog.Root>
  );
}
