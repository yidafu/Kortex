import * as stylex from "@stylexjs/stylex";

/** 容器类合成：kx-bpmn 主题语义域（theme.css / KortexRenderer 取色锚）+ stylex 尺寸壳 + 宿主 className
 * （BpmnModeler/BpmnViewer 共用；覆盖层定位锚 position:relative 语义类兜底 + stylex 双落） */
export const canvasShellStyles = stylex.create({
  base: {
    position: "relative",
    display: "flex",
    flexDirection: "column",
    flexGrow: 1,
    flexShrink: 1,
    flexBasis: "0%",
    minHeight: 0,
    minWidth: 0,
  },
});

export function canvasContainerClass(className: string | undefined): string {
  return `kx-bpmn${className ? ` ${className}` : ""}`;
}
