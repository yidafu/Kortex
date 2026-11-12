import type { components } from "@kortex/api-client";

// wire 类型再导出（页面组件消费面收敛——避免各文件重复长泛型引用）
export type PgColumnType = components["schemas"]["PgColumnType"];
export type PgColumnDef = components["schemas"]["PgColumnDef"];
export type PgIndexDef = components["schemas"]["PgIndexDef"];
export type TableRole = components["schemas"]["TableRole"];
export type TableStatus = components["schemas"]["TableStatus"];
export type DriftStatus = components["schemas"]["DriftStatus"];
export type SchemaPlanStatus = components["schemas"]["SchemaPlanStatus"];
export type SchemaPlanChange =
  import("@kortex/api-client").components["schemas"]["SchemaPlanChange"];
