import { describe, expect, it } from "vitest";
import { headerKeyMap, mapImportRows, parseCsvRows } from "./subtable-import";
import { fieldOf } from "../fixtures";

describe("parseCsvRows（RFC 4180 子集）", () => {
  it("基础逗号分隔 + 首行表头", () => {
    const rows = parseCsvRows("a,b\n1,2\n3,4");
    expect(rows).toEqual([
      ["a", "b"],
      ["1", "2"],
      ["3", "4"],
    ]);
  });

  it('双引号包裹与 "" 转义、包裹内换行', () => {
    const rows = parseCsvRows('name,note\n"x","line1\nline2"\n"y","say ""hi"""');
    expect(rows[1]).toEqual(["x", "line1\nline2"]);
    expect(rows[2]).toEqual(["y", 'say "hi"']);
  });

  it("CRLF 与 BOM 容错；整行全空跳过", () => {
    const rows = parseCsvRows("\uFEFFa,b\r\n\r\n1,2\r\n");
    expect(rows).toEqual([
      ["a", "b"],
      ["1", "2"],
    ]);
  });

  it("末行无换行收尾", () => {
    expect(parseCsvRows("a\n1")).toEqual([["a"], ["1"]]);
  });
});

describe("headerKeyMap / mapImportRows", () => {
  const children = [
    fieldOf({ key: "qty", label: "数量", dataType: "integer" }),
    fieldOf({ key: "note", label: "备注" }),
  ];

  it("列键直配优先、列标签兜底、未映射列 null", () => {
    expect(headerKeyMap(["qty", "备注", "未知"], children)).toEqual(["qty", "note", null]);
  });

  it("行集映射：空单元格不出线、未映射列忽略、空行丢弃", () => {
    const rows = mapImportRows(
      [
        ["数量", "note", "extra"],
        [" 3 ", "", "x"],
        ["", ""],
      ],
      children,
    );
    expect(rows).toEqual([{ qty: "3" }]);
  });

  it("无数据行返回空集", () => {
    expect(mapImportRows([["qty"]], children)).toEqual([]);
  });
});
