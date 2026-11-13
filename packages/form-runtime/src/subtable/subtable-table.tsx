/**
 * 子表编辑器的表格体（subtable 默认组件拆分）：表头/行渲染与空态分支——
 * 列清单经父级状态镜像过滤（hidden 列整列不渲染），行单元格经渲染器注入的
 * renderCell 通道复用同一 widget 映射与降级链；主记录列仅已存在行可设
 * （新行无服务端 id 供 writeCascade 寻址）。headless 语义表格（零样式）。
 */

import type { ReactNode } from "react";
import { message } from "../messages";
import type { FormFieldDef } from "../contract/schema";
import type { SubtableCellProps } from "../contract/widget-contract";
import { newRowKey } from "./row-key";
import { PRIMARY_ROW_FLAG } from "./row-identity";
import type { SubRow } from "./subtable-rows";

/** 渲染器注入的子表单元格通道（useWidgetRuntime.renderCell 同型） */
type WidgetCellRenderer = (props: SubtableCellProps) => ReactNode;

/** 表格体属性（行集与开关由父级 SubtableWidget 传入，行操作回调回到行管线） */
export function SubtableTable(props: {
  columns: FormFieldDef[];
  visibleChildren: FormFieldDef[];
  rows: SubRow[];
  rowKeys: string[];
  disabled: boolean;
  readOnly: boolean;
  fieldKey: string;
  renderCell?: WidgetCellRenderer;
  canPrimary: boolean;
  canDelete: boolean;
  onPatch: (index: number, key: string, next: unknown) => void;
  onMarkPrimary: (index: number) => void;
  onDelete: (index: number) => void;
}) {
  const {
    columns,
    visibleChildren,
    rows,
    rowKeys,
    disabled,
    readOnly,
    fieldKey,
    renderCell,
    canPrimary,
    canDelete,
    onPatch,
    onMarkPrimary,
    onDelete,
  } = props;
  if (columns.length === 0) {
    return <div data-kx-empty="columns">{message("formRuntime.subtableNoColumns")}</div>;
  }
  if (rows.length === 0 && visibleChildren.length === 0) return null;
  if (rows.length === 0) {
    return <div data-kx-empty="rows">{message("formRuntime.subtableNoRows")}</div>;
  }
  return (
    <table data-kx-widget="table-editor">
      <thead>
        <tr>
          {visibleChildren.map((child) => (
            <th key={child.key} scope="col">
              {child.label}
            </th>
          ))}
          {canPrimary && <th aria-label={message("formRuntime.primaryColumnAria")} scope="col" />}
          {canDelete && <th aria-label={message("formRuntime.rowActionsAria")} scope="col" />}
        </tr>
      </thead>
      <tbody>
        {rows.map((row, index) => (
          <tr key={rowKeys[index] ?? newRowKey()}>
            {visibleChildren.map((child) => (
              <td key={child.key}>
                {renderCell?.({
                  field: child,
                  value: row[child.key],
                  disabled,
                  readOnly: readOnly || child.readonly === true,
                  fieldPath: `${fieldKey}.${child.key}`,
                  onChange: (next) => onPatch(index, child.key, next),
                  onBlur: () => undefined,
                })}
              </td>
            ))}
            {canPrimary && (
              <td>
                {row[PRIMARY_ROW_FLAG] === true ? (
                  <span data-kx-primary="current">{message("formRuntime.primaryRowTag")}</span>
                ) : row.rowId == null ? null : (
                  <button type="button" onClick={() => onMarkPrimary(index)}>
                    {message("formRuntime.setPrimaryRow")}
                  </button>
                )}
              </td>
            )}
            {canDelete && (
              <td>
                <button type="button" onClick={() => onDelete(index)}>
                  {message("common.delete")}
                </button>
              </td>
            )}
          </tr>
        ))}
      </tbody>
    </table>
  );
}
