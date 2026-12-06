/**
 * 子表编辑器（subtable 默认组件）：行数据 = 子字段管线逐格渲染（经渲染器
 * 注入的 renderCell 通道复用同一 widget 映射与降级链）；行操作开关受
 * nodeContext.rowOperations 逐级约束（M05：增/删/改/导入/主记录切换逐级独立）。
 * 导入 = 最小行导入（F-M05-02-02：CSV 解析纯函数，平台通用 Excel 上传通道 P1 落码
 * 前兜底）；主记录切换（F-M05-02-04）= 行级 isPrimary 标记，提交集构造换写包级
 * rowOperations 目标行（writeCascade 既有校验点，零新端点）。
 * 行状态管线/表格体/操作条拆见 subtable-rows.ts / subtable-table.tsx / subtable-ops.tsx。
 */

import * as stylex from "@stylexjs/stylex";
import type { FormFieldDef } from "../contract/schema";
import type { WidgetRenderContext } from "../contract/widget-contract";
import type { FieldStates } from "../engine/field-states";
import { useWidgetRuntime } from "../contract/widget-contract";
import { message } from "../messages";
import { useSubtableRows } from "./subtable-rows";
import { SubtableTable } from "./subtable-table";
import { SubtableOps } from "./subtable-ops";
import { widgetStyles } from "../widgets/widget-layout";

/** 可见列 = 状态镜像过滤 hidden 列（U10 major-5：`父.子` 列级状态，editableFields/联动权威在 field-states 状态机） */
function visibleColumns(
  children: FormFieldDef[],
  fieldStates: FieldStates | undefined,
  fieldKey: string,
): FormFieldDef[] {
  return children.filter(
    (child) => (fieldStates?.[`${fieldKey}.${child.key}`] ?? "editable") !== "hidden",
  );
}

export function SubtableWidget(ctx: WidgetRenderContext) {
  const { field, disabled, readOnly, config, rowOperations } = ctx;
  // 列级状态镜像（U10 major-5）：`父.子` 状态消费——hidden 列整列过滤、readonly 经
  // fieldPath 传入 renderCell 落只读（editableFields/rowOperations/联动权威在状态机）
  const { renderCell, fieldStates } = useWidgetRuntime();
  const children = field.children ?? [];
  const visibleChildren = visibleColumns(children, fieldStates, field.key);
  const editable = !disabled && !readOnly;
  const canAdd = editable && rowOperations?.add !== false;
  const canDelete = editable && rowOperations?.delete !== false;
  const canImport = editable && rowOperations?.import === true;
  const canPrimary = editable && rowOperations?.primarySwitch === true;
  const { rows, rowKeys, addRow, deleteRow, patchRow, markPrimary, importFile, importError } =
    useSubtableRows(ctx, field.children);

  return (
    <div {...stylex.props(widgetStyles.subtable)}>
      <SubtableTable
        columns={children}
        visibleChildren={visibleChildren}
        rows={rows}
        rowKeys={rowKeys}
        disabled={disabled}
        readOnly={readOnly}
        fieldKey={field.key}
        renderCell={renderCell}
        canPrimary={canPrimary}
        canDelete={canDelete}
        onPatch={patchRow}
        onMarkPrimary={markPrimary}
        onDelete={deleteRow}
      />
      <SubtableOps
        canAdd={canAdd}
        canImport={canImport}
        importError={importError}
        onAdd={addRow}
        onFile={(file) => void importFile(file)}
      />
      {typeof config?.maxRows === "number" && rows.length > config.maxRows ? (
        <div role="alert" data-kx-maxrows="" {...stylex.props(widgetStyles.error)}>
          {message("formRuntime.maxRowsNote", { count: config.maxRows })}
        </div>
      ) : null}
    </div>
  );
}
