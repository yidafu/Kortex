/**
 * 静态选项卡（§2-3 options 行；原仓 property-options-card.tsx 89 行承接）：未绑字典的
 * enum/enum_multi 静态选项编辑（label/value 成对，value = 存储码，无前端格式校验——
 * 服务端字典合法值校验同源执行）。挂载 = 字典字段 ∧ 未绑字典（绑定字典后退场，
 * card-registry mount 承载）。空集剔键（patchConfig 收口）。
 * 行键（keyState，仅 React key 不入线格式）：增删 handler 事件回调内先行对齐（§2-9
 * 处置——渲染期 setState 惯用法废止），外部整表替换 / 换字段由 useEffect 兜底 reconcile。
 */

import { Button, Input } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState, type ReactNode } from "react";
import { reconcileRowKeys } from "../../shared/row-key";
import { propertyCardStyles } from "../../shared/styles";
import { CardHint, CardShell, type PropertyCardProps } from "../property-card";

/** 选项行（fieldConfig.options 条目形态） */
export interface StaticOption {
  label: string;
  value: string;
}

// 本卡私有键（基座 group/row/hint 见 shared/styles propertyCardStyles）
const styles = stylex.create({
  code: { flex: "none", width: 88 },
  label: { flex: 1, minWidth: 0 },
  addRow: { marginTop: 4 },
});

export function OptionsCard({ field, onChange }: PropertyCardProps): ReactNode {
  const rows = field.fieldConfig?.options ?? [];
  // 行键（仅 React key 不入线格式）：增删 handler 事件回调内 reconcile 对齐（§2-9 处置——
  // 渲染期 setState / effect setState 均废）；外部整表替换 / 换字段的失配帧由确定性
  // 兜底键承载（换字段另有 panel 卡 key 重挂兜底），输入框全受控无状态丢失。
  const [keyState, setKeyState] = useState<string[]>([]);
  const rowKeys =
    keyState.length === rows.length
      ? keyState
      : rows.map((_, index) => `ext-${field.key}-${rows.length}-${index}`);

  const write = (next: StaticOption[]): void => {
    // 空集剔键（undefined 进 patch → panel 空值键剔除收口）
    onChange({ fieldConfig: { options: next.length > 0 ? next : undefined } });
  };
  const patchRow = (index: number, patch: Partial<StaticOption>): void => {
    write(rows.map((option, i) => (i === index ? { ...option, ...patch } : option)));
  };
  const removeRow = (index: number): void => {
    setKeyState((prev) =>
      reconcileRowKeys(
        prev.filter((_, i) => i !== index),
        rows.length - 1,
      ),
    );
    write(rows.filter((_, i) => i !== index));
  };
  const addRow = (): void => {
    setKeyState((prev) => reconcileRowKeys(prev, rows.length + 1));
    write([...rows, { label: "", value: "" }]);
  };

  return (
    <CardShell
      title="静态选项"
      sectionKey="options"
      summary={rows.length > 0 ? `${rows.length} 项` : "未配置"}
    >
      {rows.map((option, index) => (
        <div key={rowKeys[index] ?? `opt-${index}`} {...stylex.props(propertyCardStyles.row)}>
          <div {...stylex.props(styles.code)}>
            <Input
              value={option.value}
              ariaLabel={`选项 ${index + 1} 存储码`}
              placeholder="码"
              onChange={(next) => patchRow(index, { value: next })}
            />
          </div>
          <div {...stylex.props(styles.label)}>
            <Input
              value={option.label}
              ariaLabel={`选项 ${index + 1} 名称`}
              placeholder="名称"
              onChange={(next) => patchRow(index, { label: next })}
            />
          </div>
          <Button size="sm" variant="ghost" onClick={() => removeRow(index)}>
            删除
          </Button>
        </div>
      ))}
      <div {...stylex.props(styles.addRow)}>
        <Button size="sm" variant="secondary" onClick={() => addRow()}>
          添加选项
        </Button>
      </div>
      <CardHint>value 为存储码（无前端格式校验——服务端字典合法值校验同源执行）。</CardHint>
    </CardShell>
  );
}
