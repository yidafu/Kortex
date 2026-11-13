/** 推断桥：经具体实例派生表单 API 类型（useForm 泛型无默认值，无法部分指定） */

import { useForm } from "@tanstack/react-form";
import type { FieldValues } from "../condition/evaluate";

/**
 * DynamicForm 表单实例（TanStack Form——架构规则 8：表单状态机不引 Redux/Zustand）
 * ——内部调用 useForm，按 hook 命名约定收口 use 前缀（rules-of-hooks 可静态核验；
 * 仅在组件顶层无条件调用）。
 */
export function useKortexForm(defaultValues: FieldValues) {
  return useForm({ defaultValues });
}

export type KortexForm = ReturnType<typeof useKortexForm>;
