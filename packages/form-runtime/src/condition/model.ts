/**
 * 联动条件模型（原仓 condition/model 收口形态——D2 前端零表达式引擎的唯一条件形态）。
 *
 * 条件树与契约 ConditionNode 手写密封族（kortex-api dispatch.api.ConditionNode）同构：
 * and/or/not 组合 + 叶子 8 操作符（eq/ne/gt/ge/lt/le/in/contains）。原仓 16 操作符中的
 * EMPTY/NOT_EMPTY/HAS_* 族不进本模型（K2 联动面沿契约叶子集；空值判定 = eq null 语义，
 * 由求值器落），组合面增 not（契约密封族含 NOT）。
 *
 * 联动效果面（P4.3 展开）：原仓 LinkageEffect 五效果整段保留——显隐双向（hide/show）、
 * 可用双向（disable/enable）、条件必填（required）；多规则 any-of 聚合、hide > show 保守
 * 优先（evaluate.ts）。解锁批初稿的 effectType "visibility|value|required" 三分占位收窄：
 * "value"（值写入联动）原仓运行时无此效果——计算字段归服务端脚本（D2），剔除。
 */

import type { DataType } from "../behavior/data-type";

/** 条件叶子算子（与 openapi ConditionNode 叶子 8 算子同源） */
export type LeafOperator = "eq" | "ne" | "gt" | "ge" | "lt" | "le" | "in" | "contains";

/**
 * 行集聚合量词（子表列条件源 `父.子` 路径专用，承原仓 U10 major-6 收口）：对子表行集
 * 逐行求值后聚合——some 任一行命中 / none 无行命中 / every 全部行命中；缺省 some。
 * 空行集：some 恒假、none/every 恒真（组合数学保守取值）。
 */
export type RowQuantifier = "some" | "none" | "every";

/** 条件节点（递归三态：and/or/not/leaf——与契约 ConditionNode 手写密封族同构） */
export type ConditionNode =
  | { type: "and"; children: ConditionNode[] }
  | { type: "or"; children: ConditionNode[] }
  | { type: "not"; child: ConditionNode }
  | {
      type: "leaf";
      fieldKey: string;
      operator: LeafOperator;
      value: unknown;
      /** 行集聚合量词（仅子表列点分路径有意义；缺省 some） */
      quantifier?: RowQuantifier;
    };

/** 联动效果（条件命中 → 目标字段状态变更；原仓 LinkageEffect 五效果整段保留） */
export type LinkageEffect = "hide" | "show" | "disable" | "enable" | "required";

/** 联动规则（条件 → 效果；多规则任一命中即生效 = any-of） */
export interface LinkageRule {
  ruleKey: string;
  when: ConditionNode;
  effect: LinkageEffect;
  targetKey: string;
}

/** 联动求值辅助索引：字段路径 → dataType（schema.ts collectDataTypes 产出） */
export type DataTypeIndex = Record<string, DataType>;
