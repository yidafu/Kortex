/**
 * stylex 类与外部 className 合并——stylex.props 展开后再写 className 会整体覆盖
 * （同名属性后者胜，原子类全丢）；透传 className 的组件一律经此拼接。
 */
export function joinClassName(
  ...parts: ReadonlyArray<string | false | null | undefined>
): string | undefined {
  const joined = parts
    .filter((part): part is string => typeof part === "string" && part !== "")
    .join(" ");
  return joined === "" ? undefined : joined;
}
