/**
 * 子表行状态管线（subtable 默认组件的行数据侧）：行值归一、行键锁步（仅 React key，
 * 不进 onChange 载荷）、增/删/改/主记录标记与 CSV 最小导入（F-M05-02-02）。
 * 行数不齐时渲染期对齐一次并落 state（React 认可的 render-phase adjust，长度守卫幂等；
 * 不用 ref——渲染期读写 ref.current 违反 React Compiler refs 规则）。
 */

import { useState } from "react";
import { message } from "../messages";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { mapImportRows, parseCsvRows } from "./subtable-import";
import { newRowKey, reconcileRowKeys } from "./row-key";
import { PRIMARY_ROW_FLAG } from "./row-identity";

export type SubRow = Record<string, unknown>;

export function useSubtableRows(
  ctx: WidgetRenderContext,
  children: WidgetRenderContext["field"]["children"],
): {
  rows: SubRow[];
  rowKeys: string[];
  addRow: () => void;
  deleteRow: (index: number) => void;
  patchRow: (index: number, key: string, next: unknown) => void;
  markPrimary: (index: number) => void;
  importFile: (file: File) => Promise<void>;
  importError: string | null;
} {
  const { value, onChange } = ctx;
  const rows: SubRow[] = Array.isArray(value) ? (value as SubRow[]) : [];
  const [rowKeys, setRowKeys] = useState<string[]>([]);
  const alignedKeys =
    rowKeys.length === rows.length ? rowKeys : reconcileRowKeys(rowKeys, rows.length);
  if (alignedKeys !== rowKeys) setRowKeys(alignedKeys);
  const [importError, setImportError] = useState<string | null>(null);

  const addRow = () => {
    const k = newRowKey();
    setRowKeys((prev) => [...prev, k]);
    onChange([...rows, {}]);
  };
  const deleteRow = (index: number) => {
    setRowKeys((prev) => prev.filter((_, i) => i !== index));
    onChange(rows.filter((_, i) => i !== index));
  };
  const patchRow = (index: number, key: string, next: unknown) =>
    onChange(rows.map((row, i) => (i === index ? { ...row, [key]: next } : row)));

  /** 主记录切换：独占标记（先清旧后置新与 writeCascade 同一语义，行集内即时可见） */
  const markPrimary = (index: number) =>
    onChange(rows.map((row, i) => ({ ...row, [PRIMARY_ROW_FLAG]: i === index })));

  const importFile = async (file: File) => {
    try {
      const table = parseCsvRows(await file.text());
      const imported = mapImportRows(table, children ?? []);
      if (imported.length === 0) {
        setImportError(message("formRuntime.importNoRows"));
        return;
      }
      setImportError(null);
      {
        const ks = imported.map(() => newRowKey());
        setRowKeys((prev) => [...prev, ...ks]);
      }
      onChange([...rows, ...imported]);
    } catch {
      setImportError(message("formRuntime.importFailed"));
    }
  };

  return {
    rows,
    rowKeys: alignedKeys,
    addRow,
    deleteRow,
    patchRow,
    markPrimary,
    importFile,
    importError,
  };
}
