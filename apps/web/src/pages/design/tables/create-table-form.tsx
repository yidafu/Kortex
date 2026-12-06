// 新建表草稿表单（/design/tables/new 主体——路由布局方案 §5.3 模板 C：P4 + L1，M=960）：
// 基本信息 / 列定义 / 索引 / DDL 预览四卡 + sticky 底部操作条。校验与渲染的纯逻辑在 table-draft.ts，
// 本件只做状态编排（TanStack Form——表单状态机唯一选型）与呈现。
// 不包裹原生 <form>：文本框内 Enter 不触发隐式提交（注释框 Enter = 续行）。
import { ApiError } from "@kortex/api-client";
import {
  Button,
  Checkbox,
  Dialog,
  FieldHint,
  IconButton,
  Input,
  Panel,
  Select,
  Tag,
  toast,
} from "@kortex/ui";
import { useForm, useStore } from "@tanstack/react-form";
import { useBlocker, useNavigate } from "@tanstack/react-router";
import * as stylex from "@stylexjs/stylex";
import { useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { useTableMutations, useTables } from "./api";
import {
  COLUMN_TEMPLATES,
  COLUMN_TYPES,
  DECIMAL_PRECISION_MAX,
  LINK_TEMPLATE,
  TABLE_ROLES,
  VARCHAR_LENGTH_MAX,
  applyTemplate,
  defaultDraft,
  effectiveIndexName,
  emptyColumn,
  emptyIndex,
  flatIssues,
  hasIssues,
  isPristine,
  needsLinkColumn,
  renderCreateDdl,
  templateApplied,
  toCreatePayload,
  validateTableDraft,
  visibleIssuesOf,
  type ColumnCell,
  type ColumnFormValue,
  type IndexCell,
  type IndexFormValue,
  type Issue,
  type RowIssues,
} from "./table-draft";
import type { TableRole } from "./wire-types";

type TFn = (key: string, options?: Record<string, unknown>) => string;

const I18N = "design.tables.create.";

/** 后端 TableErrorCodes.TABLE_NAME_EXISTS——表名重名定位到表名字段 */
const TABLE_NAME_EXISTS = 40926;

/** useTables 全量档上限（api.ts size 同值）——清单满页则可能被截断，占用预检不可信即跳过 */
const TABLES_PAGE_SIZE = 200;

const ROLE_LABEL_KEY: Record<TableRole, string> = {
  MAIN: "roleMain",
  SUB: "roleSub",
  MANAGED: "roleManaged",
  ASSOC: "roleAssoc",
};

const ROLE_HINT_KEY: Record<TableRole, string> = {
  MAIN: "roleHintMain",
  SUB: "roleHintSub",
  MANAGED: "roleHintManaged",
  ASSOC: "roleHintAssoc",
};

/** 单元格标签键（行内问题前缀：列名 / 长度 / 精度 …） */
const CELL_LABEL_KEY: Record<ColumnCell | IndexCell, string> = {
  columnName: "colName",
  length: "lengthLabel",
  precision: "precisionLabel",
  scale: "scaleLabel",
  indexName: "indexName",
  columns: "indexColumns",
};

/** 行内问题的呈现顺序 */
const COLUMN_CELLS: readonly ColumnCell[] = ["columnName", "length", "precision", "scale"];
const INDEX_CELLS: readonly IndexCell[] = ["indexName", "columns"];

const styles = stylex.create({
  wrap: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    minWidth: 0,
    width: "100%",
  },
  banner: {
    alignItems: "center",
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    display: "flex",
    fontSize: 12.5,
    padding: "8px 12px",
  },
  strip: {
    alignItems: "center",
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    display: "flex",
    flexWrap: "wrap",
    fontSize: 12.5,
    gap: 8,
    justifyContent: "space-between",
    padding: "8px 12px",
  },
  grid2: {
    display: "grid",
    gap: "12px 16px",
    gridTemplateColumns: "repeat(2, minmax(0, 1fr))",
    "@media (max-width: 1279px)": {
      gridTemplateColumns: "minmax(0, 1fr)",
    },
  },
  field: {
    display: "flex",
    flexDirection: "column",
    gap: 4,
    minWidth: 0,
  },
  label: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  required: {
    color: "var(--kx-danger)",
    marginRight: 2,
  },
  ok: {
    color: "var(--kx-success)",
  },
  // —— 可编辑网格：表头行、平台行与数据行共用同一列模板（列对齐），行内问题通栏回显 ——
  colGrid: {
    alignItems: "center",
    columnGap: 8,
    display: "grid",
    gridTemplateColumns: "minmax(150px, 1fr) 124px 204px 48px minmax(170px, 1.15fr) 44px",
  },
  idxGrid: {
    alignItems: "center",
    columnGap: 8,
    display: "grid",
    gridTemplateColumns: "minmax(250px, 1.1fr) 64px minmax(240px, 1fr) 44px",
  },
  head: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    borderTopColor: "var(--kx-border)",
    borderTopStyle: "solid",
    borderTopWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "6px 8px",
    textAlign: "left",
  },
  headCheck: {
    textAlign: "center",
  },
  row: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    padding: "4px 0",
    rowGap: 4,
  },
  cell: {
    minWidth: 0,
    paddingInline: 8,
  },
  cellCheck: {
    alignItems: "center",
    display: "flex",
    fontSize: 12.5,
    gap: 6,
    justifyContent: "center",
  },
  params: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    fontSize: 12,
    gap: 4,
  },
  locked: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12.5,
    padding: "6px 0",
  },
  mono: {
    fontFamily: "var(--kx-font-mono)",
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  cellActions: {
    display: "flex",
    justifyContent: "center",
  },
  issueLine: {
    color: "var(--kx-danger)",
    display: "flex",
    flexWrap: "wrap",
    fontSize: 12,
    gridColumn: "1 / -1",
    paddingInline: 8,
    rowGap: 2,
  },
  issueItem: {
    marginRight: 12,
  },
  sectionIssues: {
    color: "var(--kx-danger)",
    display: "flex",
    flexDirection: "column",
    fontSize: 12,
    gap: 2,
  },
  // 网格外层：窄视口（左栏展开的 1024 档）列模板最小宽超出卡体时在卡内横向滚动，不外溢到文档
  gridClip: {
    overflowX: "auto",
  },
  gridFoot: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    flexWrap: "wrap",
    fontSize: 12,
    gap: 6,
    paddingTop: 8,
  },
  chips: {
    display: "flex",
    flexWrap: "wrap",
    gap: 4,
  },
  emptyRow: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12.5,
    padding: "16px 8px",
    textAlign: "center",
  },
  ddl: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    lineHeight: 1.6,
    margin: 0,
    maxHeight: 280,
    overflow: "auto",
    padding: "10px 12px",
    whiteSpace: "pre",
  },
  // sticky 底部操作条（模板 C）：左右 -24 出血抵消页面内边距、底部吃掉页面 24 内边距（滚动到底不留缝）
  stickyBar: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderTopColor: "var(--kx-border)",
    borderTopStyle: "solid",
    borderTopWidth: 1,
    bottom: 0,
    display: "flex",
    gap: 12,
    justifyContent: "space-between",
    margin: "12px -24px -24px",
    padding: "12px 24px",
    position: "sticky",
    zIndex: 5,
  },
  summary: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  summaryIssues: {
    color: "var(--kx-danger)",
    fontWeight: 500,
  },
  actions: {
    display: "flex",
    gap: 8,
  },
});

/** 服务端错误 → 呈现位映射：横幅常显；字段级明细归位到表名 / 列定义 / 索引 */
interface ServerErrorView {
  banner: string;
  tableName: string | null;
  columns: string[];
  indexes: string[];
}

function describeServerError(err: unknown, t: TFn): ServerErrorView {
  const detail = err instanceof ApiError ? `${err.message}（${err.code}）` : String(err);
  const view: ServerErrorView = {
    banner: t(`${I18N}failed`, { message: detail }),
    tableName: null,
    columns: [],
    indexes: [],
  };
  if (!(err instanceof ApiError)) return view;
  if (err.code === TABLE_NAME_EXISTS) view.tableName = err.message;
  for (const issue of err.issues) {
    if (issue.field === "tableName") view.tableName = issue.message;
    else if (issue.field === "indexes") view.indexes.push(issue.message);
    else view.columns.push(issue.message);
  }
  return view;
}

/** 单元格输入的 DOM id（续行聚焦 / 首个问题聚焦按定位键寻址） */
const cellId = (rowId: string, cell: string): string => `tc-${rowId}-${cell}`;

const domIdOfIssue = (key: string): string => `tc-${key.replace(":", "-")}`;

/** 行内问题回显（通栏一行：标签 + 消息；仅呈现已可见的问题） */
function IssueLine<C extends ColumnCell | IndexCell>({
  rowId,
  cells,
  order,
  visibleKeys,
}: {
  rowId: string;
  cells: Partial<Record<C, Issue>>;
  order: readonly C[];
  visibleKeys: ReadonlySet<string>;
}) {
  const { t } = useTranslation();
  const shown = order.filter(
    (cell) => cells[cell] !== undefined && visibleKeys.has(`${rowId}:${cell}`),
  );
  if (shown.length === 0) return null;
  return (
    <div {...stylex.props(styles.issueLine)}>
      {shown.map((cell) => {
        const issue = cells[cell] as Issue;
        return (
          <span key={cell} {...stylex.props(styles.issueItem)} role="alert">
            {t(`${I18N}${CELL_LABEL_KEY[cell]}`)}：{t(`${I18N}issue.${issue.key}`, issue.params)}
          </span>
        );
      })}
    </div>
  );
}

function RemoveButton({ label, onClick }: { label: string; onClick: () => void }) {
  return (
    <IconButton variant="danger" size="md" aria-label={label} title={label} onClick={onClick}>
      <span aria-hidden="true">×</span>
    </IconButton>
  );
}

interface ColumnRowProps {
  index: number;
  col: ColumnFormValue;
  rowIssues: RowIssues<ColumnCell> | undefined;
  visibleKeys: ReadonlySet<string>;
  onChange: (patch: Partial<ColumnFormValue>) => void;
  onRemove: () => void;
  /** 注释框 Enter = 在本行后插入新行并聚焦其列名 */
  onAddAfter: () => void;
  onBlur: (cell: ColumnCell) => void;
}

function ColumnRow({
  index,
  col,
  rowIssues,
  visibleKeys,
  onChange,
  onRemove,
  onAddAfter,
  onBlur,
}: ColumnRowProps) {
  const { t } = useTranslation();
  const aria = (label: string): string => `${t(`${I18N}nthColumn`, { n: index + 1 })} · ${label}`;
  const cells = rowIssues?.cells;
  const invalid = (cell: ColumnCell): boolean =>
    cells?.[cell] !== undefined && visibleKeys.has(`${col.rowId}:${cell}`);
  return (
    <div {...stylex.props(styles.colGrid, styles.row)}>
      <div {...stylex.props(styles.cell)}>
        <Input
          id={cellId(col.rowId, "columnName")}
          value={col.columnName}
          onChange={(columnName) => {
            onChange({ columnName });
          }}
          onBlur={() => {
            onBlur("columnName");
          }}
          mono
          invalid={invalid("columnName")}
          ariaLabel={aria(t(`${I18N}colName`))}
          placeholder={t(`${I18N}colNamePlaceholder`)}
        />
      </div>
      <div {...stylex.props(styles.cell)}>
        <Select
          value={col.columnType}
          onChange={(columnType) => {
            onChange({ columnType: columnType as ColumnFormValue["columnType"] });
          }}
          options={COLUMN_TYPES.map((type) => ({ value: type, label: type }))}
          mono
          ariaLabel={aria(t(`${I18N}colType`))}
        />
      </div>
      <div {...stylex.props(styles.cell, styles.params)}>
        {col.columnType === "varchar" && (
          <>
            <span>{t(`${I18N}lengthLabel`)}</span>
            <Input
              id={cellId(col.rowId, "length")}
              type="number"
              min={1}
              max={VARCHAR_LENGTH_MAX}
              width={72}
              value={col.length}
              onChange={(length) => {
                onChange({ length });
              }}
              onBlur={() => {
                onBlur("length");
              }}
              mono
              invalid={invalid("length")}
              ariaLabel={aria(t(`${I18N}lengthLabel`))}
            />
          </>
        )}
        {col.columnType === "decimal" && (
          <>
            <span>{t(`${I18N}precisionLabel`)}</span>
            <Input
              id={cellId(col.rowId, "precision")}
              type="number"
              min={1}
              max={DECIMAL_PRECISION_MAX}
              width={56}
              value={col.precision}
              onChange={(precision) => {
                onChange({ precision });
              }}
              onBlur={() => {
                onBlur("precision");
              }}
              mono
              invalid={invalid("precision")}
              ariaLabel={aria(t(`${I18N}precisionLabel`))}
            />
            <span>{t(`${I18N}scaleLabel`)}</span>
            <Input
              id={cellId(col.rowId, "scale")}
              type="number"
              min={0}
              max={DECIMAL_PRECISION_MAX}
              width={56}
              value={col.scale}
              onChange={(scale) => {
                onChange({ scale });
              }}
              onBlur={() => {
                onBlur("scale");
              }}
              mono
              invalid={invalid("scale")}
              ariaLabel={aria(t(`${I18N}scaleLabel`))}
            />
          </>
        )}
        {col.columnType !== "varchar" && col.columnType !== "decimal" && (
          <span {...stylex.props(styles.muted)}>—</span>
        )}
      </div>
      <div {...stylex.props(styles.cell, styles.cellCheck)}>
        <Checkbox
          checked={col.nullable}
          aria-label={aria(t(`${I18N}colNullable`))}
          onChange={(nullable) => {
            onChange({ nullable });
          }}
        />
      </div>
      <div {...stylex.props(styles.cell)}>
        <Input
          id={cellId(col.rowId, "comment")}
          value={col.comment}
          onChange={(comment) => {
            onChange({ comment });
          }}
          onKeyDown={(event) => {
            if (event.key === "Enter") {
              event.preventDefault();
              onAddAfter();
            }
          }}
          ariaLabel={aria(t(`${I18N}colComment`))}
          placeholder={t(`${I18N}colCommentPlaceholder`)}
        />
      </div>
      <div {...stylex.props(styles.cell, styles.cellActions)}>
        <RemoveButton label={t(`${I18N}removeColumn`)} onClick={onRemove} />
      </div>
      {cells !== undefined && (
        <IssueLine rowId={col.rowId} cells={cells} order={COLUMN_CELLS} visibleKeys={visibleKeys} />
      )}
    </div>
  );
}

interface IndexRowProps {
  index: number;
  idx: IndexFormValue;
  tableName: string;
  rowIssues: RowIssues<IndexCell> | undefined;
  visibleKeys: ReadonlySet<string>;
  onChange: (patch: Partial<IndexFormValue>) => void;
  onRemove: () => void;
  onBlur: (cell: IndexCell) => void;
}

function IndexRow({
  index,
  idx,
  tableName,
  rowIssues,
  visibleKeys,
  onChange,
  onRemove,
  onBlur,
}: IndexRowProps) {
  const { t } = useTranslation();
  const aria = (label: string): string => `${t(`${I18N}nthIndex`, { n: index + 1 })} · ${label}`;
  const cells = rowIssues?.cells;
  return (
    <div {...stylex.props(styles.idxGrid, styles.row)}>
      <div {...stylex.props(styles.cell)}>
        <Input
          id={cellId(idx.rowId, "indexName")}
          value={idx.indexName}
          onChange={(indexName) => {
            onChange({ indexName });
          }}
          onBlur={() => {
            onBlur("indexName");
          }}
          mono
          invalid={cells?.indexName !== undefined && visibleKeys.has(`${idx.rowId}:indexName`)}
          ariaLabel={aria(t(`${I18N}indexName`))}
          placeholder={t(`${I18N}indexNameAuto`, {
            name: effectiveIndexName(idx, tableName),
          })}
        />
      </div>
      <div {...stylex.props(styles.cell, styles.cellCheck)}>
        <Checkbox
          checked={idx.unique}
          aria-label={aria(t(`${I18N}indexUnique`))}
          onChange={(unique) => {
            onChange({ unique });
          }}
        />
      </div>
      <div {...stylex.props(styles.cell)}>
        <Input
          id={cellId(idx.rowId, "columns")}
          value={idx.columnsText}
          onChange={(columnsText) => {
            onChange({ columnsText });
          }}
          onBlur={() => {
            onBlur("columns");
          }}
          mono
          invalid={cells?.columns !== undefined && visibleKeys.has(`${idx.rowId}:columns`)}
          ariaLabel={aria(t(`${I18N}indexColumns`))}
          placeholder={t(`${I18N}indexColumnsPlaceholder`)}
        />
      </div>
      <div {...stylex.props(styles.cell, styles.cellActions)}>
        <RemoveButton label={t(`${I18N}removeIndex`)} onClick={onRemove} />
      </div>
      {cells !== undefined && (
        <IssueLine rowId={idx.rowId} cells={cells} order={INDEX_CELLS} visibleKeys={visibleKeys} />
      )}
    </div>
  );
}

export function CreateTableForm({ onCreated }: { onCreated: (tableName: string) => void }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { create } = useTableMutations();
  const tablesQuery = useTables();
  // defaultValues 须引用稳定：form-core update() 在 defaultValues 深比较变化且表单未触碰时会重置值
  const [initialDraft] = useState(defaultDraft);
  /** 失焦触碰过的定位键（「必填」类问题的呈现闸） */
  const [touched, setTouched] = useState<ReadonlySet<string>>(() => new Set());
  /** 提交尝试后置位：全部问题呈现 */
  const [showAll, setShowAll] = useState(false);
  const [serverError, setServerError] = useState<ServerErrorView | null>(null);
  const [leavePrompt, setLeavePrompt] = useState<{ leave: () => void; stay: () => void } | null>(
    null,
  );
  const createdRef = useRef(false);

  const form = useForm({
    defaultValues: initialDraft,
    onSubmit: async ({ value }) => {
      const payload = toCreatePayload(value);
      try {
        await create.mutateAsync(payload);
        createdRef.current = true;
        toast(t(`${I18N}success`), "success");
        onCreated(payload.tableName);
      } catch (err) {
        setServerError(describeServerError(err, t));
      }
    },
  });
  const values = useStore(form.store, (state) => state.values);

  const dirty = !isPristine(values);
  const tableName = values.tableName.trim();
  // 表名占用预检：清单取到且未满页才可信
  const existingNames =
    tablesQuery.data !== undefined && tablesQuery.data.length < TABLES_PAGE_SIZE
      ? new Set(tablesQuery.data.map((entry) => entry.tableName))
      : null;
  const issues = validateTableDraft(values, { existingNames });
  const visible = visibleIssuesOf(issues, values, touched, showAll);
  const visibleKeys = new Set(visible.map((at) => at.key));
  const columnIssues = new Map(issues.columns.map((row) => [row.rowId, row]));
  const indexIssues = new Map(issues.indexes.map((row) => [row.rowId, row]));

  const touch = (key: string) => (): void => {
    setTouched((prev) => (prev.has(key) ? prev : new Set([...prev, key])));
  };

  const setColumnsAndIndexes = (next: {
    columns: ColumnFormValue[];
    indexes: IndexFormValue[];
  }): void => {
    form.setFieldValue("columns", next.columns);
    form.setFieldValue("indexes", next.indexes);
  };

  /** 新行落 DOM 后聚焦指定单元格 */
  const focusCell = (rowId: string, cell: string): void => {
    window.setTimeout(() => {
      document.getElementById(cellId(rowId, cell))?.focus();
    }, 0);
  };

  // 未保存离开拦截（模板 C 双通道）：站内导航经 useBlocker 弹确认，关 / 刷新走 beforeunload
  useBlocker({
    shouldBlockFn: () => {
      if (createdRef.current || !dirty) return false;
      return new Promise<boolean>((resolve) => {
        setLeavePrompt({
          leave: () => {
            setLeavePrompt(null);
            resolve(false);
          },
          stay: () => {
            setLeavePrompt(null);
            resolve(true);
          },
        });
      });
    },
    enableBeforeUnload: () => dirty && !createdRef.current,
  });

  const submit = (): void => {
    setServerError(null);
    if (hasIssues(issues)) {
      setShowAll(true);
      // 等全部问题呈现后聚焦首个问题（表单级问题无输入位，跳过）
      window.setTimeout(() => {
        const first = flatIssues(issues).find((at) => at.key !== "form");
        if (first !== undefined) document.getElementById(domIdOfIssue(first.key))?.focus();
      }, 0);
      return;
    }
    void form.handleSubmit();
  };

  const copyDdl = (): void => {
    const write =
      typeof navigator === "undefined"
        ? undefined
        : navigator.clipboard?.writeText(renderCreateDdl(values));
    if (write === undefined) return;
    write
      .then(() => {
        toast(t(`${I18N}ddlCopied`), "success");
      })
      .catch(() => {
        toast(t(`${I18N}ddlCopyFailed`), "danger");
      });
  };

  const tableNameMessage =
    issues.tableName !== null && visibleKeys.has("tableName")
      ? t(`${I18N}issue.${issues.tableName.key}`, issues.tableName.params)
      : (serverError?.tableName ?? null);
  const displayNameMessage =
    issues.displayName !== null && visibleKeys.has("displayName")
      ? t(`${I18N}issue.${issues.displayName.key}`)
      : null;
  // 表名形态合法且占用清单可信——才给「表名可用」结论
  const nameCheckable = existingNames !== null && issues.tableName === null && tableName !== "";

  return (
    <div {...stylex.props(styles.wrap)}>
      {serverError !== null && (
        <div {...stylex.props(styles.banner)} role="alert">
          {serverError.banner}
        </div>
      )}

      <Panel title={t(`${I18N}sectionBasic`)}>
        <div {...stylex.props(styles.grid2)}>
          <div {...stylex.props(styles.field)}>
            <span {...stylex.props(styles.label)}>
              <span {...stylex.props(styles.required)} aria-hidden="true">
                *
              </span>
              {t(`${I18N}tableName`)}
            </span>
            <form.Field name="tableName">
              {(field) => (
                <Input
                  id="tc-tableName"
                  value={field.state.value}
                  onChange={(next) => {
                    void field.handleChange(next);
                  }}
                  onBlur={touch("tableName")}
                  mono
                  invalid={tableNameMessage !== null}
                  ariaLabel={t(`${I18N}tableName`)}
                  placeholder={t(`${I18N}tableNamePlaceholder`)}
                />
              )}
            </form.Field>
            {tableNameMessage !== null ? (
              <FieldHint tone="danger">{tableNameMessage}</FieldHint>
            ) : (
              <FieldHint>
                {t(`${I18N}tableNameHint`)}
                {nameCheckable && (
                  <>
                    {" · "}
                    <span {...stylex.props(styles.ok)}>{t(`${I18N}tableNameAvailable`)}</span>
                  </>
                )}
              </FieldHint>
            )}
          </div>
          <div {...stylex.props(styles.field)}>
            <span {...stylex.props(styles.label)}>{t(`${I18N}displayName`)}</span>
            <form.Field name="displayName">
              {(field) => (
                <Input
                  id="tc-displayName"
                  value={field.state.value}
                  onChange={(next) => {
                    void field.handleChange(next);
                  }}
                  onBlur={touch("displayName")}
                  invalid={displayNameMessage !== null}
                  ariaLabel={t(`${I18N}displayName`)}
                  placeholder={t(`${I18N}displayNamePlaceholder`)}
                />
              )}
            </form.Field>
            {displayNameMessage !== null ? (
              <FieldHint tone="danger">{displayNameMessage}</FieldHint>
            ) : (
              <FieldHint>{t(`${I18N}displayNameHint`)}</FieldHint>
            )}
          </div>
          <div {...stylex.props(styles.field)}>
            <span {...stylex.props(styles.label)}>{t(`${I18N}role`)}</span>
            <form.Field name="role">
              {(field) => (
                <Select
                  value={field.state.value}
                  onChange={(next) => {
                    void field.handleChange(next as TableRole);
                  }}
                  options={TABLE_ROLES.map((role) => ({
                    value: role,
                    label: t(`${I18N}${ROLE_LABEL_KEY[role]}`),
                  }))}
                  ariaLabel={t(`${I18N}role`)}
                />
              )}
            </form.Field>
            <FieldHint>{t(`${I18N}${ROLE_HINT_KEY[values.role]}`)}</FieldHint>
          </div>
        </div>
      </Panel>

      <form.Field name="indexes">
        {(indexesField) => (
          <form.Field name="columns">
            {(columnsField) => {
              const columns = columnsField.state.value;
              const addColumn = (at: number): void => {
                const added = emptyColumn();
                if (at >= columns.length) columnsField.pushValue(added);
                else columnsField.insertValue(at, added);
                focusCell(added.rowId, "columnName");
              };
              return (
                <>
                  <Panel
                    title={t(`${I18N}sectionColumns`)}
                    hint={t(`${I18N}columnsHint`, { n: columns.length })}
                  >
                    {serverError !== null && serverError.columns.length > 0 && (
                      <div {...stylex.props(styles.sectionIssues)} role="alert">
                        <span>{t(`${I18N}serverIssuesTitle`)}</span>
                        {serverError.columns.map((message) => (
                          <span key={message}>· {message}</span>
                        ))}
                      </div>
                    )}
                    {needsLinkColumn(values) && (
                      <div {...stylex.props(styles.strip)} role="status">
                        <span>
                          {t(
                            values.role === "MAIN" ? `${I18N}linkStripMain` : `${I18N}linkStripSub`,
                          )}
                        </span>
                        <Button
                          size="sm"
                          onClick={() => {
                            setColumnsAndIndexes(applyTemplate(values, LINK_TEMPLATE));
                          }}
                        >
                          {t(`${I18N}linkFix`)}
                        </Button>
                      </div>
                    )}
                    <div {...stylex.props(styles.gridClip)}>
                      <div {...stylex.props(styles.colGrid)}>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}colName`)}</span>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}colType`)}</span>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}colParams`)}</span>
                        <span {...stylex.props(styles.head, styles.headCheck)}>
                          {t(`${I18N}colNullable`)}
                        </span>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}colComment`)}</span>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}colActions`)}</span>
                      </div>
                      {/* 平台注入主键：DDL 渲染自动带，建模定义不可重复声明（校验拦）——置顶只读行示明 */}
                      <div
                        {...stylex.props(styles.colGrid, styles.locked)}
                        title={t(`${I18N}platformLocked`)}
                      >
                        <span {...stylex.props(styles.cell, styles.mono)}>id</span>
                        <span {...stylex.props(styles.cell, styles.mono)}>bigint</span>
                        <span {...stylex.props(styles.cell, styles.muted)}>—</span>
                        <span {...stylex.props(styles.cell, styles.cellCheck)}>
                          {t(`${I18N}notNullable`)}
                        </span>
                        <span {...stylex.props(styles.cell)}>{t(`${I18N}platformIdComment`)}</span>
                        <span {...stylex.props(styles.cell, styles.cellActions)}>
                          <Tag tone="muted">{t(`${I18N}platformTag`)}</Tag>
                        </span>
                      </div>
                      {columns.length === 0 && (
                        <div {...stylex.props(styles.emptyRow)}>{t(`${I18N}columnsEmpty`)}</div>
                      )}
                      {columns.map((col, index) => (
                        <form.Field key={col.rowId} name={`columns[${index}]` as const}>
                          {(field) => (
                            <ColumnRow
                              index={index}
                              col={field.state.value}
                              rowIssues={columnIssues.get(col.rowId)}
                              visibleKeys={visibleKeys}
                              onChange={(patch) => {
                                void field.handleChange({ ...field.state.value, ...patch });
                              }}
                              onRemove={() => {
                                columnsField.removeValue(index);
                              }}
                              onAddAfter={() => {
                                addColumn(index + 1);
                              }}
                              onBlur={(cell) => {
                                touch(`${col.rowId}:${cell}`)();
                              }}
                            />
                          )}
                        </form.Field>
                      ))}
                      <div {...stylex.props(styles.gridFoot)}>
                        <Button size="sm" onClick={() => addColumn(columns.length)}>
                          {t(`${I18N}addColumn`)}
                        </Button>
                        <span>{t(`${I18N}quickInsert`)}</span>
                        <span {...stylex.props(styles.chips)}>
                          {COLUMN_TEMPLATES.map((template) => {
                            const applied = templateApplied(values, template);
                            return (
                              // 置灰原因经外层 title 给出（Button 不透传原生属性）
                              <span
                                key={template.key}
                                title={applied ? t(`${I18N}tplApplied`) : undefined}
                              >
                                <Button
                                  size="sm"
                                  variant="ghost"
                                  disabled={applied}
                                  onClick={() => {
                                    setColumnsAndIndexes(applyTemplate(values, template));
                                  }}
                                >
                                  {t(`${I18N}tpl.${template.key}`)}
                                </Button>
                              </span>
                            );
                          })}
                        </span>
                      </div>
                      <FieldHint>{t(`${I18N}enterHint`)}</FieldHint>
                    </div>
                  </Panel>

                  <Panel
                    title={t(`${I18N}sectionIndexes`)}
                    hint={t(`${I18N}indexesHint`, { n: indexesField.state.value.length })}
                  >
                    {serverError !== null && serverError.indexes.length > 0 && (
                      <div {...stylex.props(styles.sectionIssues)} role="alert">
                        <span>{t(`${I18N}serverIssuesTitle`)}</span>
                        {serverError.indexes.map((message) => (
                          <span key={message}>· {message}</span>
                        ))}
                      </div>
                    )}
                    <div {...stylex.props(styles.gridClip)}>
                      <div {...stylex.props(styles.idxGrid)}>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}indexName`)}</span>
                        <span {...stylex.props(styles.head, styles.headCheck)}>
                          {t(`${I18N}indexUnique`)}
                        </span>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}indexColumns`)}</span>
                        <span {...stylex.props(styles.head)}>{t(`${I18N}colActions`)}</span>
                      </div>
                      {indexesField.state.value.length === 0 && (
                        <div {...stylex.props(styles.emptyRow)}>{t(`${I18N}indexesEmpty`)}</div>
                      )}
                      {indexesField.state.value.map((idx, index) => (
                        <form.Field key={idx.rowId} name={`indexes[${index}]` as const}>
                          {(field) => (
                            <IndexRow
                              index={index}
                              idx={field.state.value}
                              tableName={tableName}
                              rowIssues={indexIssues.get(idx.rowId)}
                              visibleKeys={visibleKeys}
                              onChange={(patch) => {
                                void field.handleChange({ ...field.state.value, ...patch });
                              }}
                              onRemove={() => {
                                indexesField.removeValue(index);
                              }}
                              onBlur={(cell) => {
                                touch(`${idx.rowId}:${cell}`)();
                              }}
                            />
                          )}
                        </form.Field>
                      ))}
                    </div>
                    <div {...stylex.props(styles.gridFoot)}>
                      <Button
                        size="sm"
                        onClick={() => {
                          const added = emptyIndex();
                          indexesField.pushValue(added);
                          focusCell(added.rowId, "indexName");
                        }}
                      >
                        {t(`${I18N}addIndex`)}
                      </Button>
                    </div>
                    <FieldHint>{t(`${I18N}indexColumnsHint`)}</FieldHint>
                  </Panel>
                </>
              );
            }}
          </form.Field>
        )}
      </form.Field>

      <Panel
        title={t(`${I18N}sectionDdl`)}
        hint={t(`${I18N}ddlHint`)}
        actions={
          <Button size="sm" variant="ghost" onClick={copyDdl}>
            {t(`${I18N}ddlCopy`)}
          </Button>
        }
      >
        <pre {...stylex.props(styles.ddl)}>{renderCreateDdl(values)}</pre>
      </Panel>

      {/* sticky 底部操作条（模板 C：取消在左、主操作最右） */}
      <div {...stylex.props(styles.stickyBar)}>
        <span {...stylex.props(styles.summary)}>
          {t(`${I18N}summary`, {
            columns: values.columns.length,
            indexes: values.indexes.length,
          })}
          {visible.length > 0 && (
            <span {...stylex.props(styles.summaryIssues)}>
              {" · "}
              {t(`${I18N}summaryIssues`, { n: visible.length })}
            </span>
          )}
        </span>
        <div {...stylex.props(styles.actions)}>
          <Button
            variant="secondary"
            onClick={() => {
              void navigate({ to: "/design/tables" });
            }}
          >
            {t(`${I18N}cancel`)}
          </Button>
          <Button variant="primary" disabled={create.isPending} onClick={submit}>
            {create.isPending ? t(`${I18N}submitting`) : t(`${I18N}submit`)}
          </Button>
        </div>
      </div>

      <Dialog
        open={leavePrompt !== null}
        onOpenChange={(open) => {
          if (!open) leavePrompt?.stay();
        }}
        title={t(`${I18N}leaveTitle`)}
        footer={
          <>
            <Button variant="secondary" onClick={() => leavePrompt?.stay()}>
              {t(`${I18N}leaveStay`)}
            </Button>
            <Button variant="danger" onClick={() => leavePrompt?.leave()}>
              {t(`${I18N}leaveConfirm`)}
            </Button>
          </>
        }
      >
        {t(`${I18N}leaveBody`)}
      </Dialog>
    </div>
  );
}
