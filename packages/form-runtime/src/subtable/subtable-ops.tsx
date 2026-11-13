/**
 * 子表编辑器的行操作条（subtable 默认组件拆分）：增行 / CSV 导入入口与导入
 * 错误提示。导入解析在行管线（useSubtableRows.importFile），本条只承载入口
 * 与隐藏 file input；无可用操作时不渲染。
 */

import { useRef } from "react";
import { message } from "../messages";

/** 行操作条属性（增行回调与导入文件回调由父级行管线提供） */
export function SubtableOps(props: {
  canAdd: boolean;
  canImport: boolean;
  importError: string | null;
  onAdd: () => void;
  onFile: (file: File) => void;
}) {
  const { canAdd, canImport, importError, onAdd, onFile } = props;
  const fileRef = useRef<HTMLInputElement>(null);
  if (!canAdd && !canImport) return null;
  return (
    <div data-kx-subtable-ops="">
      {canAdd && (
        <button type="button" onClick={onAdd}>
          {message("formRuntime.addRow")}
        </button>
      )}
      {canImport && (
        <button type="button" onClick={() => fileRef.current?.click()}>
          {message("formRuntime.importRows")}
        </button>
      )}
      <input
        ref={fileRef}
        type="file"
        accept=".csv,text/csv"
        aria-label={message("formRuntime.importRows")}
        style={{ display: "none" }}
        onChange={(event) => {
          const file = event.currentTarget.files?.[0];
          event.currentTarget.value = "";
          if (file) onFile(file);
        }}
      />
      {importError && (
        <span role="alert" data-kx-import-error="">
          {importError}
        </span>
      )}
    </div>
  );
}
