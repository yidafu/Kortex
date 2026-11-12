/**
 * 联动条件模型（原仓 condition/model 收口形态——C5 P4.3 批展开时落求值器；
 * 本文件先立类型面供 schema/submit 消费，行为面随包展开）。
 */

/** 条件叶子算子（与 openapi ConditionNode 叶子 8 算子同源） */
export type LeafOperator = "eq" | "ne" | "gt" | "ge" | "lt" | "le" | "in" | "contains";

/** 条件节点（递归三态：and/or/not/leaf——与契约 ConditionNode 手写密封族同构） */
export type ConditionNode =
  | { type: "and"; children: ConditionNode[] }
  | { type: "or"; children: ConditionNode[] }
  | { type: "not"; child: ConditionNode }
  | { type: "leaf"; fieldKey: string; operator: LeafOperator; value: unknown };

/** 联动规则（条件 → 效果；效果面随 P4.3 展开） */
export interface LinkageRule {
  ruleKey: string;
  when: ConditionNode;
  effectType: "visibility" | "value" | "required";
  targetKey: string;
}
