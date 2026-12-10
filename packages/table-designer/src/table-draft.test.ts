// 新建表草稿纯逻辑单测（table-draft.ts——校验 / 载荷 / DDL 预览 / 插入辅助）：
// 纯函数直测不渲染；组件交互面见 create-table-form.test.tsx。
import { SQL_KEYWORDS } from "@kortex/form-designer";
import { describe, expect, it } from "vitest";
import {
  COLUMN_TEMPLATES,
  RESERVED_WORDS,
  applyTemplate,
  countIssues,
  defaultDraft,
  effectiveIndexName,
  flatIssues,
  insertColumn,
  isPristine,
  needsLinkColumn,
  rawOfCell,
  renderCreateDdl,
  suggestIndexName,
  templateApplied,
  toCreatePayload,
  validateTableDraft,
  visibleIssuesOf,
  type ColumnFormValue,
  type TableDraftValue,
} from "./table-draft";

const NO_EXISTING = { existingNames: null };

let localSeq = 0;

/** 可读行标识（r1/r2…）——定位键断言用；rowId 仅前端键，不进载荷 */
function column(
  columnName: string,
  overrides: Partial<Omit<ColumnFormValue, "rowId">> = {},
): ColumnFormValue {
  localSeq += 1;
  return {
    rowId: `c${localSeq}`,
    columnName,
    columnType: "varchar",
    length: "64",
    precision: "20",
    scale: "6",
    nullable: true,
    comment: "",
    ...overrides,
  };
}

function draft(overrides: Partial<TableDraftValue> = {}): TableDraftValue {
  localSeq = 0;
  return {
    tableName: "wo_point",
    displayName: "水力模型测点",
    role: "MAIN",
    columns: [column("point_code"), column("business_key", { nullable: false })],
    indexes: [],
    ...overrides,
  };
}

const keysOf = (value: TableDraftValue, existing: Set<string> | null = null): string[] =>
  flatIssues(validateTableDraft(value, { existingNames: existing })).map((at) => at.issue.key);

describe("保留字清单锚定", () => {
  it("与 @kortex/form-designer SQL_KEYWORDS 逐项一致（101 项）——源清单改动而镜像未跟即红", () => {
    expect([...RESERVED_WORDS].sort()).toEqual([...SQL_KEYWORDS].sort());
    expect(RESERVED_WORDS.size).toBe(101);
  });
});

describe("validateTableDraft——表名与显示名", () => {
  it("空草稿：表名必填 + 空白行列名必填；无表单级问题", () => {
    const value = defaultDraft();
    expect(keysOf(value)).toEqual(["tableNameRequired", "columnNameRequired"]);
  });

  it("表名形态 / 保留字 / 占用三类互斥，先命中先报", () => {
    expect(keysOf(draft({ tableName: "Point-Code" }))).toEqual(["identifier"]);
    expect(keysOf(draft({ tableName: "order" }))).toEqual(["reserved"]);
    expect(keysOf(draft({ tableName: "x".repeat(64) }))).toEqual(["identifier"]);
    expect(keysOf(draft({ tableName: "wo_point" }), new Set(["wo_point"]))).toEqual(["taken"]);
    // 占用集缺位（未取到）= 跳过预检
    expect(keysOf(draft({ tableName: "wo_point" }), null)).toEqual([]);
  });

  it("显示名超 128 字符才报；边界值放行", () => {
    expect(keysOf(draft({ displayName: "名".repeat(128) }))).toEqual([]);
    expect(keysOf(draft({ displayName: "名".repeat(129) }))).toEqual(["displayNameTooLong"]);
  });
});

describe("validateTableDraft——列定义", () => {
  it("id 为平台注入主键：重复声明即报（后端不拦，建表语句执行期才失败）", () => {
    const value = draft({ columns: [column("id")] });
    expect(keysOf(value)).toEqual(["platformColumn"]);
  });

  it("列名重复报在后续出现的那一行", () => {
    const value = draft({ columns: [column("remark"), column("remark")] });
    const issues = validateTableDraft(value, NO_EXISTING);
    expect(issues.columns).toHaveLength(1);
    expect(issues.columns[0]?.rowId).toBe(value.columns[1]?.rowId);
    expect(issues.columns[0]?.cells.columnName?.params).toEqual({ name: "remark" });
  });

  it("varchar 长度取值域 1..1024（空 / 0 / 1025 / 非整数均报）", () => {
    for (const length of ["", "0", "1025", "1.5", "abc"]) {
      expect(keysOf(draft({ columns: [column("code", { length })] }))).toEqual(["lengthRange"]);
    }
    for (const length of ["1", "1024"]) {
      expect(keysOf(draft({ columns: [column("code", { length })] }))).toEqual([]);
    }
  });

  it("decimal 精度 1..38、标度 0..精度；精度非法时不再叠加标度问题", () => {
    const decimal = (precision: string, scale: string): string[] =>
      keysOf(draft({ columns: [column("amount", { columnType: "decimal", precision, scale })] }));
    expect(decimal("20", "6")).toEqual([]);
    expect(decimal("0", "0")).toEqual(["precisionRange"]);
    expect(decimal("39", "0")).toEqual(["precisionRange"]);
    expect(decimal("14", "15")).toEqual(["scaleRange"]);
    expect(decimal("14", "-1")).toEqual(["scaleRange"]);
    expect(decimal("", "")).toEqual(["precisionRange"]);
  });

  it("参数位只随类型生效：text / bigint 不校验 length 与精度", () => {
    const value = draft({
      columns: [
        column("remark", { columnType: "text", length: "" }),
        column("person_id", { columnType: "bigint", precision: "", scale: "" }),
      ],
    });
    expect(keysOf(value)).toEqual([]);
  });

  it("零列 = 表单级问题 noColumns", () => {
    const issues = validateTableDraft(draft({ columns: [] }), NO_EXISTING);
    expect(issues.form).toEqual([{ key: "noColumns" }]);
    expect(countIssues(issues)).toBe(1);
  });
});

describe("validateTableDraft——索引", () => {
  it("索引列必填；引用未定义的列即报并列出列名", () => {
    expect(keysOf(draft({ indexes: [] }))).toEqual([]);
    const empty = draft({
      indexes: [{ rowId: "i1", indexName: "", unique: false, columnsText: " , " }],
    });
    expect(keysOf(empty)).toEqual(["indexColumnsRequired"]);
    const unknown = draft({
      indexes: [
        { rowId: "i1", indexName: "", unique: false, columnsText: "point_code, ghost_col, typo" },
      ],
    });
    const issues = validateTableDraft(unknown, NO_EXISTING);
    expect(issues.indexes[0]?.cells.columns).toEqual({
      key: "indexUnknownColumn",
      params: { name: "ghost_col, typo" },
    });
  });

  it("平台主键 id 是物理列，可作索引成员", () => {
    const value = draft({
      indexes: [{ rowId: "i1", indexName: "", unique: false, columnsText: "id" }],
    });
    expect(keysOf(value)).toEqual([]);
  });

  it("索引名：留空自动命名合法；手填非法 / 保留字 / 与主键自动索引重名 / 重名", () => {
    const index = (indexName: string, columnsText = "point_code") => ({
      rowId: "i1",
      indexName,
      unique: false,
      columnsText,
    });
    expect(keysOf(draft({ indexes: [index("")] }))).toEqual([]);
    expect(keysOf(draft({ indexes: [index("Bad-Name")] }))).toEqual(["identifier"]);
    expect(keysOf(draft({ indexes: [index("select")] }))).toEqual(["reserved"]);
    expect(keysOf(draft({ indexes: [index("wo_point_pkey")] }))).toEqual(["indexPkeyName"]);
    expect(
      keysOf(draft({ indexes: [index("idx_a"), { ...index("idx_a"), rowId: "i2" }] })),
    ).toEqual(["indexNameDuplicate"]);
  });
});

describe("问题呈现闸（visibleIssuesOf）", () => {
  const value = draft({
    tableName: "Bad-Name",
    columns: [column("point-code"), column("")],
    indexes: [],
  });

  it("未触碰未提交：仅值非空的问题即时呈现（形态类），空值必填不呈现", () => {
    const shown = visibleIssuesOf(validateTableDraft(value, NO_EXISTING), value, new Set(), false);
    expect(shown.map((at) => [at.key, at.issue.key])).toEqual([
      ["tableName", "identifier"],
      ["c1:columnName", "identifier"],
    ]);
  });

  it("空值必填在失焦触碰后呈现；提交尝试后全部呈现（含表单级）", () => {
    const issues = validateTableDraft({ ...value, columns: [] }, NO_EXISTING);
    expect(visibleIssuesOf(issues, { ...value, columns: [] }, new Set(), false)).toEqual([
      expect.objectContaining({ key: "tableName" }),
    ]);
    const all = visibleIssuesOf(issues, { ...value, columns: [] }, new Set(), true);
    expect(all.map((at) => at.issue.key)).toEqual(["identifier", "noColumns"]);

    const withBlank = validateTableDraft(value, NO_EXISTING);
    const touchedOnly = visibleIssuesOf(withBlank, value, new Set(["c2:columnName"]), false);
    expect(touchedOnly.map((at) => at.key)).toEqual([
      "tableName",
      "c1:columnName",
      "c2:columnName",
    ]);
  });

  it("rawOfCell 按定位键取原始值", () => {
    expect(rawOfCell(value, "tableName")).toBe("Bad-Name");
    expect(rawOfCell(value, "c1:length")).toBe("64");
    expect(rawOfCell(value, "missing:columnName")).toBe("");
  });
});

describe("载荷与 DDL 预览", () => {
  it("toCreatePayload：参数化类型转数值、其余归 null；显示名 / 注释空串转 null；索引名自动补全", () => {
    const value = draft({
      displayName: "",
      columns: [
        column("point_code", { length: "128", comment: "  测点编号  " }),
        column("amount", { columnType: "decimal", precision: "14", scale: "2" }),
        column("remark", { columnType: "text", nullable: false }),
      ],
      indexes: [
        { rowId: "i1", indexName: "", unique: true, columnsText: "point_code" },
        { rowId: "i2", indexName: "", unique: false, columnsText: "amount, remark" },
        { rowId: "i3", indexName: "idx_custom", unique: false, columnsText: " id " },
      ],
    });
    expect(toCreatePayload(value)).toEqual({
      tableName: "wo_point",
      displayName: null,
      role: "MAIN",
      columns: [
        {
          columnName: "point_code",
          columnType: "varchar",
          length: 128,
          precision: null,
          scale: null,
          nullable: true,
          comment: "测点编号",
        },
        {
          columnName: "amount",
          columnType: "decimal",
          length: null,
          precision: 14,
          scale: 2,
          nullable: true,
          comment: null,
        },
        {
          columnName: "remark",
          columnType: "text",
          length: null,
          precision: null,
          scale: null,
          nullable: false,
          comment: null,
        },
      ],
      indexes: [
        { indexName: "uk_wo_point_point_code", unique: true, columns: ["point_code"] },
        { indexName: "idx_wo_point_amount_remark", unique: false, columns: ["amount", "remark"] },
        { indexName: "idx_custom", unique: false, columns: ["id"] },
      ],
    });
  });

  it("renderCreateDdl——与后端首建变更集同形：注入 id 主键 / 唯一索引内联约束 / 非唯一索引独立语句", () => {
    const value = draft({
      columns: [
        column("point_code", { nullable: false, comment: "注释不进 DDL" }),
        column("amount", { columnType: "decimal", precision: "14", scale: "2" }),
        column("installed_at", { columnType: "timestamptz" }),
      ],
      indexes: [
        { rowId: "i1", indexName: "", unique: true, columnsText: "point_code" },
        { rowId: "i2", indexName: "", unique: false, columnsText: "installed_at, point_code" },
      ],
    });
    expect(renderCreateDdl(value)).toBe(
      [
        'CREATE TABLE "wo_point" (',
        "    id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,",
        '    "point_code" varchar(64) NOT NULL,',
        '    "amount" decimal(14,2),',
        '    "installed_at" timestamptz,',
        '    CONSTRAINT "uk_wo_point_point_code" UNIQUE ("point_code")',
        ");",
        'CREATE INDEX "idx_wo_point_installed_at_point_code" ON "wo_point" ("installed_at", "point_code");',
      ].join("\n"),
    );
  });

  it("自动索引名截断至 63 字符且不以连续下划线收尾", () => {
    const name = suggestIndexName("t", ["measurement_value_recorded_at_by_collector"], false);
    expect(name.length).toBeLessThanOrEqual(63);
    expect(name).not.toMatch(/_$/);
    expect(
      effectiveIndexName(
        { rowId: "i", indexName: "  idx_hand  ", unique: true, columnsText: "" },
        "t",
      ),
    ).toBe("idx_hand");
  });
});

describe("插入辅助与列模板", () => {
  const template = (key: (typeof COLUMN_TEMPLATES)[number]["key"]) =>
    COLUMN_TEMPLATES.find((item) => item.key === key)!;

  it("insertColumn：末行为空白行时原地替换，否则追加", () => {
    const blank = column("");
    const replaced = insertColumn([column("a"), blank], template("remark").column);
    expect(replaced.map((col) => col.columnName)).toEqual(["a", "remark"]);
    expect(replaced[1]?.rowId).toBe(blank.rowId);
    expect(insertColumn([column("a")], template("remark").column).map((c) => c.columnName)).toEqual(
      ["a", "remark"],
    );
  });

  it("applyTemplate：业务模板撞名追加序号且不置灰；平台能力列已声明即置灰", () => {
    const value = draft({ columns: [column("remark"), column("remark_2")] });
    const next = applyTemplate(value, template("remark"));
    expect(next.columns.map((col) => col.columnName)).toEqual(["remark", "remark_2", "remark_3"]);
    expect(next.indexes).toEqual([]);
    expect(templateApplied(value, template("remark"))).toBe(false);
    expect(templateApplied(draft(), template("link"))).toBe(true);
    expect(templateApplied(draft({ columns: [column("point_code")] }), template("link"))).toBe(
      false,
    );
    for (const key of ["lock", "softDelete"] as const) {
      const once = applyTemplate(draft(), template(key));
      expect(templateApplied({ ...draft(), ...once }, template(key))).toBe(true);
    }
  });

  it("链接列模板：主表补 business_key 非空 + 唯一索引；子表为普通索引；重复应用幂等", () => {
    const main = applyTemplate(draft({ columns: [column("point_code")] }), template("link"));
    expect(main.columns.map((col) => [col.columnName, col.nullable])).toEqual([
      ["point_code", true],
      ["business_key", false],
    ]);
    expect(main.indexes).toEqual([
      { rowId: expect.any(String), indexName: "", unique: true, columnsText: "business_key" },
    ]);
    expect(
      applyTemplate(draft({ ...draft(), role: "SUB", columns: [column("x")] }), template("link"))
        .indexes[0]?.unique,
    ).toBe(false);
    expect(applyTemplate({ ...draft(), ...main }, template("link"))).toEqual({
      columns: main.columns,
      indexes: main.indexes,
    });
  });

  it("needsLinkColumn：主表 / 子表缺链接列才提示；关联表只读引用不提示", () => {
    const bare = (role: TableDraftValue["role"]): TableDraftValue =>
      draft({ role, columns: [column("point_code")] });
    expect(needsLinkColumn(bare("MAIN"))).toBe(true);
    expect(needsLinkColumn(bare("SUB"))).toBe(true);
    expect(needsLinkColumn(bare("ASSOC"))).toBe(false);
    expect(needsLinkColumn(bare("MANAGED"))).toBe(false);
    expect(needsLinkColumn(draft())).toBe(false);
  });

  it("isPristine：初始态为真；任一字段改动即为脏", () => {
    expect(isPristine(defaultDraft())).toBe(true);
    expect(isPristine({ ...defaultDraft(), tableName: "a" })).toBe(false);
    expect(isPristine({ ...defaultDraft(), role: "SUB" })).toBe(false);
    expect(isPristine({ ...defaultDraft(), columns: [column("a")] })).toBe(false);
  });
});
