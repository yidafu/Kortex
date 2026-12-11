/**
 * 基本信息卡（basic 行；原仓 property-basic-card.tsx 152 行承接换轨）：
 * 名称 / 标识 / 必填 / 只读 / 隐藏 + 主记录模式（仅 subtable 行内出示）。
 * 标识键三连校验拒写（U10 major-7）：FIELD_KEY_REGEX → isSqlKeyword（末段——列名 = 键
 * 末段命中 PG 保留字建表必败）→ 全树唯一（collectKeys 递归含子 / 孙列、排除自身当前键）。
 * 草稿态微状态机：合法值即时提交回 null；非法 / 撞键留草稿 + role=alert 不回弹；
 * 失焦还原最后合法键；换字段重置（draftOwner 比对迁事件外 useEffect）。
 * key 变更不级联改写 linkage / agg / compute 已引用旧键的规则——悬空引用由发布校验 #8 拦截。
 */

import { Input, Select, Switch } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState, type ReactNode } from "react";
import type { FormFieldDef } from "@kortex/form-runtime";
import { clampSpan } from "../../model/layout";
import { FIELD_KEY_PATTERN, FIELD_KEY_REGEX } from "../../model/schema";
import { isSqlKeyword } from "../../shared/sql-keywords";
import { blockColumnsOf } from "../../model/layout";
import { CardHint, CardRow, CardShell, type PropertyCardProps } from "../property-card";

/** 全树字段键集（主表 + 子表列递归——键段唯一是路径拼接的前提） */
function collectKeys(fields: readonly FormFieldDef[], into: Set<string>): void {
  for (const item of fields) {
    into.add(item.key);
    if (item.children) collectKeys(item.children, into);
  }
}

const styles = stylex.create({
  inline: { display: "flex", alignItems: "center", gap: 8 },
});

export function BasicCard({ field, context, onChange }: PropertyCardProps): ReactNode {
  // 草稿微态：换字段重置由 panel 卡 key=`${aspect}:${field.key}` 重挂承载
  // （key 重挂处置——零渲染期比对、零 effect setState）
  const [keyDraft, setKeyDraft] = useState<string | null>(null);
  const [keyError, setKeyError] = useState<string | null>(null);
  // 块栅格：字段归属块且块列数 > 1 时才出现「跨列」选项（值按列数收窄）
  const layoutColumns = blockColumnsOf(context.blocks, field.group);

  const keyConflict = (candidate: string): string | null => {
    const others = new Set<string>();
    collectKeys(context.fields, others);
    others.delete(field.key);
    return others.has(candidate) ? `标识 ${candidate} 已被同表其他字段占用` : null;
  };

  const handleKeyChange = (next: string): void => {
    setKeyDraft(next);
    if (next === field.key) {
      setKeyError(null);
      return;
    }
    if (!FIELD_KEY_REGEX.test(next)) {
      setKeyError(`标识需满足 ${FIELD_KEY_PATTERN}`);
      return;
    }
    // SQL 关键字禁止（权威闸在后端保存 / 发布；此处即时提示）
    const segment = next.includes(".") ? next.slice(next.lastIndexOf(".") + 1) : next;
    if (isSqlKeyword(segment)) {
      setKeyError(`标识末段 ${segment} 为 SQL 关键字，建表必败`);
      return;
    }
    const conflict = keyConflict(next);
    setKeyError(conflict);
    if (conflict !== null) return;
    setKeyDraft(null); // 合法值即时提交，草稿复位
    onChange({ key: next });
  };

  // 折叠头摘要（分节折叠——折叠不藏配置；已设标记自证）
  const marks = [
    field.required === true ? "必填" : null,
    field.readonly === true ? "只读" : null,
    field.hidden === true ? "隐藏" : null,
  ].filter((mark): mark is string => mark !== null);

  return (
    <CardShell
      title="基本信息"
      sectionKey="basic"
      summary={marks.length > 0 ? marks.join(" / ") : undefined}
    >
      <CardRow label="名称">
        <Input
          value={field.label}
          ariaLabel="字段名称"
          onChange={(next) => onChange({ label: next })}
        />
      </CardRow>
      <CardRow label="标识">
        {/* onBlur 挂容器（React onBlur = focusout 冒泡——ui Input 不暴露 blur 位）：
            失焦强制还原最后合法键（草稿态不落线） */}
        <div
          style={{ flex: 1, minWidth: 0 }}
          onBlur={() => {
            setKeyDraft(null);
            setKeyError(null);
          }}
        >
          <Input
            value={keyDraft ?? field.key}
            ariaLabel="字段标识"
            mono
            invalid={keyError !== null}
            onChange={handleKeyChange}
          />
        </div>
      </CardRow>
      {keyError !== null ? (
        <CardHint tone="danger">{keyError}</CardHint>
      ) : (
        <CardHint>{`标识需满足 ${FIELD_KEY_PATTERN}，且不为 SQL 关键字、全树唯一。`}</CardHint>
      )}
      <CardRow label="必填">
        <Switch
          checked={field.required === true}
          ariaLabel="是否必填"
          onChange={(checked) => onChange({ required: checked })}
        />
      </CardRow>
      <CardRow label="只读">
        <Switch
          checked={field.readonly === true}
          ariaLabel="是否只读"
          onChange={(checked) => onChange({ readonly: checked })}
        />
      </CardRow>
      <CardRow label="隐藏">
        <div {...stylex.props(styles.inline)}>
          <Switch
            checked={field.hidden === true}
            ariaLabel="是否隐藏"
            onChange={(checked) => onChange({ hidden: checked })}
          />
        </div>
      </CardRow>
      <CardHint>隐藏字段发起与办理视图均不渲染，仅保留定义与历史数据。</CardHint>
      {field.group !== undefined && layoutColumns > 1 && (
        <CardRow label="跨列">
          <Select
            value={String(clampSpan(field.span, layoutColumns))}
            ariaLabel="跨列数"
            size="sm"
            width={90}
            options={Array.from({ length: layoutColumns }, (_, index) => ({
              value: String(index + 1),
              label: `${index + 1} 列`,
            }))}
            onChange={(next) => onChange({ span: Number(next) })}
          />
        </CardRow>
      )}
      {field.dataType === "subtable" && (
        <>
          <CardRow label="主记录模式">
            <Switch
              checked={field.fieldConfig?.primaryMode === true}
              ariaLabel="主记录模式"
              onChange={(checked) =>
                // true 恒写 / false 剔键（空值键剔除——panel 收口）
                onChange({ fieldConfig: { primaryMode: checked ? true : undefined } })
              }
            />
          </CardRow>
          <CardHint>
            开启后子表以主记录模式选取（RowIdentity isPrimary 消费）；is_primary 列与部分唯一
            索引由表建模器承载（R6）。
          </CardHint>
        </>
      )}
    </CardShell>
  );
}
