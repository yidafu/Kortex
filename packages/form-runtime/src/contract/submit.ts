/**
 * 提交协议（原 types.ts 拆解——§3.2-7 类型分层）。
 *
 * ViewMode 与提交集形态归本模块；schema（字段定义/渲染包）与 widget-contract
 * （渲染契约）经 import 消费，防循环依赖：submit 为 contract 内叶子。
 */

/** 视图模式（M05 §4.1①）：TASK 办理 / START 发起（含草稿恢复）/ HISTORY 回看（恒只读） */
export type ViewMode = "TASK" | "START" | "HISTORY";

/**
 * 子表行操作开关（M05：逐级独立）。提交包 rowOperations 直传本形态（后端
 * SubmitSetWire Map 形态同构解析）；primarySwitch 目标行经 `rowIds`（单元素）随包声明——
 * 未切换时不携 rowIds（服务端 no-op）。
 */
export interface RowOperationFlags {
  add?: boolean;
  delete?: boolean;
  edit?: boolean;
  import?: boolean;
  primarySwitch?: boolean;
  /** 主记录切换目标行 id（仅提交包 rowOperations 携带；nodeContext 开关声明不携） */
  rowIds?: number[];
  /** 相对基线被删除的既有行 id（提交管线 diff 产物——服务端 DELETE 行操作唯一来源） */
  deletedRowIds?: number[];
}

/** 提交数据集（幂等键由 api-client 写操作中间件自动注入——宿主管网络传输） */
export interface SubtablePayload {
  key: string;
  /** 行身份键 rowId 语义同渲染包子表行（携 rowId = 更新、缺省 = 新增） */
  rows: Record<string, unknown>[];
}

export interface SubmitPayload {
  main: Record<string, unknown>;
  subtables: SubtablePayload[];
  /**
   * 清值显式清单（U10 critical-9 裁定）：被清空字段键数组——主表字段键 /
   * 子表 `子表键.列键` 路径。线契约 Map 拒 null：空值语义 = 键缺席 + clearedKeys 声明，
   * 服务端对声明键显式写 NULL；未声明时不携带。
   */
  clearedKeys?: string[];
  /** 审批意见（nodeContext.comment 声明时渲染并随包提交） */
  comment?: string;
  /**
   * 子表行操作开关显式声明：键 = 子表字段 key，直传
   * nodeContext.rowOperations——服务端按声明核验行级改动合法性（增/删/改逐级独立）。
   */
  rowOperations?: Record<string, RowOperationFlags>;
}
