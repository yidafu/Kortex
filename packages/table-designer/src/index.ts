// 导出面白名单：建表表单 + 未保存离开确认框 + 后端契约端口 + 文案注册。
// 草稿纯逻辑（校验 / 载荷 / DDL 预览 / 列模板）是包内实现，不进公共面。
export {
  tableErrorCode,
  tableErrorMessage,
  tableErrorIssues,
  type TableDesignerApi,
  type TableDesignerIssue,
  type TableNameCatalog,
} from "./api";
export { CreateTableForm, type CreateTableFormProps } from "./create-table-form";
export { LeaveConfirmDialog, type LeaveConfirmDialogProps } from "./leave-confirm-dialog";
export { ensureTableDesignerStrings } from "./strings";
export type {
  PgColumnType,
  TableColumnInput,
  TableCreateInput,
  TableIndexInput,
  TableRole,
} from "./contract";
