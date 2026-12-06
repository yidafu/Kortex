// 文字链接基线（UI 规范 §7：主色 + 下划线，hover = deep 档）——原生 <a> 的 UA 默认蓝与主题分叉，
// 站内文字链接一律经此承载；路由跳转钮（非导航语义）走 LinkButton。原生属性全透传。
import * as stylex from "@stylexjs/stylex";
import type { AnchorHTMLAttributes, CSSProperties } from "react";
import { joinClassName } from "./class-name";

const styles = stylex.create({
  base: {
    color: "var(--kx-primary)",
    textDecoration: "underline",
    textUnderlineOffset: 2,
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: 2 },
    ":hover": { color: "var(--kx-primary-deep)" },
  },
  muted: {
    color: "var(--kx-fg-muted)",
    ":hover": { color: "var(--kx-fg)" },
  },
  mono: { fontFamily: "var(--kx-font-mono)" },
});

export interface LinkProps extends Omit<AnchorHTMLAttributes<HTMLAnchorElement>, "style"> {
  href: string;
  tone?: "primary" | "muted";
  /** 键名 / 代码记号文案（§1.4 mono） */
  mono?: boolean;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
}

export function Link({ tone = "primary", mono = false, style, className, ...rest }: LinkProps) {
  return (
    <a
      {...rest}
      className={joinClassName(
        stylex.props(styles.base, tone === "muted" && styles.muted, mono && styles.mono).className,
        className,
      )}
      style={style}
    />
  );
}
