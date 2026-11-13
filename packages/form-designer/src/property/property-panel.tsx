/**
 * 属性面板（FE §9.1 / D20 / FD3）：卡注册表编排——CARD_REGISTRY 顺序即卡序，
 * mount(field, ctx) 挂载矩阵代码化（§2-10-4⑨），替代原 :181-335 硬编码序列。
 * 写通道二分（§2-10-2，panel 内部收口；卡只见 onChange(patch) 键级语义）：
 *   patchConfig —— fieldConfig 键级 patch：merge 进现值后四类空值键剔除
 *   （undefined / null / "" / 空数组），归空移除整键（空值键剔除统一收口，表单域 §3.6）；
 *   onWidgetConfig —— widgetConfig 整对象替换：stableText 指纹比对防无变更回写
 *   （防 DynamicForm ↔ 回调循环）。
 * 顶层键 patch（label / key / required / semanticRole…）直传透写。包内零 HTTP，
 * 数据全部经 FormDesignContext 注入（受控形态）。
 */

import * as stylex from "@stylexjs/stylex";
import type { FormFieldDef } from "@kortex/form-runtime";
import { CARD_REGISTRY } from "./card-registry";
import type { FormDesignContext } from "./property-card";
import { panelStyles } from "../shared/styles";

export interface PropertyPanelProps {
  /** 当前编辑字段（undefined = 未选中——空态提示） */
  field?: FormFieldDef;
  /** 受控上下文（widgets / fields / 字典目录 / storage 绑定数据——apps 装配注入） */
  context: FormDesignContext;
  /** 整字段回传（apps 层 updateAt 落树单写点；panel 已收口空值键剔除与指纹防抖） */
  onChange: (next: FormFieldDef) => void;
  className?: string;
}

/** 稳定指纹（按键排序 JSON.stringify——纯计算，React Compiler 不受影响，§2-9） */
export function stableText(value: unknown): string {
  return JSON.stringify(value ?? {}, Object.keys((value ?? {}) as object).sort());
}

export function PropertyPanel({ field, context, onChange, className }: PropertyPanelProps) {
  if (field === undefined) {
    return (
      <aside className={className} aria-label="属性面板">
        <div {...stylex.props(panelStyles.header)}>
          <span>属性面板</span>
        </div>
        <div {...stylex.props(panelStyles.empty)}>请在左侧选择字段查看与编辑属性</div>
      </aside>
    );
  }

  const applyPatch = (patch: Partial<FormFieldDef>): void => {
    const { fieldConfig, widgetConfig, ...rest } = patch;
    const next: FormFieldDef = { ...field, ...rest };
    // 写通道二分·通道二：widgetConfig 整对象替换（stableText 指纹防无变更回写）
    if (widgetConfig !== undefined) {
      if (stableText(widgetConfig) === stableText(field.widgetConfig ?? {})) return;
      next.widgetConfig = widgetConfig;
    }
    // 写通道二分·通道一：fieldConfig 键级 patch（空值键剔除统一收口——四类空值剔键，
    // 归空移除整键；服务端按键存在性判定规则启用，BusinessValidationRule 对齐）
    if (fieldConfig !== undefined) {
      const merged: Record<string, unknown> = { ...(field.fieldConfig ?? {}), ...fieldConfig };
      for (const key of Object.keys(merged)) {
        const value = merged[key];
        if (
          value === undefined ||
          value === null ||
          value === "" ||
          (Array.isArray(value) && value.length === 0)
        ) {
          delete merged[key];
        }
      }
      if (Object.keys(merged).length > 0) {
        next.fieldConfig = merged as FormFieldDef["fieldConfig"];
      } else {
        delete next.fieldConfig;
      }
    }
    onChange(next);
  };

  return (
    <aside className={className} aria-label="属性面板">
      <div {...stylex.props(panelStyles.header)}>
        <span>属性面板</span>
        <span {...stylex.props(panelStyles.headerHint)}>
          {context.widgets.find((item) => item.widgetKey === field.widget)?.name ?? field.widget}
        </span>
      </div>
      {CARD_REGISTRY.filter((card) => card.mount(field, context)).map((card) => (
        // key = `${aspect}:${field.key}`——换字段整卡重挂（§2-9「key 重挂」处置）：
        // keyDraft / 动态行键等卡内微态随挂载自然重置，零渲染期 setState / 零 effect 对齐
        <card.component
          key={`${card.aspect}:${field.key}`}
          field={field}
          context={context}
          onChange={applyPatch}
        />
      ))}
    </aside>
  );
}
