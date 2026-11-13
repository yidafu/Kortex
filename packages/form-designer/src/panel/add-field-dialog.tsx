/**
 * 添加字段弹框（§2-7 添加流；原仓 apps/web modeling/add-field-dialog.tsx 294 行上提进包）：
 * 要素一次填就——dataType × 注册表组件（D20 兼容过滤）× 键预生成可改 × 名称 × 必填 ×
 * 字典键（enum/enum_multi 形态出示——目录经 ctx 注入，K2 无手输降级）× deadline 标记
 * × 块归属（R13 §4.14.1——blocks 供给且非空时主表根级必选，默认 = 添加落点所在块）。
 * 打开即重置全新草稿（open 翻转沿——useEffect 承载，§2-9 渲染期 setState 惯用法改写）。
 * D40 禁嵌套：仅主表根出示「子表」（canNestSubtable）；子表列位残留 dataType 越界回落
 * string。确认时三连校验（格式 → SQL 关键字末段 → 全树唯一），与属性面板同一
 * FIELD_KEY_REGEX。计算标记不进新建（属性面板配置）。
 */

import {
  DATA_TYPES,
  type DataType,
  type DefaultWidgetMap,
  type FormBlockDef,
  type FormFieldDef,
  type WidgetMeta,
} from "@kortex/form-runtime";
import { Button, Dialog, Input, Select, Switch } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState, type ReactNode } from "react";
import {
  compatibleWidgets,
  createField,
  dataTypeLabel,
  FIELD_KEY_PATTERN,
  FIELD_KEY_REGEX,
  nextFieldKey,
  type DictBinding,
} from "../model/schema";
import { canNestSubtable, flattenFields, siblingsOf, type FieldPath } from "../model/field-tree";
import { isSqlKeyword } from "../shared/sql-keywords";
import type { DictKeyOption } from "../property/property-card";

/** 语义角色字面量（form-runtime 契约常量未入导出面白名单——值与 contract/schema 同源） */
const SEMANTIC_ROLE_DEADLINE = "deadline";

const styles = stylex.create({
  row: { alignItems: "center", display: "flex", gap: 10, marginBottom: 10 },
  label: { color: "var(--kx-fg)", flex: "none", fontSize: 12.5, width: 72 },
  control: { flex: 1, minWidth: 0 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12, lineHeight: 1.7 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end", marginTop: 16 },
});

export interface AddFieldDialogProps {
  /** 弹框开启（apps 三态：undefined 关 / null 主表根 / 容器路径——open = addTarget !== undefined） */
  open: boolean;
  /** 添加落点：null = 主表根清单；容器路径 = 子表 / 孙表添加列 */
  parentPath: FieldPath | null;
  /** 全表字段清单（键预生成唯一域 + 组件兼容过滤输入） */
  fields: readonly FormFieldDef[];
  /** widget 注册表元数据（form-meta 直读） */
  widgets: readonly WidgetMeta[];
  /** form-meta 默认组件映射（FD4 单源——createField 默认组件取该映射维度） */
  defaultWidgets?: DefaultWidgetMap;
  /** 字典形态解析（组件兼容过滤；未供给降级不过滤） */
  resolveDictStructure?: (dictKey: string) => DictBinding | undefined;
  /** 字典类型目录（dictKey 下拉——K2 无手输降级分支） */
  dictKeyOptions?: readonly DictKeyOption[];
  /** 内容块目录（R13 §4.14.1：供给且非空时主表根级出示归属块选择器——必选） */
  blocks?: readonly FormBlockDef[];
  /** 默认归属块（当前添加落点所在块——FieldListCard 节头添加入口回传；非法值回落必选） */
  defaultBlockKey?: string | null;
  /** 创建回传（apps 层 appendAt 落点容器尾 + 选中新建行） */
  onCreated: (field: FormFieldDef) => void;
  /** 关闭（清 addTarget 三态） */
  onClose: () => void;
}

export function AddFieldDialog(props: AddFieldDialogProps): ReactNode {
  // 打开即重置全新草稿：open 翻转沿经 React key 整树重挂（§2-9「key 重挂」处置——
  // 零 effect setState；关闭态挂载的空转初始化无副作用）。fields 变化不重置
  // （编辑中键值不被外部刷新覆盖——重挂仅随 open 翻转）。
  return <AddFieldDialogDraft key={props.open ? "open" : "closed"} {...props} />;
}

function AddFieldDialogDraft({
  open,
  parentPath,
  fields,
  widgets,
  defaultWidgets,
  resolveDictStructure,
  dictKeyOptions,
  blocks,
  defaultBlockKey,
  onCreated,
  onClose,
}: AddFieldDialogProps): ReactNode {
  const [dataType, setDataType] = useState<DataType>("string");
  const [widgetKey, setWidgetKey] = useState<string | undefined>(undefined);
  // 键预生成（全树唯一域）挂在草稿挂载时——open 翻转重挂即全新草稿
  const [keyValue, setKeyValue] = useState(() => nextFieldKey(flattenFields(fields)));
  const [labelValue, setLabelValue] = useState("");
  const [required, setRequired] = useState(false);
  const [dictKeyValue, setDictKeyValue] = useState("");
  const [deadline, setDeadline] = useState(false);
  const [keyError, setKeyError] = useState<string | null>(null);
  const [blockError, setBlockError] = useState<string | null>(null);
  // 块归属（R13：主表根级必选——默认取添加落点所在块；非法/缺省回落空 = 待选）
  const [blockKeyValue, setBlockKeyValue] = useState(() =>
    defaultBlockKey != null && (blocks ?? []).some((block) => block.blockKey === defaultBlockKey)
      ? defaultBlockKey
      : "",
  );

  const subtableAllowed = canNestSubtable(parentPath);
  // D40 禁嵌套：子表列位不出示「子表」选项
  const dataTypeOptions = DATA_TYPES.filter((item) => item !== "subtable" || subtableAllowed);
  // dataType 越界兜底（残留值不在当前容器出示的选项集内），回落 string
  const effectiveType: DataType = dataTypeOptions.includes(dataType) ? dataType : "string";
  const isDictType = effectiveType === "enum" || effectiveType === "enum_multi";
  const isSubtable = effectiveType === "subtable";
  const trimmedDictKey = isDictType ? dictKeyValue.trim() : "";
  // 归属块选择器出示条件：主表根级（含子表容器——R13-d 整块同选）∧ 目录非空；
  // 列位不持有归属（随容器块）
  const blockRequired = parentPath === null && blocks !== undefined && blocks.length > 0;

  const dictBinding = trimmedDictKey === "" ? undefined : resolveDictStructure?.(trimmedDictKey);
  const compatible = compatibleWidgets(
    widgets,
    { dataType: effectiveType, dictKey: trimmedDictKey === "" ? undefined : trimmedDictKey },
    dictBinding,
  );
  const effectiveWidgetKey =
    compatible.find((widget) => widget.widgetKey === widgetKey)?.widgetKey ??
    compatible.find((widget) => widget.widgetKey === defaultWidgets?.[effectiveType])?.widgetKey ??
    compatible[0]?.widgetKey;

  const validateKey = (): string | null => {
    const candidate = keyValue.trim();
    if (!FIELD_KEY_REGEX.test(candidate)) {
      return `标识需满足 ${FIELD_KEY_PATTERN}`;
    }
    // SQL 关键字禁止（权威闸在后端保存 / 发布；列名 = 键末段，命中 PG 保留字建表必败）
    const segment = candidate.includes(".")
      ? candidate.slice(candidate.lastIndexOf(".") + 1)
      : candidate;
    if (isSqlKeyword(segment)) {
      return `标识末段 ${segment} 为 SQL 关键字，建表必败`;
    }
    const used = new Set(flattenFields(fields).map((field) => field.key));
    if (used.has(candidate)) {
      return `标识 ${candidate} 已被同表其他字段占用`;
    }
    return null;
  };

  const create = (): void => {
    const error = validateKey();
    setKeyError(error);
    if (error !== null) return;
    // R13 主表根级归属必选（Check13 预检同向——后端发布校验为权威）
    if (blockRequired && blockKeyValue === "") {
      setBlockError("请选择归属内容块——发布校验将拦截无归属字段");
      return;
    }
    setBlockError(null);
    const field = createField({
      dataType: effectiveType,
      widget: effectiveWidgetKey,
      fields: siblingsOf(fields, parentPath),
      defaultWidgets,
      key: keyValue.trim(),
      label: labelValue.trim() === "" ? undefined : labelValue.trim(),
      ...(blockRequired ? { group: blockKeyValue } : {}),
      ...(isSubtable
        ? {}
        : {
            required: required || undefined,
            dictKey: trimmedDictKey === "" ? undefined : trimmedDictKey,
            semanticRole: deadline ? SEMANTIC_ROLE_DEADLINE : undefined,
          }),
    });
    onCreated(field);
    onClose();
  };

  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose();
      }}
      title={parentPath === null ? "添加字段" : "添加列"}
      hint="要素一次填就"
    >
      <div {...stylex.props(styles.row)}>
        <span {...stylex.props(styles.label)}>数据类型</span>
        <div {...stylex.props(styles.control)}>
          <Select
            value={effectiveType}
            onChange={(next) => {
              setDataType(next as DataType);
              setWidgetKey(undefined);
              if (next !== "enum" && next !== "enum_multi") setDictKeyValue("");
            }}
            ariaLabel="数据类型"
            options={dataTypeOptions.map((item) => ({
              value: item,
              label: item === "subtable" ? "子表" : dataTypeLabel(item),
            }))}
          />
        </div>
      </div>
      {!isSubtable && (
        <div {...stylex.props(styles.row)}>
          <span {...stylex.props(styles.label)}>组件</span>
          <div {...stylex.props(styles.control)}>
            <Select
              value={effectiveWidgetKey ?? ""}
              onChange={setWidgetKey}
              ariaLabel="组件类型"
              placeholder="自动选择"
              options={compatible.map((widget) => ({
                value: widget.widgetKey,
                label: widget.name,
              }))}
            />
          </div>
        </div>
      )}
      <div {...stylex.props(styles.row)}>
        <span {...stylex.props(styles.label)}>标识</span>
        <div {...stylex.props(styles.control)}>
          <Input
            value={keyValue}
            ariaLabel="字段标识"
            mono
            invalid={keyError !== null}
            onChange={setKeyValue}
          />
          {keyError !== null && (
            <div role="alert" {...stylex.props(styles.hint)}>
              {keyError}
            </div>
          )}
        </div>
      </div>
      <div {...stylex.props(styles.row)}>
        <span {...stylex.props(styles.label)}>名称</span>
        <div {...stylex.props(styles.control)}>
          <Input
            value={labelValue}
            ariaLabel="字段名称"
            placeholder="留空按类型生成默认名"
            onChange={setLabelValue}
          />
        </div>
      </div>
      {blockRequired && (
        <div {...stylex.props(styles.row)}>
          <span {...stylex.props(styles.label)}>归属块</span>
          <div {...stylex.props(styles.control)}>
            <Select
              value={blockKeyValue}
              onChange={(next) => {
                setBlockKeyValue(next);
                setBlockError(null);
              }}
              ariaLabel="归属内容块"
              placeholder="选择内容块"
              invalid={blockError !== null}
              options={(blocks ?? [])
                .slice()
                .sort((a, b) => (a.sortNo ?? 0) - (b.sortNo ?? 0))
                .map((block) => ({ value: block.blockKey, label: block.title }))}
            />
            {blockError !== null && (
              <div role="alert" {...stylex.props(styles.hint)}>
                {blockError}
              </div>
            )}
          </div>
        </div>
      )}
      {!isSubtable && (
        <>
          <div {...stylex.props(styles.row)}>
            <span {...stylex.props(styles.label)}>必填</span>
            <Switch checked={required} ariaLabel="是否必填" onChange={setRequired} />
          </div>
          {isDictType && (
            <div {...stylex.props(styles.row)}>
              <span {...stylex.props(styles.label)}>字典键</span>
              <div {...stylex.props(styles.control)}>
                <Select
                  value={dictKeyValue}
                  onChange={setDictKeyValue}
                  ariaLabel="字典键"
                  placeholder="未绑定字典"
                  options={(dictKeyOptions ?? []).map((option) => ({
                    value: option.value,
                    label: option.label,
                  }))}
                />
              </div>
            </div>
          )}
          <div {...stylex.props(styles.row)}>
            <span {...stylex.props(styles.label)}>截止时间标记</span>
            <Switch checked={deadline} ariaLabel="截止时间标记" onChange={setDeadline} />
          </div>
          <div {...stylex.props(styles.hint)}>
            标记后该字段值创建工单时提取为 deadline_at；建议 datetime 形态（date 无时分精度
            不支撑催办）。计算标记随属性面板配置，不进新建。
          </div>
        </>
      )}
      <div {...stylex.props(styles.hint)}>
        组件集由注册表（form-meta）按数据类型与字典形态过滤；默认组件取 form-meta 声明。
      </div>
      <div {...stylex.props(styles.footer)}>
        <Button variant="secondary" onClick={() => onClose()}>
          取消
        </Button>
        <Button
          variant="primary"
          disabled={!isSubtable && effectiveWidgetKey == null}
          onClick={() => create()}
        >
          添加
        </Button>
      </div>
    </Dialog>
  );
}
