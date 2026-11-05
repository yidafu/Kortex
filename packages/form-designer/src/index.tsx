import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  root: {
    border: "1px dashed var(--kx-border)",
    borderRadius: 8,
    color: "var(--kx-fg-muted)",
    fontSize: 14,
    padding: 24,
  },
});

/** 设计器工作台占位（canvas / widget-panel / property-panel 随 M03 落码，权威 = tech M03） */
export function DesignerWorkbench() {
  return <div {...stylex.props(styles.root)}>表单设计器工作台（脚手架占位——随 M03 表单域落码）</div>;
}
