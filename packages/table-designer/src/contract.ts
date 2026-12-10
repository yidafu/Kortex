// 建表草稿的线格式形态（组件侧结构性契约）：本包不 import @kortex/api-client，
// 端口载荷在此自持；宿主适配器把 TableCreateInput 直接作为 POST /tables 的 body，
// 并显式标注生成的 TableCreate 类型——契约漂移在宿主 typecheck 处即红。
export type PgColumnType =
  | "varchar"
  | "text"
  | "smallint"
  | "int"
  | "bigint"
  | "decimal"
  | "boolean"
  | "date"
  | "timestamp"
  | "timestamptz"
  | "jsonb";

export type TableRole = "MAIN" | "SUB" | "ASSOC" | "MANAGED";

export interface TableColumnInput {
  columnName: string;
  columnType: PgColumnType;
  length: number | null;
  precision: number | null;
  scale: number | null;
  nullable: boolean;
  comment: string | null;
}

export interface TableIndexInput {
  indexName: string;
  unique: boolean;
  columns: string[];
}

export interface TableCreateInput {
  tableName: string;
  displayName: string | null;
  role: TableRole;
  columns: TableColumnInput[];
  indexes: TableIndexInput[];
}
