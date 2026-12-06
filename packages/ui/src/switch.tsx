// 开关基线（UI 规范 §7 表单控件档；行为原语 = Radix Switch，视觉层 StyleX + token——§8）。
// 其余原生属性全透传（data-* 等）。
import { Switch as RadixSwitch } from "radix-ui";
import type { ComponentProps } from "react";
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  root: {
    alignItems: "center",
    backgroundColor: "var(--kx-border-2)",
    borderStyle: "none",
    borderRadius: "999px",
    cursor: "pointer",
    display: "inline-flex",
    height: 16,
    padding: 2,
    position: "relative",
    transition: "background-color .12s ease",
    width: 30,
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
    ":disabled": { cursor: "default", opacity: 0.55 },
  },
  checked: {
    backgroundColor: "var(--kx-primary)",
  },
  thumb: {
    backgroundColor: "var(--kx-surface)",
    borderRadius: "999px",
    boxShadow: "0 1px 2px rgba(16, 24, 40, 0.2)",
    display: "block",
    height: 12,
    transform: "translateX(0)",
    transition: "transform .12s ease",
    width: 12,
  },
  thumbChecked: {
    transform: "translateX(14px)",
  },
});

export interface SwitchProps extends Omit<
  ComponentProps<typeof RadixSwitch.Root>,
  "checked" | "onCheckedChange" | "aria-label" | "children" | "onChange"
> {
  checked: boolean;
  onChange: (checked: boolean) => void;
  disabled?: boolean;
  ariaLabel?: string;
}

export function Switch({ checked, onChange, disabled = false, ariaLabel, ...rest }: SwitchProps) {
  return (
    <RadixSwitch.Root
      checked={checked}
      onCheckedChange={(next) => {
        onChange(next);
      }}
      disabled={disabled}
      aria-label={ariaLabel}
      {...rest}
      {...stylex.props(styles.root, checked && styles.checked)}
    >
      <RadixSwitch.Thumb {...stylex.props(styles.thumb, checked && styles.thumbChecked)} />
    </RadixSwitch.Root>
  );
}
