// 分派器 configSchema 驱动配置表单（分派域核心设计 §4.2 词表渲染——跨页共享件：分派规则草稿
// 编辑器 rules/editor 与流程表单步⑥ 节点分派 design/flow-forms 同一单源；控件形态判定复用
// dispatchers/model.toKeyView——目录页同一单源，零本地副本）。x-* 注解词表单源 = 后端
// DispatcherConfigSchemas（kortex-api AtomicDispatcher.kt）。
// 纪律：键渲染不出来 = 不可配置，无 JSON 兜底；空值 = 删键 = 运行时读投影同名变量（双通道取参语义）。
// 定义外的存量键（手写 JSON 期遗留）只读可见 + 可逐键删除——回写原样保留，不静默丢弃；
// x-alias 兼容别名键（person 的 target_username，D34）在 chip 上标注所指主键。
import { ApiError } from "@kortex/api-client";
import {
  Button,
  FieldHint,
  IconButton,
  Input,
  KeyCap,
  ListRow,
  Select,
  Switch,
  Tag,
  Textarea,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useDispatcherDetail } from "../dispatchers/api";
import {
  configKeyViews,
  toKeyView,
  type ConfigKeyView,
  type DetailData,
  type RawProperty,
} from "../dispatchers/model";
import { useRegionListsForPick, type RegionList } from "../rules/api";
import { ensureDispatchRulesStrings } from "../rules/strings";

/** 未注册 / 停用分派器类型错误码（DispatchErrorCodes.DISPATCH_RESOLVER_TYPE_UNAVAILABLE 同值） */
const DISPATCHER_TYPE_UNAVAILABLE_CODE = 40435;

const styles = stylex.create({
  stack: { alignItems: "stretch", display: "flex", flexDirection: "column", gap: 12 },
  stackTight: { alignItems: "stretch", display: "flex", flexDirection: "column", gap: 6 },
  stackCard: { alignItems: "stretch", display: "flex", flexDirection: "column", gap: 8 },
  hintRow: { color: "var(--kx-fg-muted)", fontSize: 12, lineHeight: 1.55 },
  labelInline: { color: "var(--kx-fg-muted)", fontSize: 12 },
  keyHead: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  keyTitle: { fontSize: 12.5, fontWeight: 500 },
  keyName: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  keyControl: { maxWidth: 460 },
  chipRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  chipX: { color: "var(--kx-fg-muted)" },
  keyCard: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "10px 12px",
  },
  keyRow: {
    borderBottom: "1px dashed var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "4px 0 10px",
    ":last-of-type": { borderBottomStyle: "none" },
  },
  rowCard: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 8,
    padding: "10px 12px",
  },
  rowHead: { alignItems: "center", display: "flex", justifyContent: "space-between" },
  extraBlock: {
    borderColor: "var(--kx-warning)",
    borderRadius: 10,
    borderStyle: "dashed",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "8px 12px",
  },
  extraTitle: { fontSize: 12.5, fontWeight: 500 },
  extraChip: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    display: "inline-flex",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    gap: 6,
    padding: "2px 6px",
  },
  aliasNote: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-sans)", fontSize: 12 },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
});

/* ---------- 纯函数 ---------- */

const splitKeys = (raw: string): string[] =>
  raw
    .split(/[,，]/)
    .map((part) => part.trim())
    .filter((part) => part !== "");

function keySetOf(value: unknown): string[] {
  if (Array.isArray(value)) return value.map((item) => String(item));
  if (value === undefined || value === null || value === "") return [];
  return [String(value)];
}

function textOf(value: unknown): string {
  if (value === undefined || value === null) return "";
  if (typeof value === "string") return value;
  return String(value);
}

function valueText(value: unknown): string {
  if (typeof value === "string") return value;
  return JSON.stringify(value);
}

/** 设键（undefined = 删键——双通道取参「留空」语义） */
export function withConfigKey(
  config: Record<string, unknown>,
  key: string,
  value: unknown,
): Record<string, unknown> {
  const next = { ...config };
  if (value === undefined) delete next[key];
  else next[key] = value;
  return next;
}

/** x-alias 兼容别名声明（别名键 → 主键；person 的 target_username → usernames，D34） */
export function aliasMapOf(properties: Record<string, RawProperty>): Map<string, string> {
  const map = new Map<string, string>();
  for (const [key, property] of Object.entries(properties)) {
    const alias = property?.["x-alias"];
    if (typeof alias === "string" && alias !== "") map.set(alias, key);
  }
  return map;
}

/** 配置中不在 configSchema.properties 的键（定义外存量键——手写 JSON 期遗留） */
export function extraKeysOf(
  config: Record<string, unknown>,
  configSchema: Record<string, unknown>,
): string[] {
  const properties = configSchema.properties;
  if (properties === undefined || properties === null || typeof properties !== "object") {
    return Object.keys(config);
  }
  return Object.keys(config).filter((key) => !(key in properties));
}

/** configSchema 是否含区域列表多选键（决定是否拉取区域列表选项源） */
export function hasRegionListKey(configSchema: Record<string, unknown> | undefined): boolean {
  return configKeyViews(configSchema ?? {}, []).some((view) => view.kind === "region-list-multi");
}

/* ---------- 表单本体（取数 + 状态档） ---------- */

export interface ConfigSchemaFormProps {
  /** 分派器 typeKey（换型由宿主以 key 重挂整块——NumberField 本地态随新 schema 重播种） */
  typeKey: string;
  config: Record<string, unknown>;
  onChange: (next: Record<string, unknown>) => void;
  /** 紧凑档（嵌在步骤卡内：键区去底色，仅细分隔） */
  compact?: boolean;
  /** 控件无障碍名前缀（缺省 = typeKey；同屏多表单时区分） */
  labelPrefix?: string;
}

export function ConfigSchemaForm({
  typeKey,
  config,
  onChange,
  compact = false,
  labelPrefix,
}: ConfigSchemaFormProps) {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const detail = useDispatcherDetail(typeKey);
  // 区域列表 = config 内 geoListKeys 的选项源——仅 schema 含区域列表键才拉取（键集类分派器零多余请求）
  const regionLists = useRegionListsForPick(hasRegionListKey(detail.data?.configSchema));

  if (detail.isPending) {
    return <div {...stylex.props(styles.hintRow)}>{t("dispatchRules.common.loading")}</div>;
  }
  // 未注册 typeKey = 40435（目录服务详情面）——换分派器是唯一出路，不出重试；
  // 其余失败（网络 / 域模块缺位 50101）与空载同落「加载失败 + 重试」档
  const unregistered =
    detail.error instanceof ApiError && detail.error.code === DISPATCHER_TYPE_UNAVAILABLE_CODE;
  if (unregistered || detail.data === null) {
    return <FieldHint tone="danger">{t("dispatchRules.editor.configUnknown")}</FieldHint>;
  }
  if (detail.data === undefined) {
    return (
      <div {...stylex.props(styles.stackTight)}>
        <FieldHint tone="danger">{t("dispatchRules.editor.configLoadFailed")}</FieldHint>
        <div>
          <Button size="sm" variant="secondary" onClick={() => void detail.refetch()}>
            {t("dispatchRules.common.retry")}
          </Button>
        </div>
      </div>
    );
  }
  const data = detail.data;
  return (
    <ConfigSchemaFields
      typeKey={typeKey}
      data={data}
      config={config}
      onChange={onChange}
      regionLists={(regionLists.data ?? []).filter((list) => list.status === "ENABLED")}
      compact={compact}
      labelPrefix={labelPrefix ?? typeKey}
    />
  );
}

/* ---------- 字段区（detail 已载入——取数零依赖，单测直挂） ---------- */

export interface ConfigSchemaFieldsProps {
  typeKey: string;
  data: DetailData;
  config: Record<string, unknown>;
  onChange: (next: Record<string, unknown>) => void;
  regionLists: readonly RegionList[];
  compact?: boolean;
  labelPrefix: string;
}

export function ConfigSchemaFields({
  typeKey,
  data,
  config,
  onChange,
  regionLists,
  compact = false,
  labelPrefix,
}: ConfigSchemaFieldsProps) {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const views = configKeyViews(data.configSchema, data.mappableKeys);
  const rawProperties = (data.configSchema.properties ?? {}) as Record<string, RawProperty>;
  const extra = extraKeysOf(config, data.configSchema);
  const aliases = aliasMapOf(rawProperties);
  const setConfig = (key: string, value: unknown): void => {
    onChange(withConfigKey(config, key, value));
  };

  return (
    <div {...stylex.props(styles.stack)}>
      <div {...stylex.props(styles.keyHead)}>
        <KeyCap>{typeKey}</KeyCap>
        <span {...stylex.props(styles.labelInline)}>{data.title}</span>
        {!data.enabled && <Tag tone="muted">{t("dispatchRules.editor.dispatcherUnavailable")}</Tag>}
      </div>
      {views.length === 0 ? (
        <FieldHint>{t("dispatchRules.editor.configNone")}</FieldHint>
      ) : (
        <>
          {views.some((view) => view.mappable) && (
            <FieldHint>{t("dispatchRules.editor.mappableHint")}</FieldHint>
          )}
          {views.map((view) => (
            <div
              key={view.key}
              {...stylex.props(styles.stackCard, compact ? styles.keyRow : styles.keyCard)}
            >
              <div {...stylex.props(styles.keyHead)}>
                <span {...stylex.props(styles.keyTitle)}>{view.title}</span>
                <span {...stylex.props(styles.keyName)}>{view.key}</span>
                <Tag tone="violet">{view.typeLabel}</Tag>
                {view.mappable && <Tag tone="primary">{t("dispatchRules.editor.mappableTag")}</Tag>}
              </div>
              <ConfigControl
                view={view}
                raw={rawProperties[view.key]}
                value={config[view.key]}
                onSet={(value) => setConfig(view.key, value)}
                regionLists={regionLists}
                label={`${labelPrefix}.${view.key}`}
              />
            </div>
          ))}
          {Object.keys(config).length === 0 && (
            <FieldHint>{t("dispatchRules.editor.configAllEmpty")}</FieldHint>
          )}
        </>
      )}
      {extra.length > 0 && (
        <div {...stylex.props(styles.extraBlock)}>
          <span {...stylex.props(styles.extraTitle)}>
            {t("dispatchRules.editor.extraKeysTitle")}
          </span>
          <FieldHint>{t("dispatchRules.editor.extraKeysHint")}</FieldHint>
          <div {...stylex.props(styles.chipRow)}>
            {extra.map((key) => {
              const primary = aliases.get(key);
              return (
                <span key={key} {...stylex.props(styles.extraChip)}>
                  <span>{key}:</span>
                  <span {...stylex.props(styles.mono)}>{valueText(config[key])}</span>
                  {primary !== undefined && (
                    <span {...stylex.props(styles.aliasNote)}>
                      → {t("dispatchRules.editor.aliasOf", { key: primary })}
                    </span>
                  )}
                  <IconButton
                    size="xs"
                    aria-label={`${t("dispatchRules.editor.removeKey")} ${key}`}
                    onClick={() => setConfig(key, undefined)}
                  >
                    ✕
                  </IconButton>
                </span>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
}

/* ---------- configSchema 驱动控件（x-* 注解 → 控件形态；空值 = 删键 = 读投影变量） ---------- */

function ConfigControl({
  view,
  raw,
  value,
  onSet,
  regionLists,
  label,
}: {
  view: ConfigKeyView;
  raw: RawProperty | undefined;
  value: unknown;
  onSet: (value: unknown) => void;
  regionLists: readonly RegionList[];
  label: string;
}) {
  const { t } = useTranslation();
  switch (view.kind) {
    case "text":
      return (
        <div {...stylex.props(styles.keyControl)}>
          <Input
            value={textOf(value)}
            onChange={(next) => onSet(next === "" ? undefined : next)}
            ariaLabel={label}
            mono
          />
        </div>
      );
    case "number":
      return (
        <div {...stylex.props(styles.keyControl)}>
          <NumberField value={value} onSet={onSet} ariaLabel={label} />
        </div>
      );
    case "switch":
      return (
        <Switch
          checked={value === true}
          onChange={(next) => onSet(next ? true : undefined)}
          ariaLabel={label}
        />
      );
    case "enum-select":
      return (
        <div {...stylex.props(styles.keyControl)}>
          <Select
            value={textOf(value)}
            onChange={(next) => onSet(next === "" ? undefined : next)}
            options={view.enumValues.map((enumValue) => ({ value: enumValue, label: enumValue }))}
            placeholder={t("dispatchRules.editor.enumUnset")}
            ariaLabel={label}
          />
        </div>
      );
    case "script-multiline":
      return (
        <Textarea
          value={textOf(value)}
          onChange={(next) => onSet(next === "" ? undefined : next)}
          rows={4}
          mono
          ariaLabel={label}
        />
      );
    case "keyset-single":
      return (
        <ConfigKeySetInput single value={value} onSet={onSet} ariaLabel={label} placeholder="key" />
      );
    case "keyset-multi":
    case "tree-multi":
      return (
        <ConfigKeySetInput value={value} onSet={onSet} ariaLabel={label} placeholder="k1, k2" />
      );
    case "region-list-multi":
      return (
        <ConfigKeySetInput
          value={value}
          onSet={onSet}
          suggestions={regionLists}
          ariaLabel={label}
          placeholder="list-key"
        />
      );
    case "rows-editor":
      return (
        <RowsEditor raw={raw} value={value} onSet={onSet} regionLists={regionLists} label={label} />
      );
  }
}

/** 键集录入（逗号分隔 Input + 可删 chips + 区域列表建议下拉——单选形取首个 token；
 * 规则级地理限定 geoListKeys 选择器与 config 内键集控件同一实现） */
export function ConfigKeySetInput({
  single = false,
  value,
  onSet,
  suggestions,
  ariaLabel,
  placeholder,
}: {
  single?: boolean;
  value: unknown;
  onSet: (value: unknown) => void;
  suggestions?: readonly RegionList[];
  ariaLabel: string;
  placeholder?: string;
}) {
  const { t } = useTranslation();
  const keys = keySetOf(value);
  const apply = (next: string[]): void => {
    const deduped = [...new Set(next)];
    if (deduped.length === 0) {
      onSet(undefined);
      return;
    }
    onSet(single ? [deduped[0]!] : deduped);
  };
  return (
    <div {...stylex.props(styles.stackTight)}>
      <div {...stylex.props(styles.keyControl)}>
        <Input
          value={keys.join(", ")}
          onChange={(raw) => apply(splitKeys(raw))}
          ariaLabel={ariaLabel}
          placeholder={placeholder}
          mono
        />
      </div>
      {keys.length > 0 && (
        <div {...stylex.props(styles.chipRow)}>
          {keys.map((key, index) => (
            <ListRow
              key={`${key}-${index}`}
              variant="chip"
              aria-label={`${ariaLabel} ${key}`}
              onClick={() => apply(keys.filter((_, i) => i !== index))}
              style={{ fontFamily: "var(--kx-font-mono)", gap: 4 }}
            >
              {key}
              <span {...stylex.props(styles.chipX)}>✕</span>
            </ListRow>
          ))}
        </div>
      )}
      {suggestions !== undefined && suggestions.length > 0 && (
        <div {...stylex.props(styles.keyControl)}>
          <Select
            value=""
            onChange={(listKey) => {
              if (listKey !== "" && !keys.includes(listKey)) apply([...keys, listKey]);
            }}
            options={suggestions.map((list) => ({
              value: list.listKey,
              label: `${list.name} · ${list.listKey}`,
            }))}
            placeholder={t("dispatchRules.editor.geoPickLabel")}
            ariaLabel={`${ariaLabel} suggestions`}
          />
        </div>
      )}
    </div>
  );
}

/** 整数录入（本地态镜像——非数字中间态只留本地不上提；换型重播种由容器 key 承担） */
function NumberField({
  value,
  onSet,
  ariaLabel,
}: {
  value: unknown;
  onSet: (value: unknown) => void;
  ariaLabel: string;
}) {
  const [text, setText] = useState(() =>
    value === undefined || value === null ? "" : String(value),
  );
  const parsed = text.trim() === "" ? Number.NaN : Number(text);
  const invalid = text.trim() !== "" && !Number.isFinite(parsed);
  return (
    <Input
      type="number"
      step="1"
      value={text}
      invalid={invalid}
      ariaLabel={ariaLabel}
      onChange={(raw) => {
        setText(raw);
        if (raw.trim() === "") {
          onSet(undefined);
          return;
        }
        const n = Number(raw);
        if (Number.isFinite(n)) onSet(n);
      }}
    />
  );
}

/** 结构化行编辑（array<object>——expression routes；行内控件同 x-* 形态递归一套） */
function RowsEditor({
  raw,
  value,
  onSet,
  regionLists,
  label,
}: {
  raw: RawProperty | undefined;
  value: unknown;
  onSet: (value: unknown) => void;
  regionLists: readonly RegionList[];
  label: string;
}) {
  const { t } = useTranslation();
  const cellProperties = (raw?.items?.properties ?? {}) as Record<string, RawProperty>;
  const cells = Object.entries(cellProperties).map(([cellKey, property]) =>
    toKeyView(cellKey, property ?? {}, []),
  );
  const rows = Array.isArray(value)
    ? value.map((row) => (row !== null && typeof row === "object" ? { ...row } : {}))
    : [];
  const setRows = (next: Record<string, unknown>[]): void => {
    const kept = next.filter((row) => Object.keys(row).length > 0);
    onSet(kept.length === 0 ? undefined : kept);
  };
  const setCell = (rowIndex: number, cellKey: string, cellValue: unknown): void => {
    setRows(rows.map((row, i) => (i === rowIndex ? withConfigKey(row, cellKey, cellValue) : row)));
  };
  return (
    <div {...stylex.props(styles.stackCard)}>
      {rows.map((row, rowIndex) => (
        <div key={rowIndex} {...stylex.props(styles.rowCard)}>
          <div {...stylex.props(styles.rowHead)}>
            <span {...stylex.props(styles.labelInline)}>
              {t("dispatchRules.editor.rowsRowLabel", { row: rowIndex + 1 })}
            </span>
            <Button
              size="sm"
              variant="secondary"
              onClick={() => setRows(rows.filter((_, i) => i !== rowIndex))}
            >
              {t("dispatchRules.editor.removeStep")}
            </Button>
          </div>
          {cells.map((cell) => (
            <div key={cell.key} {...stylex.props(styles.stackTight)}>
              <div {...stylex.props(styles.keyHead)}>
                <span {...stylex.props(styles.mono)}>{cell.key}</span>
                <span {...stylex.props(styles.labelInline)}>{cell.title}</span>
              </div>
              <ConfigControl
                view={cell}
                raw={cellProperties[cell.key]}
                value={row[cell.key]}
                onSet={(cellValue) => setCell(rowIndex, cell.key, cellValue)}
                regionLists={regionLists}
                label={`${label}.r${rowIndex + 1}.${cell.key}`}
              />
            </div>
          ))}
        </div>
      ))}
      <div>
        <Button size="sm" variant="secondary" onClick={() => setRows([...rows, {}])}>
          {t("dispatchRules.editor.rowsAddRow")}
        </Button>
      </div>
    </div>
  );
}
