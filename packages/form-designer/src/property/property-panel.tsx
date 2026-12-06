/**
 * 属性面板（FE §9.1 / D20 / FD3；§2-10 面板三段落码批扩展）：卡注册表编排——
 * CARD_REGISTRY 顺序即卡序，mount(field, ctx) 挂载矩阵代码化（§2-10-4⑨），替代原
 * :181-335 硬编码序列。
 * 面板三段（§2-10 落码批 T0.4/T0.5/T0.6/T1.3）：
 *   ① 面板头（常驻）= field.label（14/600 省略号）+「全部展开/收起」；
 *   ② 身份行 = dataTypeLabel · field.key · 表.列（绑定缺省段缺省不显示；title 承载全文）；
 *   ③ 滚动卡区（data-kx-property-scroll，flex:1 + overflow-y:auto + overscroll contain），
 *      key={field.key} 换字段重挂滚回顶部（卡按 aspect:field.key 重挂既有语义不变）。
 * 分节折叠（T1.2/T1.3）：折叠键 / 默认展开集唯一定位 property/sections.ts；折叠态
 * Record<sectionKey, boolean> 由面板持有，经 SectionFoldChannel 供 CardShell 消费；
 * toggle / 全部展开收起在事件回调内写 localStorage（不用 effect，§2-9 处置）；损坏档回默认。
 * 折叠不改变挂载矩阵，只改展开态——有配置的卡在折叠头自证摘要。
 * 写通道二分（§2-10-2，panel 内部收口；卡只见 onChange(patch) 键级语义）：
 *   patchConfig —— fieldConfig 键级 patch：merge 进现值后四类空值键剔除
 *   （undefined / null / "" / 空数组），归空移除整键（空值键剔除统一收口，表单域 §3.6）；
 *   onWidgetConfig —— widgetConfig 整对象替换：stableText 指纹比对防无变更回写
 *   （防 DynamicForm ↔ 回调循环）。
 * 顶层键 patch（label / key / required / semanticRole…）直传透写。包内零 HTTP，
 * 数据全部经 FormDesignContext 注入（受控形态）。
 */

import * as stylex from "@stylexjs/stylex";
import { useMemo, useState } from "react";
import type { FormFieldDef } from "@kortex/form-runtime";
import { CARD_REGISTRY } from "./card-registry";
import {
  SectionFoldProvider,
  type FormDesignContext,
  type SectionFoldChannel,
} from "./property-card";
import { PROPERTY_SECTIONS, loadSectionFolds, persistSectionFolds, safeStorage } from "./sections";
import { dataTypeLabel } from "../model/schema";
import { LinkButton } from "@kortex/ui";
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
  // 折叠态（T1.3）：默认展开集 merge 持久档；toggle / 全部展开收起在事件回调内写回，
  // 零渲染期 setState / 零 effect（§2-9 处置）
  const [folds, setFolds] = useState<Record<string, boolean>>(() =>
    loadSectionFolds(safeStorage()),
  );
  const foldChannel = useMemo<SectionFoldChannel>(
    () => ({
      isOpen: (key) => folds[key] === true,
      toggle: (key) => {
        setFolds((prev) => {
          const next = { ...prev, [key]: !(prev[key] === true) };
          persistSectionFolds(next, safeStorage());
          return next;
        });
      },
    }),
    [folds],
  );
  const allOpen = PROPERTY_SECTIONS.every((section) => folds[section.key] === true);
  const toggleAll = (): void => {
    const next: Record<string, boolean> = {};
    for (const section of PROPERTY_SECTIONS) next[section.key] = !allOpen;
    setFolds(next);
    persistSectionFolds(next, safeStorage());
  };

  if (field === undefined) {
    return (
      <aside className={className} aria-label="属性面板" {...stylex.props(panelStyles.root)}>
        <div {...stylex.props(panelStyles.headerRow)}>
          <span {...stylex.props(panelStyles.panelTitle)}>属性面板</span>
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

  // 身份行（T0.5）：dataTypeLabel · field.key · 表.列（绑定缺省段缺省不显示——容器拓扑
  // 声明行 columnName="" 不算绑定）；title 承载全文（长名 / 长列名截断可读）
  const ownBinding = (context.bindings ?? []).find(
    (binding) => binding.fieldKey === field.key && binding.columnName !== "",
  );
  const identity = `${dataTypeLabel(field.dataType)} · ${field.key}${
    ownBinding !== undefined ? ` · ${ownBinding.tableName}.${ownBinding.columnName}` : ""
  }`;

  return (
    <SectionFoldProvider value={foldChannel}>
      <aside className={className} aria-label="属性面板" {...stylex.props(panelStyles.root)}>
        <div {...stylex.props(panelStyles.headerRow)}>
          <span {...stylex.props(panelStyles.panelTitle)} title={field.label}>
            {field.label}
          </span>
          <LinkButton size="sm" onClick={toggleAll} title="对全部分节落值（记忆进 localStorage）">
            {allOpen ? "全部收起" : "全部展开"}
          </LinkButton>
        </div>
        <div {...stylex.props(panelStyles.identity)} title={identity}>
          {identity}
        </div>
        {/* 卡区滚动容器（T0.6）：key = field.key——换字段重挂滚回顶部（卡按 aspect:field.key
            重挂既有语义不变；零新增渲染期 setState） */}
        <div key={field.key} data-kx-property-scroll {...stylex.props(panelStyles.body)}>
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
        </div>
      </aside>
    </SectionFoldProvider>
  );
}
