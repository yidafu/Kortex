import { describe, expect, it } from "vitest";
import {
  DATA_TYPE_BEHAVIORS,
  type DataTypeFamily,
  defaultValueFor,
  isEmptyValue,
  normalizeValue,
  precisionOf,
  validateFieldFormat,
} from "./data-type-behavior";
import { DATA_TYPES } from "./data-type";
import { fieldOf } from "../fixtures";

describe("DATA_TYPE_BEHAVIORS 封闭集完备", () => {
  it("20 值全注册（satisfies 编译期 + 运行期双保险）", () => {
    for (const dataType of DATA_TYPES) {
      expect(DATA_TYPE_BEHAVIORS[dataType], `dataType ${dataType} 未注册`).toBeDefined();
    }
  });

  it("family 族字面量逐值钉死（属性卡分组的运行时等价物——族漂移即红）", () => {
    // 原口径为 `expect(...family).toBeDefined()`——family 是静态表字段，恒真不红。
    // 期望表逐字抄生产 DATA_TYPE_BEHAVIORS（data-type-behavior.ts:181-465），行号=该条 family 所在行。
    const expectedFamily: Record<(typeof DATA_TYPES)[number], DataTypeFamily> = {
      string: "textual", // :191
      text: "textual", // :202
      integer: "numeric", // :217
      decimal: "numeric", // :233
      money: "numeric", // :249
      boolean: "boolean", // :265
      date: "temporal", // :292
      datetime: "temporal", // :311
      enum: "choice", // :328
      enum_multi: "choice", // :346
      attachment: "attachment", // :375
      richtext: "textual", // :380
      person: "reference", // :389
      person_multi: "reference", // :399
      org: "reference", // :408
      org_multi: "reference", // :418
      geo_point: "reference", // :425
      address: "textual", // :436
      region: "reference", // :445
      subtable: "subtable", // :463
    };
    for (const dataType of DATA_TYPES) {
      expect(DATA_TYPE_BEHAVIORS[dataType].family, `dataType ${dataType} 族漂移`).toBe(
        expectedFamily[dataType],
      );
    }
  });
});

describe("normalizeValue（提交规范化，行为对齐原仓）", () => {
  it("string 族 trim（string/address/person/enum/richtext）", () => {
    expect(normalizeValue(fieldOf({ key: "s", dataType: "string" }), "  x ")).toBe("x");
    expect(normalizeValue(fieldOf({ key: "s", dataType: "address" }), " a ")).toBe("a");
  });

  it("integer 截断", () => {
    expect(normalizeValue(fieldOf({ key: "n", dataType: "integer" }), "3.9")).toBe(3);
    expect(normalizeValue(fieldOf({ key: "n", dataType: "integer" }), 7)).toBe(7);
  });

  it("decimal/money 按精度收敛（money 默认 2、decimal 默认 6）", () => {
    const money = fieldOf({ key: "m", dataType: "money" });
    expect(precisionOf(money)).toBe(2);
    expect(normalizeValue(money, "1.239")).toBe(1.24);
    const decimal = fieldOf({ key: "d", dataType: "decimal" });
    expect(precisionOf(decimal)).toBe(6);
    expect(normalizeValue(decimal, "1.1234567")).toBe(1.123457);
    // 显式精度覆盖
    expect(
      normalizeValue(
        fieldOf({ key: "d", dataType: "decimal", fieldConfig: { precision: 1 } }),
        "1.26",
      ),
    ).toBe(1.3);
  });

  it("boolean 存量字符串归一", () => {
    const field = fieldOf({ key: "b", dataType: "boolean" });
    expect(normalizeValue(field, "true")).toBe(true);
    expect(normalizeValue(field, 0)).toBe(false);
    expect(normalizeValue(field, "unknown")).toBe("unknown"); // 不可归一原样透传
  });

  it("date 裸日期串字面直取（U10 major-4：不做时区换算）", () => {
    const field = fieldOf({ key: "d", dataType: "date" });
    expect(normalizeValue(field, "2026-11-12")).toBe("2026-11-12");
    // 快取分支（data-type-behavior.ts:271-274）= `/^(\d{4}-\d{2}-\d{2})/.exec(value.trim())`
    // 前缀命中即返回 literal[1]，带时刻的串同样吃得到 → 确切期望取字面前 10 字符；
    // 原形态断言 toMatch(^\d{4}-\d{2}-\d{2}$) 删掉快取分支后仍绿（回落臂 :275-278 也出 YYYY-MM-DD）。
    expect(normalizeValue(field, "2026-11-12T10:00:00Z")).toBe("2026-11-12");
    // 本条唯一锁死快取分支：若走回落臂（:275-278 时区换算），本机 UTC+8 下
    // 2026-11-12T23:30Z → 本地 2026-11-13T07:30 → 得 "2026-11-13"（正是 U10 major-4 缺陷）。
    expect(normalizeValue(field, "2026-11-12T23:30:00Z")).toBe("2026-11-12");
  });

  it("datetime 统一 ISO Z 串（墙钟按本地解析——期望值同源构造，时区无关）", () => {
    const field = fieldOf({ key: "dt", dataType: "datetime" });
    expect(normalizeValue(field, "2026-11-12T10:00:00")).toBe(
      new Date("2026-11-12T10:00:00").toISOString(),
    );
    expect(normalizeValue(field, "not-a-date")).toBe("not-a-date");
  });

  it("enum_multi 去重排序", () => {
    const field = fieldOf({ key: "m", dataType: "enum_multi" });
    expect(normalizeValue(field, ["b", "a", "b"])).toEqual(["a", "b"]);
  });

  it("attachment fileKey 去重", () => {
    const field = fieldOf({ key: "f", dataType: "attachment" });
    const value = [
      { fileKey: "k1", fileName: "a" },
      { fileKey: "k1", fileName: "dup" },
      { fileKey: "k2", fileName: "b" },
    ];
    expect(normalizeValue(field, value)).toEqual([
      { fileKey: "k1", fileName: "a" },
      { fileKey: "k2", fileName: "b" },
    ]);
  });

  it("subtable 行归一：rowId 先置、空格缺省不出线、未知键保留", () => {
    const field = fieldOf({
      key: "items",
      dataType: "subtable",
      children: [
        fieldOf({ key: "qty", dataType: "integer" }),
        fieldOf({ key: "note", dataType: "string" }),
      ],
    });
    const rows = [{ rowId: 7, qty: "3", note: null, extra: "keep" }, { qty: 1 }];
    expect(normalizeValue(field, rows)).toEqual([{ rowId: 7, qty: 3, extra: "keep" }, { qty: 1 }]);
  });
});

describe("validateFieldFormat（体验校验；空值不校验）", () => {
  it("长度 raw length 口径（U10 minor-13：trim 后比对会让前后空格绕过最小长度）", () => {
    const field = fieldOf({
      key: "s",
      dataType: "string",
      fieldConfig: { minLength: 3, maxLength: 5 },
    });
    // " ab" raw 长度 3 达标（trim 后仅 2）——raw length 口径放行
    expect(validateFieldFormat(field, " ab")).toBeNull();
    expect(validateFieldFormat(field, "ab")).toContain("至少输入");
    expect(validateFieldFormat(field, "abcdef")).toContain("不能超过");
    expect(validateFieldFormat(field, "abc")).toBeNull();
    expect(validateFieldFormat(field, "")).toBeNull();
  });

  it("数值区间与整数判定", () => {
    const field = fieldOf({
      key: "n",
      dataType: "integer",
      fieldConfig: { min: 1, max: 10 },
    });
    expect(validateFieldFormat(field, 0)).toContain("不能小于");
    expect(validateFieldFormat(field, 11)).toContain("不能大于");
    expect(validateFieldFormat(field, 1.5)).toContain("整数");
    expect(validateFieldFormat(field, "abc")).toContain("有效");
  });

  it("date 可选区间（裸日期边界整日参与）", () => {
    const field = fieldOf({
      key: "d",
      dataType: "date",
      fieldConfig: { minDate: "2026-01-01", maxDate: "2026-12-31" },
    });
    expect(validateFieldFormat(field, "2025-12-31")).toContain("不能早于");
    expect(validateFieldFormat(field, "2027-01-01")).toContain("不能晚于");
    expect(validateFieldFormat(field, "2026-06-01")).toBeNull();
  });

  it("enum 静态选项合法值", () => {
    const field = fieldOf({
      key: "e",
      dataType: "enum",
      fieldConfig: {
        options: [
          { label: "A", value: "a" },
          { label: "B", value: "b" },
        ],
      },
    });
    expect(validateFieldFormat(field, "c")).toContain("合法值");
    expect(validateFieldFormat(field, "a")).toBeNull();
  });

  it("attachment 数量上限 / subtable 行数上限", () => {
    expect(
      validateFieldFormat(
        fieldOf({ key: "f", dataType: "attachment", fieldConfig: { maxCount: 1 } }),
        [{ fileKey: "a" }, { fileKey: "b" }],
      ),
    ).toContain("最多上传");
    expect(
      validateFieldFormat(
        fieldOf({ key: "t", dataType: "subtable", fieldConfig: { maxRows: 1 } }),
        [{}, {}],
      ),
    ).toContain("最多");
  });

  it("pattern 仅文本族生效；非法正则不阻塞", () => {
    const field = fieldOf({
      key: "s",
      dataType: "string",
      fieldConfig: { pattern: "^\\d{4}$" },
    });
    expect(validateFieldFormat(field, "abc")).toContain("格式");
    expect(validateFieldFormat(field, "1234")).toBeNull();
    expect(
      validateFieldFormat(
        fieldOf({ key: "s2", dataType: "string", fieldConfig: { pattern: "[" } }),
        "any",
      ),
    ).toBeNull();
  });
});

describe("isEmptyValue / defaultValueFor", () => {
  it("空值判定", () => {
    expect(isEmptyValue(fieldOf({ key: "s", dataType: "string" }), "  ")).toBe(true);
    expect(isEmptyValue(fieldOf({ key: "g", dataType: "geo_point" }), {})).toBe(true);
    expect(isEmptyValue(fieldOf({ key: "m", dataType: "enum_multi" }), [])).toBe(true);
    expect(isEmptyValue(fieldOf({ key: "i", dataType: "integer" }), 0)).toBe(false);
  });

  it("静态默认值形态归一", () => {
    expect(
      defaultValueFor(
        fieldOf({ key: "n", dataType: "integer", fieldConfig: { defaultValue: "5" } }),
      ),
    ).toBe(5);
    expect(
      defaultValueFor(
        fieldOf({ key: "b", dataType: "boolean", fieldConfig: { defaultValue: "true" } }),
      ),
    ).toBe(true);
    expect(
      defaultValueFor(
        fieldOf({ key: "m", dataType: "enum_multi", fieldConfig: { defaultValue: "a,b" } }),
      ),
    ).toEqual(["a", "b"]);
    // 无形态字段不造默认
    expect(
      defaultValueFor(
        fieldOf({ key: "g", dataType: "geo_point", fieldConfig: { defaultValue: "x" } }),
      ),
    ).toBeUndefined();
    // 非法数值不造默认
    expect(
      defaultValueFor(
        fieldOf({ key: "n", dataType: "integer", fieldConfig: { defaultValue: "x" } }),
      ),
    ).toBeUndefined();
  });
});
