/**
 * 子表行导入解析（F-M05-02-02 最小行导入，纯函数）：CSV 文本 → 行集。表头按
 * 列键或列标签匹配子表字段定义（首个命中生效，重复表头取先）；值域不做 dataType
 * 强校验（提交侧 normalizeValue/服务端字段校验权威），仅做基础清洗。平台通用
 * Excel 上传通道（M07 §4.10 批量导入，P1）落码前以本通道兜底。
 */

import type { FormFieldDef } from "../contract/schema";

/** 子表行 = 列键 → 值的平铺对象（行身份键 rowId 缺省 = 新增行——行约定） */
export type ImportedRow = Record<string, unknown>;

/**
 * 解析 CSV 文本为二维行（首行 = 表头）：RFC 4180 子集——双引号包裹与 `""` 转义、
 * 逗号分隔、单记录行换行；空行跳过。BOM 容错剥离。
 */
export function parseCsvRows(text: string): string[][] {
  const rows: string[][] = [];
  let row: string[] = [];
  let field = "";
  let inQuotes = false;
  let i = 0;
  const source = text.replace(/^\uFEFF/, "");
  const pushField = () => {
    row.push(field);
    field = "";
  };
  const pushRow = () => {
    pushField();
    // 整行全空跳过
    if (row.some((cell) => cell.trim() !== "")) rows.push(row);
    row = [];
  };
  while (i < source.length) {
    const ch = source[i];
    if (inQuotes) {
      if (ch === '"') {
        if (source[i + 1] === '"') {
          field += '"';
          i += 2;
          continue;
        }
        inQuotes = false;
        i += 1;
        continue;
      }
      field += ch;
      i += 1;
      continue;
    }
    if (ch === '"') {
      inQuotes = true;
      i += 1;
      continue;
    }
    if (ch === ",") {
      pushField();
      i += 1;
      continue;
    }
    if (ch === "\n" || ch === "\r") {
      if (ch === "\r" && source[i + 1] === "\n") i += 1;
      pushRow();
      i += 1;
      continue;
    }
    field += ch;
    i += 1;
  }
  // 末行无换行收尾（文件以数据结尾）
  if (field !== "" || row.length > 0) pushRow();
  return rows;
}

/** 表头 → 列键映射（列键直配优先，列标签兜底；重复表头取先） */
export function headerKeyMap(
  headers: readonly string[],
  children: readonly FormFieldDef[],
): (string | null)[] {
  return headers.map((header) => {
    const name = header.trim();
    if (name === "") return null;
    if (children.some((child) => child.key === name)) return name;
    const byLabel = children.find((child) => child.label.trim() === name);
    return byLabel?.key ?? null;
  });
}

/** CSV 行集 → 子表行集（未映射列忽略；空单元格不出线——线契约拒 null 同口径） */
export function mapImportRows(table: string[][], children: readonly FormFieldDef[]): ImportedRow[] {
  const [headers = [], ...records] = table;
  if (records.length === 0) return [];
  const keys = headerKeyMap(headers, children);
  const out: ImportedRow[] = [];
  for (const record of records) {
    const row: ImportedRow = {};
    keys.forEach((key, index) => {
      const value = record[index]?.trim() ?? "";
      if (key === null || value === "") return;
      row[key] = value;
    });
    if (Object.keys(row).length > 0) out.push(row);
  }
  return out;
}
