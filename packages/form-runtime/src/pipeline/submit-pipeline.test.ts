import { describe, expect, it } from "vitest";
import { runSubmitPipeline } from "./submit-pipeline";
import { fieldOf, pkgOf } from "../fixtures";
import type { FieldValues } from "../condition/evaluate";

describe("runSubmitPipeline 可提交性投影", () => {
  it("只读/隐藏字段剔除；可编辑字段 normalize 后入载荷", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "name", dataType: "string" }),
        fieldOf({ key: "ro", dataType: "string", readonly: true }),
        fieldOf({ key: "hid", dataType: "string", hidden: true }),
        fieldOf({ key: "n", dataType: "integer" }),
      ],
    });
    const values: FieldValues = { name: "  x ", ro: "r", hid: "h", n: "5" };
    const result = runSubmitPipeline(pkg, values);
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.payload.main).toEqual({ name: "x", n: 5 });
  });

  it("非处置人全只读 → 载荷为空", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "a" })],
      isHandler: false,
    });
    const result = runSubmitPipeline(pkg, { a: "x" });
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.payload.main).toEqual({});
  });

  it("HISTORY 恒只读", () => {
    const pkg = pkgOf({ fields: [fieldOf({ key: "a" })], viewMode: "HISTORY" });
    const result = runSubmitPipeline(pkg, { a: "x" });
    expect(result.ok).toBe(true);
    if (!result.ok) return;
    expect(result.payload.main).toEqual({});
  });

  it("deadline 锁定：TASK 剔除、START 可提交（M05 R3）", () => {
    const deadline = fieldOf({
      key: "deadline",
      dataType: "datetime",
      semanticRole: "deadline",
    });
    const task = runSubmitPipeline(pkgOf({ fields: [deadline] }), { deadline: "2026-01-01T00:00" });
    expect(task.ok && task.payload.main).toEqual({});
    const start = runSubmitPipeline(pkgOf({ fields: [deadline], viewMode: "START" }), {
      deadline: "2026-01-01T00:00",
    });
    expect(start.ok && start.payload.main.deadline).toBe(
      new Date("2026-01-01T00:00").toISOString(),
    );
  });

  it("computed 字段剔除（服务端重算，D2）", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "total", dataType: "decimal", semanticRole: "computed" })],
    });
    const result = runSubmitPipeline(pkg, { total: 1 });
    expect(result.ok && result.payload.main).toEqual({});
  });

  it("displayFields 裁剪镜像：集外字段隐藏不提交（空集 = 未裁剪）", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "a" }), fieldOf({ key: "b" })],
      displayFields: ["a"],
    });
    const result = runSubmitPipeline(pkg, { a: 1, b: 2 });
    // 非字符串数值原样透传（normalize 仅对 string 族 trim）
    expect(result.ok && result.payload.main).toEqual({ a: 1 });
  });
});

describe("runSubmitPipeline 清值与掩码", () => {
  it("null 进 clearedKeys、undefined 视为未携带", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "a" }), fieldOf({ key: "b" })],
    });
    const result = runSubmitPipeline(pkg, { a: null });
    expect(result.ok && result.payload.main).toEqual({});
    expect(result.ok && result.payload.clearedKeys).toEqual(["a"]);
  });

  it("掩码路径不进载荷也不进 clearedKeys（视同未修改，M05 §4.5）", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "phone", dataType: "string" })],
      maskPolicy: [{ fieldPath: "phone", maskRuleKey: "phone-mask" }],
    });
    const result = runSubmitPipeline(pkg, { phone: "138****0000" });
    expect(result.ok && result.payload.main).toEqual({});
    expect(result.ok && result.payload.clearedKeys).toBeUndefined();
  });
});

describe("runSubmitPipeline 子表", () => {
  const subtableField = fieldOf({
    key: "items",
    dataType: "subtable",
    children: [
      fieldOf({ key: "qty", dataType: "integer" }),
      fieldOf({ key: "note", dataType: "string", readonly: true }),
    ],
  });

  it("行投影：rowId 保留、只读列剔除、空格缺省不出线", () => {
    const pkg = pkgOf({
      fields: [subtableField],
      editableFields: ["items", "items.qty"],
    });
    const values: FieldValues = {
      items: [{ rowId: 7, qty: "3", note: "ro" }, { qty: 1 }],
    };
    const result = runSubmitPipeline(pkg, values);
    expect(result.ok && result.payload.subtables).toEqual([
      { key: "items", rows: [{ rowId: 7, qty: 3 }, { qty: 1 }] },
    ]);
  });

  it("既有行清空单元格 → clearedKeys 携 `子表.列` 路径；新增行不声明", () => {
    const pkg = pkgOf({
      fields: [subtableField],
      editableFields: ["items", "items.qty", "items.note"],
    });
    const values: FieldValues = {
      items: [{ rowId: 1, qty: null }, { qty: 2 }],
    };
    const result = runSubmitPipeline(pkg, values);
    expect(result.ok && result.payload.clearedKeys).toEqual(["items.qty"]);
  });

  it("主记录切换：isPrimary 标记行换写包级 rowOperations.rowIds；未变更不携", () => {
    const pkg = pkgOf({
      fields: [subtableField],
      editableFields: ["items", "items.qty"],
      rowOperations: { items: { add: true, delete: true, primarySwitch: true } },
      subtables: [{ key: "items", primaryRowId: 1, rows: [] }],
    });
    const switched = runSubmitPipeline(pkg, {
      items: [{ rowId: 2, isPrimary: true }],
    });
    expect(switched.ok && switched.payload.rowOperations).toMatchObject({
      items: { primarySwitch: true, rowIds: [2] },
    });

    const unchanged = runSubmitPipeline(pkg, {
      items: [{ rowId: 1, isPrimary: true }],
    });
    expect(unchanged.ok && unchanged.payload.rowOperations).toMatchObject({
      items: { primarySwitch: true },
    });
    expect(unchanged.ok && unchanged.payload.rowOperations?.items?.rowIds).toBeUndefined();
  });

  it("行操作开关 edit=false → 行内列全只读（行身份 rowId 仍保留）", () => {
    const pkg = pkgOf({
      fields: [subtableField],
      editableFields: ["items", "items.qty"],
      rowOperations: { items: { edit: false } },
    });
    const result = runSubmitPipeline(pkg, { items: [{ rowId: 1, qty: 5 }] });
    expect(result.ok && result.payload.subtables).toEqual([{ key: "items", rows: [{ rowId: 1 }] }]);
  });
});

describe("runSubmitPipeline 校验中止", () => {
  it("必填不过 → issues 字段级文案、不产出载荷", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "name", label: "名称", required: true })],
    });
    const result = runSubmitPipeline(pkg, { name: "" });
    expect(result.ok).toBe(false);
    if (result.ok) return;
    expect(result.issues.name).toContain("名称");
  });

  it("联动条件必填（required 效果 any-of 命中）", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "level", dataType: "enum" }),
        fieldOf({ key: "note", label: "说明" }),
      ],
      linkage: [
        {
          ruleKey: "r1",
          when: { type: "leaf", fieldKey: "level", operator: "eq", value: "high" },
          effect: "required",
          targetKey: "note",
        },
      ],
    });
    const hit = runSubmitPipeline(pkg, { level: "high", note: "" });
    expect(hit.ok).toBe(false);
    if (hit.ok) return;
    expect(hit.issues.note).toContain("说明");

    const miss = runSubmitPipeline(pkg, { level: "low", note: "" });
    expect(miss.ok).toBe(true);
  });

  it("隐藏字段不参与必填校验", () => {
    const pkg = pkgOf({
      fields: [fieldOf({ key: "x", required: true, hidden: true })],
      linkage: [
        {
          ruleKey: "r",
          when: { type: "leaf", fieldKey: "y", operator: "eq", value: 1 },
          effect: "hide",
          targetKey: "x",
        },
      ],
    });
    const result = runSubmitPipeline(pkg, { y: 1 });
    expect(result.ok).toBe(true);
  });
});
