/**
 * 子表编辑器的行操作条（subtable 默认组件拆分）：增行 / CSV 导入入口与导入
 * 错误提示。导入解析在行管线（useSubtableRows.importFile），本条只承载入口
 * 与隐藏的文件选择位；无可用操作时不渲染。
 */

import * as stylex from "@stylexjs/stylex";
import { Button, Input } from "@kortex/ui";
import { useRef } from "react";
import { message } from "../messages";
import { widgetStyles } from "../widgets/widget-layout";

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
    <div data-kx-subtable-ops="" {...stylex.props(widgetStyles.subtableOps)}>
      {canAdd && (
        <Button size="sm" onClick={onAdd}>
          {message("formRuntime.addRow")}
        </Button>
      )}
      {canImport && (
        <Button size="sm" onClick={() => fileRef.current?.click()}>
          {message("formRuntime.importRows")}
        </Button>
      )}
      <Input
        ref={fileRef}
        type="file"
        accept=".csv,text/csv"
        ariaLabel={message("formRuntime.importRows")}
        value=""
        className={stylex.props(widgetStyles.hidden).className}
        onChange={() => {
          const file = fileRef.current?.files?.[0];
          if (fileRef.current) fileRef.current.value = "";
          if (file) onFile(file);
        }}
      />
      {importError && (
        <span role="alert" data-kx-import-error="" {...stylex.props(widgetStyles.error)}>
          {importError}
        </span>
      )}
    </div>
  );
}
