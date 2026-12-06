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

export function canvasContainerClass(
  className: string | undefined,
  shellClassName?: string,
): string {
  // shellClassName（stylex 尺寸壳）必须并入：JSX 里展开 stylex.props 后再写显式 className
  // 是同名属性后者胜——不合并则 flexGrow/flexBasis 全丢，画布塌成 djs 内容宽（300px）
  return [shellClassName, "kx-bpmn", className].filter(Boolean).join(" ");
}
