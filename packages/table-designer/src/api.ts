// 建表组件的后端契约端口（组件唯一外部依赖面）：
// 表名占用清单 + 创建结构草稿。传输层（端点路径、幂等头、查询缓存失效）留在宿主，
// 组件只认这里的入参/出参与「抛出的错误可带数字 code / issues」这一条错误约定——
// 表单因此可脱离 api-client 与查询缓存独立测试与复用。
import type { TableCreateInput } from "./contract";

export interface TableNameCatalog {
  /** 已注册表名（表名占用预检） */
  names: readonly string[];
  /** false = 清单可能被分页截断（宿主分页上限），占用预检跳过 */
  complete: boolean;
}

export interface TableDesignerApi {
  /** 表名占用清单快照；失败可抛——组件只跳过预检，不上屏 */
  listTableNames(): Promise<TableNameCatalog>;
  /** 创建结构草稿；幂等键由宿主生成；失败抛错误时可按 code / issues 分支 */
  createTable(input: TableCreateInput): Promise<void>;
}

/** 字段级明细单项（与平台校验信封 data 的 {field,message} 同构） */
export interface TableDesignerIssue {
  field: string;
  message: string;
}

/** 契约错误码读取（宿主抛出的错误带数字 code 即按业务码分支——组件不依赖具体错误类型） */
export function tableErrorCode(err: unknown): number | null {
  if (typeof err !== "object" || err === null) return null;
  const code = (err as { code?: unknown }).code;
  return typeof code === "number" ? code : null;
}

/** 错误文案：Error.message；带 code 时附「（code）」（与平台错误横幅同形） */
export function tableErrorMessage(err: unknown): string {
  const message = err instanceof Error ? err.message : String(err);
  const code = tableErrorCode(err);
  return code === null ? message : `${message}（${code}）`;
}

/** 字段级明细读取（形态守卫：只收 {field,message} 双字符串项，其余静默丢弃） */
export function tableErrorIssues(err: unknown): readonly TableDesignerIssue[] {
  if (typeof err !== "object" || err === null) return [];
  const issues = (err as { issues?: unknown }).issues;
  if (!Array.isArray(issues)) return [];
  return issues.flatMap((item) => {
    if (item === null || typeof item !== "object") return [];
    const { field, message } = item as { field?: unknown; message?: unknown };
    return typeof field === "string" && typeof message === "string" ? [{ field, message }] : [];
  });
}
