import type { components } from "@kortex/api-client";

// wire 类型再导出（页面组件消费面收敛——避免各文件重复长泛型引用）
export type TableStatus = components["schemas"]["TableStatus"];
export type SchemaPlanStatus = components["schemas"]["SchemaPlanStatus"];
