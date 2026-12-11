/** 属性卡共用读取 / 收敛助手（节点卡与高级卡同源——attrOf / compact 只有一份实现） */

/** 读取 moddle 扩展属性（字符串归一：数字与布尔转 string 回显，缺省 = 空串） */
export function attrOf(ext: object | undefined, key: string): string {
  const value = (ext as Record<string, unknown> | undefined)?.[key];
  if (typeof value === "string") return value;
  if (typeof value === "number" || typeof value === "boolean") return String(value);
  return "";
}

/** 仅保留非空属性（空串属性不落 XML——保持草稿面干净） */
export function compact(
  attrs: Record<string, string | number | boolean>,
): Record<string, string | number | boolean> {
  return Object.fromEntries(
    Object.entries(attrs).filter(([, v]) => v !== "" && v !== null && v !== undefined),
  );
}

/** CSV 分段（逐段 trim；空串按单段处理——空段判定另走 hasBlankCsvSegment） */
export function splitCsv(raw: string): string[] {
  return raw.split(",").map((part) => part.trim());
}

/** 是否含空段（连续逗号 / 首尾逗号——发布期 SUBSET_ATTR_VALUE 会拦） */
export function hasBlankCsvSegment(raw: string): boolean {
  return splitCsv(raw).some((part) => part === "");
}
