// 新建表草稿纯逻辑层（无 React / 无 DOM）：表单值形态、即时校验、提交载荷、DDL 预览、平台列与列模板。
// 校验规则镜像后端 modeling.table TableValidator（42248 为权威闸，前端同形预检避免必败请求）；
// 校验产物 = 消息键 + 插值参数（文案归组件侧 i18n），组件消费面 = create-table-form.tsx。
import type { PgColumnType, TableRole } from "./wire-types";

type TableCreate = import("@kortex/api-client").components["schemas"]["TableCreate"];

/** 标识符形态：小写字母开头，小写字母 / 数字 / 下划线，≤63 字符（后端 IDENTIFIER_PATTERN 同值） */
export const IDENTIFIER_PATTERN = /^[a-z][a-z0-9_]{0,62}$/;

/**
 * PG 保留字（R ∪ T 类 101 项）——镜像 @kortex/form-designer 的 SQL_KEYWORDS（字段键末段即物理列名，
 * 同一清单），table-draft.test 与源清单逐项锚定，漂移即红。生产侧不直接 import 设计器包：
 * 其根入口仅 `.`，引用会把这个轻页面绑进设计器整包 chunk。后端取本集的高频子集作权威闸。
 */
export const RESERVED_WORDS: ReadonlySet<string> = new Set([
  "all",
  "analyse",
  "analyze",
  "and",
  "any",
  "array",
  "as",
  "asc",
  "asymmetric",
  "both",
  "case",
  "cast",
  "check",
  "collate",
  "column",
  "constraint",
  "create",
  "current_catalog",
  "current_date",
  "current_role",
  "current_time",
  "current_timestamp",
  "current_user",
  "default",
  "deferrable",
  "desc",
  "distinct",
  "do",
  "else",
  "end",
  "except",
  "false",
  "fetch",
  "for",
  "foreign",
  "from",
  "grant",
  "group",
  "having",
  "in",
  "initially",
  "intersect",
  "into",
  "lateral",
  "leading",
  "limit",
  "localtime",
  "localtimestamp",
  "not",
  "null",
  "offset",
  "on",
  "only",
  "or",
  "order",
  "placing",
  "primary",
  "references",
  "returning",
  "select",
  "session_user",
  "some",
  "symmetric",
  "system_user",
  "table",
  "then",
  "to",
  "trailing",
  "true",
  "union",
  "unique",
  "user",
  "using",
  "variadic",
  "when",
  "where",
  "window",
  "with",
  "authorization",
  "binary",
  "collation",
  "concurrently",
  "cross",
  "current_schema",
  "freeze",
  "full",
  "ilike",
  "inner",
  "is",
  "isnull",
  "join",
  "left",
  "like",
  "natural",
  "notnull",
  "outer",
  "overlaps",
  "right",
  "similar",
  "tablesample",
  "verbose",
]);

/** 类型调色板（契约 PgColumnType 封闭集 11 值） */
export const COLUMN_TYPES: readonly PgColumnType[] = [
  "varchar",
  "text",
  "smallint",
  "int",
  "bigint",
  "decimal",
  "boolean",
  "date",
  "timestamp",
  "timestamptz",
  "jsonb",
];

export const TABLE_ROLES: readonly TableRole[] = ["MAIN", "SUB", "MANAGED", "ASSOC"];

/** 平台注入主键：DDL 渲染自动带 id bigint IDENTITY PRIMARY KEY，建模定义中重复声明会致建表语句列重名 */
export const PLATFORM_PRIMARY = "id";

/** 链接列（建模声明列）：表单数据按它归属工单、由网关写入——成员表缺失则运行态行原语不可用 */
export const LINK_COLUMN = "business_key";

/** 乐观锁列（声明即能力：更新时网关自增 / CAS；DDL 渲染不支持默认值，故须可空） */
export const VERSION_COLUMN = "version_no";

/** 逻辑删除列（声明即能力：删除为置位标记而非物理删除） */
export const DELETED_COLUMN = "deleted";

/** 列类型取值域（后端 TableValidator 同值） */
export const VARCHAR_LENGTH_MAX = 1024;
export const DECIMAL_PRECISION_MAX = 38;

/** 显示名长度上限（契约 TableCreate.displayName maxLength） */
export const DISPLAY_NAME_MAX = 128;

export interface ColumnFormValue {
  /** 行标识——仅前端 key 与触碰追踪用，不进载荷 */
  rowId: string;
  columnName: string;
  columnType: PgColumnType;
  length: string;
  precision: string;
  scale: string;
  nullable: boolean;
  comment: string;
}

export interface IndexFormValue {
  rowId: string;
  /** 留空 = 按表名与索引列自动命名（effectiveIndexName） */
  indexName: string;
  unique: boolean;
  /** 列成员文本：逗号分隔，书写顺序即索引列序 */
  columnsText: string;
}

export interface TableDraftValue {
  tableName: string;
  displayName: string;
  role: TableRole;
  columns: ColumnFormValue[];
  indexes: IndexFormValue[];
}

type ColumnDef = Omit<ColumnFormValue, "rowId">;

let rowSeq = 0;

/** 行标识——同一次挂载内单调递增即可（键稳定性 / 触碰追踪，不做持久化） */
export function nextRowId(): string {
  rowSeq += 1;
  return `r${rowSeq}`;
}

export function emptyColumn(): ColumnFormValue {
  return { ...columnDef(""), rowId: nextRowId() };
}

export function emptyIndex(): IndexFormValue {
  return { rowId: nextRowId(), indexName: "", unique: false, columnsText: "" };
}

export function defaultDraft(): TableDraftValue {
  return {
    tableName: "",
    displayName: "",
    role: "MAIN",
    columns: [emptyColumn()],
    indexes: [],
  };
}

/** 业务列缺省形态：varchar(64) 可空；decimal 参数位缺省 20,6（随类型取用，其余类型提交时归 null） */
function columnDef(
  columnName: string,
  columnType: PgColumnType = "varchar",
  overrides: Partial<ColumnDef> = {},
): ColumnDef {
  return {
    columnName,
    columnType,
    length: "64",
    precision: "20",
    scale: "6",
    nullable: true,
    comment: "",
    ...overrides,
  };
}

function isBlankColumn(col: ColumnFormValue): boolean {
  return col.columnName.trim() === "" && col.comment.trim() === "";
}

/** 草稿是否仍是初始态（未保存离开拦截的脏判定） */
export function isPristine(value: TableDraftValue): boolean {
  return (
    value.tableName === "" &&
    value.displayName === "" &&
    value.role === "MAIN" &&
    value.columns.length === 1 &&
    isBlankColumn(value.columns[0] as ColumnFormValue) &&
    value.indexes.length === 0
  );
}

// ---------------------------------------------------------------- 校验

/** 校验问题 = 消息键（design.tables.create.issue.*）+ 插值参数；文案归组件侧 */
export interface Issue {
  key: string;
  params?: Record<string, string | number>;
}

export type ColumnCell = "columnName" | "length" | "precision" | "scale";
export type IndexCell = "indexName" | "columns";

/** 单行问题：仅含有问题的单元格（行按 rowId 对应，不按下标） */
export interface RowIssues<C extends string> {
  rowId: string;
  cells: Partial<Record<C, Issue>>;
}

export interface DraftIssues {
  tableName: Issue | null;
  displayName: Issue | null;
  columns: RowIssues<ColumnCell>[];
  indexes: RowIssues<IndexCell>[];
  /** 无行归属的表单级问题（如「至少定义 1 列」） */
  form: Issue[];
}

export interface ValidateContext {
  /** 注册中心表名集（占用预检）；null = 未取到或清单可能被截断，跳过该项 */
  existingNames: ReadonlySet<string> | null;
}

/** 问题总数（sticky 操作条「N 项待修正」口径） */
export function countIssues(issues: DraftIssues): number {
  const rowSize = (row: { cells: Partial<Record<string, Issue>> }): number =>
    Object.keys(row.cells).length;
  return (
    (issues.tableName === null ? 0 : 1) +
    (issues.displayName === null ? 0 : 1) +
    issues.columns.reduce((sum, row) => sum + rowSize(row), 0) +
    issues.indexes.reduce((sum, row) => sum + rowSize(row), 0) +
    issues.form.length
  );
}

export function hasIssues(issues: DraftIssues): boolean {
  return countIssues(issues) > 0;
}

/** 纯数字文本 → 整数（空 / 非整数形态 = null） */
function toInt(text: string): number | null {
  const trimmed = text.trim();
  return /^\d+$/.test(trimmed) ? Number(trimmed) : null;
}

/** 索引列成员（逗号分隔文本 → 去空白 / 去空片段） */
export function parseIndexColumns(text: string): string[] {
  return text
    .split(",")
    .map((part) => part.trim())
    .filter((part) => part !== "");
}

/** 标识符问题：必填 / 形态 / 保留字（三者互斥，先命中先报） */
function identifierIssue(name: string, requiredKey: string): Issue | null {
  if (name === "") return { key: requiredKey };
  if (!IDENTIFIER_PATTERN.test(name)) return { key: "identifier", params: { name } };
  if (RESERVED_WORDS.has(name)) return { key: "reserved", params: { name } };
  return null;
}

/**
 * 建模定义校验（新建草稿用）：规则与后端 TableValidator 同形，另加两条平台口径——
 * id 为平台注入主键不可重复声明（否则审核执行后建表语句才失败）；表名占用预检。
 */
export function validateTableDraft(value: TableDraftValue, ctx: ValidateContext): DraftIssues {
  const issues: DraftIssues = {
    tableName: null,
    displayName: null,
    columns: [],
    indexes: [],
    form: [],
  };

  const tableName = value.tableName.trim();
  if (tableName === "") {
    issues.tableName = { key: "tableNameRequired" };
  } else if (!IDENTIFIER_PATTERN.test(tableName)) {
    issues.tableName = { key: "identifier", params: { name: tableName } };
  } else if (RESERVED_WORDS.has(tableName)) {
    issues.tableName = { key: "reserved", params: { name: tableName } };
  } else if (ctx.existingNames !== null && ctx.existingNames.has(tableName)) {
    issues.tableName = { key: "taken", params: { name: tableName } };
  }

  if (value.displayName.trim().length > DISPLAY_NAME_MAX) {
    issues.displayName = { key: "displayNameTooLong" };
  }

  if (value.columns.length === 0) {
    issues.form.push({ key: "noColumns" });
  }
  const seen = new Set<string>();
  for (const col of value.columns) {
    const cells: Partial<Record<ColumnCell, Issue>> = {};
    const name = col.columnName.trim();
    if (name === PLATFORM_PRIMARY) {
      cells.columnName = { key: "platformColumn" };
    } else if (seen.has(name)) {
      cells.columnName = { key: "duplicateColumn", params: { name } };
    } else {
      const issue = identifierIssue(name, "columnNameRequired");
      if (issue !== null) cells.columnName = issue;
    }
    seen.add(name);
    if (col.columnType === "varchar") {
      const length = toInt(col.length);
      if (length === null || length < 1 || length > VARCHAR_LENGTH_MAX) {
        cells.length = { key: "lengthRange" };
      }
    }
    if (col.columnType === "decimal") {
      const precision = toInt(col.precision);
      const scale = toInt(col.scale);
      if (precision === null || precision < 1 || precision > DECIMAL_PRECISION_MAX) {
        cells.precision = { key: "precisionRange" };
      } else if (scale === null || scale < 0 || scale > precision) {
        cells.scale = { key: "scaleRange" };
      }
    }
    if (Object.keys(cells).length > 0) issues.columns.push({ rowId: col.rowId, cells });
  }

  // 索引列存在性：业务列 ∪ 平台主键（id 是物理列，可作索引成员）
  const columnNames = new Set(
    value.columns.map((col) => col.columnName.trim()).filter((name) => name !== ""),
  );
  columnNames.add(PLATFORM_PRIMARY);
  const pkeyIndexName = `${tableName}_pkey`;
  const indexNames = new Set<string>();
  for (const idx of value.indexes) {
    const cells: Partial<Record<IndexCell, Issue>> = {};
    const members = parseIndexColumns(idx.columnsText);
    const unknown = members.filter((member) => !columnNames.has(member));
    if (members.length === 0) {
      cells.columns = { key: "indexColumnsRequired" };
    } else if (unknown.length > 0) {
      cells.columns = { key: "indexUnknownColumn", params: { name: unknown.join(", ") } };
    }
    const name = effectiveIndexName(idx, tableName);
    if (!IDENTIFIER_PATTERN.test(name)) {
      cells.indexName = { key: "identifier", params: { name } };
    } else if (RESERVED_WORDS.has(name)) {
      cells.indexName = { key: "reserved", params: { name } };
    } else if (name === pkeyIndexName) {
      cells.indexName = { key: "indexPkeyName", params: { name } };
    } else if (indexNames.has(name)) {
      cells.indexName = { key: "indexNameDuplicate", params: { name } };
    }
    indexNames.add(name);
    if (Object.keys(cells).length > 0) issues.indexes.push({ rowId: idx.rowId, cells });
  }
  return issues;
}

/** 问题定位键：tableName / displayName / form，或「行标识:单元格」（如 r3:length） */
export interface IssueAt {
  key: string;
  issue: Issue;
}

/** 全部问题按呈现顺序摊平 */
export function flatIssues(issues: DraftIssues): IssueAt[] {
  const out: IssueAt[] = [];
  if (issues.tableName !== null) out.push({ key: "tableName", issue: issues.tableName });
  if (issues.displayName !== null) out.push({ key: "displayName", issue: issues.displayName });
  for (const row of issues.columns) {
    for (const [cell, issue] of Object.entries(row.cells)) {
      out.push({ key: `${row.rowId}:${cell}`, issue });
    }
  }
  for (const row of issues.indexes) {
    for (const [cell, issue] of Object.entries(row.cells)) {
      out.push({ key: `${row.rowId}:${cell}`, issue });
    }
  }
  for (const issue of issues.form) out.push({ key: "form", issue });
  return out;
}

/** 定位键对应的原始值（「非空即显」呈现闸用） */
export function rawOfCell(value: TableDraftValue, key: string): string {
  if (key === "tableName") return value.tableName;
  if (key === "displayName") return value.displayName;
  const separator = key.indexOf(":");
  const rowId = key.slice(0, separator);
  const cell = key.slice(separator + 1);
  const column = value.columns.find((col) => col.rowId === rowId);
  if (column !== undefined) return column[cell as ColumnCell];
  const index = value.indexes.find((idx) => idx.rowId === rowId);
  if (index === undefined) return "";
  return cell === "columns" ? index.columnsText : index.indexName;
}

/**
 * 当前应呈现的问题：提交尝试后全部呈现；否则值非空的问题即时呈现（形态 / 取值域类），
 * 空值的「必填」类仅在失焦触碰后呈现——新行未填即标红属噪声。
 */
export function visibleIssuesOf(
  issues: DraftIssues,
  value: TableDraftValue,
  touched: ReadonlySet<string>,
  showAll: boolean,
): IssueAt[] {
  return flatIssues(issues).filter((at) => {
    if (showAll) return true;
    if (at.key === "form") return false;
    return touched.has(at.key) || rawOfCell(value, at.key).trim() !== "";
  });
}

// ---------------------------------------------------------------- 渲染与载荷

/** 类型渲染形态（DDL 文本与界面展示同源——后端 PgTypeSpec.render 同形） */
export function renderColumnType(
  type: PgColumnType,
  length: string,
  precision: string,
  scale: string,
): string {
  if (type === "varchar") return `varchar(${length.trim()})`;
  if (type === "decimal") return `decimal(${precision.trim()},${scale.trim()})`;
  return type;
}

function clampIdentifier(name: string): string {
  return name.slice(0, 63).replace(/_+$/, "");
}

/** 自动索引名：uk_ / idx_ + 表名 + 成员列（截断至 63 字符） */
export function suggestIndexName(
  tableName: string,
  members: readonly string[],
  unique: boolean,
): string {
  return clampIdentifier(`${unique ? "uk" : "idx"}_${tableName.trim()}_${members.join("_")}`);
}

/** 索引生效名：手填优先，留空按表名与成员列自动命名 */
export function effectiveIndexName(idx: IndexFormValue, tableName: string): string {
  const typed = idx.indexName.trim();
  if (typed !== "") return typed;
  return suggestIndexName(tableName, parseIndexColumns(idx.columnsText), idx.unique);
}

/** 提交载荷（TableCreate）：参数化类型保留数值位，其余类型参数位归 null；空串 → null */
export function toCreatePayload(value: TableDraftValue): TableCreate {
  const tableName = value.tableName.trim();
  const displayName = value.displayName.trim();
  return {
    tableName,
    displayName: displayName === "" ? null : displayName,
    role: value.role,
    columns: value.columns.map((col) => ({
      columnName: col.columnName.trim(),
      columnType: col.columnType,
      length: col.columnType === "varchar" ? Number(col.length) : null,
      precision: col.columnType === "decimal" ? Number(col.precision) : null,
      scale: col.columnType === "decimal" ? Number(col.scale) : null,
      nullable: col.nullable,
      comment: col.comment.trim() === "" ? null : col.comment.trim(),
    })),
    indexes: value.indexes.map((idx) => ({
      indexName: effectiveIndexName(idx, tableName),
      unique: idx.unique,
      columns: parseIndexColumns(idx.columnsText),
    })),
  };
}

function quote(identifier: string): string {
  return `"${identifier.replace(/"/g, '""')}"`;
}

/**
 * DDL 预览文本——与后端 StructureDiffer + DdlRenderer 的首建变更集同形：
 * CREATE TABLE（平台注入 id 主键 + 业务列，唯一索引内联为具名 UNIQUE 约束）
 * + 非唯一索引的独立 CREATE INDEX。语句间以分号分隔；最终以方案生成的 DDL 为准。
 */
export function renderCreateDdl(value: TableDraftValue): string {
  const tableName = value.tableName.trim();
  const membersOf = (idx: IndexFormValue): string[] => parseIndexColumns(idx.columnsText);
  const body: string[] = ["    id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY"];
  for (const col of value.columns) {
    const type = renderColumnType(col.columnType, col.length, col.precision, col.scale);
    body.push(`    ${quote(col.columnName.trim())} ${type}${col.nullable ? "" : " NOT NULL"}`);
  }
  for (const idx of value.indexes) {
    if (idx.unique) {
      const name = quote(effectiveIndexName(idx, tableName));
      body.push(`    CONSTRAINT ${name} UNIQUE (${membersOf(idx).map(quote).join(", ")})`);
    }
  }
  const statements = [`CREATE TABLE ${quote(tableName)} (\n${body.join(",\n")}\n)`];
  for (const idx of value.indexes) {
    if (idx.unique) continue;
    const name = quote(effectiveIndexName(idx, tableName));
    statements.push(
      `CREATE INDEX ${name} ON ${quote(tableName)} (${membersOf(idx).map(quote).join(", ")})`,
    );
  }
  return statements.map((statement) => `${statement};`).join("\n");
}

// ---------------------------------------------------------------- 插入辅助与列模板

/** 插入列：末行为空白行时原地替换（快速插入不留必填空列），否则追加 */
export function insertColumn(
  columns: readonly ColumnFormValue[],
  def: ColumnDef,
): ColumnFormValue[] {
  const next = [...columns];
  const last = next.length - 1;
  if (last >= 0 && isBlankColumn(next[last] as ColumnFormValue)) {
    next[last] = { ...def, rowId: (next[last] as ColumnFormValue).rowId };
  } else {
    next.push({ ...def, rowId: nextRowId() });
  }
  return next;
}

export function hasColumn(value: TableDraftValue, columnName: string): boolean {
  return value.columns.some((col) => col.columnName.trim() === columnName);
}

/** 表单数据按链接列归属工单——主表 / 子表缺失时提示补全（关联表只读引用不提示；托管表可自助插入） */
export function needsLinkColumn(value: TableDraftValue): boolean {
  return (value.role === "MAIN" || value.role === "SUB") && !hasColumn(value, LINK_COLUMN);
}

export type TemplateKey =
  | "link"
  | "lock"
  | "softDelete"
  | "code"
  | "name"
  | "date"
  | "time"
  | "amount"
  | "remark"
  | "attachment"
  | "person";

export interface ColumnTemplate {
  key: TemplateKey;
  column: ColumnDef;
}

/** 链接列模板（补全 business_key——表组「补全链接列」提示条与快速插入共用） */
export const LINK_TEMPLATE: ColumnTemplate = {
  key: "link",
  column: columnDef(LINK_COLUMN, "varchar", {
    nullable: false,
    comment: "关联工单业务号（平台写入）",
  }),
};

/** 列模板库：平台能力列在前（链接 / 乐观锁 / 逻辑删除），常用业务列在后——插入后仍可改 */
export const COLUMN_TEMPLATES: readonly ColumnTemplate[] = [
  LINK_TEMPLATE,
  {
    key: "lock",
    column: columnDef(VERSION_COLUMN, "bigint", {
      comment: "乐观锁版本号（声明后启用并发控制）",
    }),
  },
  {
    key: "softDelete",
    column: columnDef(DELETED_COLUMN, "boolean", {
      comment: "逻辑删除标记（声明后删除为标记而非物理删除）",
    }),
  },
  { key: "code", column: columnDef("code", "varchar", { comment: "编号" }) },
  { key: "name", column: columnDef("name", "varchar", { length: "128", comment: "名称" }) },
  { key: "date", column: columnDef("biz_date", "date", { comment: "日期" }) },
  { key: "time", column: columnDef("biz_time", "timestamptz", { comment: "时间" }) },
  {
    key: "amount",
    column: columnDef("amount", "decimal", { precision: "14", scale: "2", comment: "金额" }),
  },
  { key: "remark", column: columnDef("remark", "text", { comment: "备注" }) },
  { key: "attachment", column: columnDef("attachment", "jsonb", { comment: "附件" }) },
  { key: "person", column: columnDef("person_id", "bigint", { comment: "人员" }) },
];

/** 平台能力列模板（链接 / 乐观锁 / 逻辑删除）——语义上单表仅一列，已声明即置灰 */
const PLATFORM_TEMPLATES: ReadonlySet<TemplateKey> = new Set(["link", "lock", "softDelete"]);

/** 模板对应的列是否已声明：平台能力列已声明即置灰；业务模板撞名可追加序号再插，不置灰 */
export function templateApplied(value: TableDraftValue, template: ColumnTemplate): boolean {
  return PLATFORM_TEMPLATES.has(template.key) && hasColumn(value, template.column.columnName);
}

/**
 * 按模板插入列。链接列模板 = 补全链接列（business_key 非空 + 索引：主表唯一——主行按
 * business_key 单行语义；子表普通索引）；业务模板撞名时追加序号（name → name_2）。
 */
export function applyTemplate(
  value: TableDraftValue,
  template: ColumnTemplate,
): Pick<TableDraftValue, "columns" | "indexes"> {
  if (templateApplied(value, template)) return { columns: value.columns, indexes: value.indexes };
  const base = template.column;
  const taken = new Set(value.columns.map((col) => col.columnName.trim()));
  let columnName = base.columnName;
  for (let seq = 2; taken.has(columnName); seq += 1) {
    columnName = `${base.columnName}_${seq}`;
  }
  const columns = insertColumn(value.columns, { ...base, columnName });
  const covered =
    template.key !== "link" ||
    value.indexes.some((idx) => parseIndexColumns(idx.columnsText)[0] === LINK_COLUMN);
  const indexes = covered
    ? value.indexes
    : [
        ...value.indexes,
        {
          ...emptyIndex(),
          unique: value.role === "MAIN",
          columnsText: LINK_COLUMN,
        },
      ];
  return { columns, indexes };
}
