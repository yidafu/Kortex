// 建模会话上下文（R14 会话页签路由化——type-session 壳解析一次，页签子路由组件经 context 消费；
// 避免 5 个子路由各自重复解析链 wo_type → form → flow-form）。
import { createContext, useContext } from "react";
import type { DerivedStep, ModelingAssets, StepKey } from "./session";
import type { FormFieldBinding, FormFieldRow, WoTypeBoundForm } from "./api";

/** 会话上下文值（shell 解析产物——只读快照 + 动作回调） */
export interface ModelingSessionValue {
  typeCode: string;
  typeName: string;
  /** 树位祖先名链（" / " 连接；根类型 = "/"） */
  ancestorsLabel: string;
  prefix: string | null;
  typeStatus: string;
  /** 绑定表单键（null = 未绑定——R10 单值） */
  formKey: string | null;
  boundForm: WoTypeBoundForm | null;
  /** 表单字段行（草稿投影——绑定总览/就绪判据消费） */
  fields: FormFieldRow[];
  bindings: FormFieldBinding[];
  /** 流程定义键（绑定表单的 flow-form 聚合投影；null = 未建流程） */
  processDefKey: string | null;
  flowFormLoading: boolean;
  /** 流程草稿 XML 与乐观锁游标（流程画布 mount 载荷——flow-form 聚合投影） */
  flowFormDraftXml: string | null;
  flowFormDraftVersionNo: number | null;
  assets: ModelingAssets;
  /** 五步条推导（资产态；current 由壳按活动页签叠加） */
  steps: DerivedStep[];
  /** 向导当前聚焦步（第一个未达标步；全达标 = 发布就绪——wizardFocusKey 推导） */
  wizardFocusKey: StepKey;
  unlockedThrough: number;
  /** 深链表单设计器（绑定表单存在时） */
  openDesigner: () => void;
}

export const ModelingSessionContext = createContext<ModelingSessionValue | null>(null);

/** 子路由组件消费（未在壳内渲染即抛——挂载契约错误 fail-fast） */
export function useModelingSession(): ModelingSessionValue {
  const value = useContext(ModelingSessionContext);
  if (value === null) {
    throw new Error("ModelingSessionContext 缺失——页签组件必须在会话壳内渲染");
  }
  return value;
}
