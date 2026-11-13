/**
 * 分节表测试（§2-6「分节表 + AddFieldDialog」行语义锚——原 canvas/designer/
 * field-list-section.test 语义对照迁移）：受控回路（行点击选中 → 语义回传）/ 容器选择 /
 * 添加入口 / 行内上移下移删除回传与首尾禁用 / 键盘可达（role=button + Enter/Space）/
 * 绑定列投影（R6 换轨）/ 空态。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { FieldListCard } from "./field-list-card";
import type { FieldBinding } from "../model/binding";
import type { FieldPath } from "../model/field-tree";
import type { FormFieldDef } from "@kortex/form-runtime";

function field(overrides: Partial<FormFieldDef>): FormFieldDef {
  return { key: "title", label: "标题", dataType: "string", widget: "input", ...overrides };
}

const FIELDS: FormFieldDef[] = [
  field({ key: "title", label: "报修标题", required: true }),
  field({ key: "level", label: "级别", dataType: "integer", widget: "number" }),
  {
    key: "items",
    label: "明细",
    dataType: "subtable",
    widget: "table-editor",
    children: [field({ key: "item_name", label: "品名" })],
  },
];

const BINDINGS: FieldBinding[] = [
  { fieldKey: "title", tableName: "kx_repair_form", columnName: "title_col" },
];

function setup(overrides?: {
  fields?: readonly FormFieldDef[];
  selectedPath?: FieldPath | null;
  bindings?: readonly FieldBinding[];
}) {
  const onSelect = vi.fn();
  const onAdd = vi.fn();
  const onMove = vi.fn();
  const onRemove = vi.fn();
  render(
    <FieldListCard
      fields={overrides?.fields ?? FIELDS}
      selectedPath={overrides?.selectedPath ?? null}
      bindings={overrides?.bindings}
      columnTypeOf={() => "varchar(128)"}
      onSelect={onSelect}
      onAdd={onAdd}
      onMove={onMove}
      onRemove={onRemove}
    />,
  );
  return { onSelect, onAdd, onMove, onRemove };
}

describe("FieldListCard（分节结构）", () => {
  test("fieldStats 统计标签 + 分节头渲染（主表 / 子表；容器不进行）", () => {
    setup();
    expect(screen.getByText("4 个字段 · 1 个子表")).toBeTruthy();
    expect(screen.getByText("主表")).toBeTruthy();
    expect(screen.getByText("子表")).toBeTruthy();
    expect(screen.getByText("2 列")).toBeTruthy(); // 主表分节行数（subtable 容器不计）
    expect(screen.getByText("1 列")).toBeTruthy(); // 子表分节行数
  });

  test("空态：无字段提示", () => {
    setup({ fields: [] });
    expect(screen.getByText(/暂无字段/)).toBeTruthy();
  });

  test("展示键带容器点分前缀（行文本 items. + item_name 承载）", () => {
    setup();
    const subRow = screen.getByRole("button", { name: "字段 品名" });
    expect(subRow.textContent).toContain("items.");
    expect(subRow.textContent).toContain("item_name");
  });
});

describe("FieldListCard（选中与键盘可达——§2-7）", () => {
  test("行点击选中：onSelect 收索引路径", () => {
    const { onSelect } = setup();
    fireEvent.click(screen.getByRole("button", { name: "字段 报修标题" }));
    expect(onSelect).toHaveBeenCalledWith([0]);
  });

  test("Enter / Space 键盘选中（role=button + keydown）", () => {
    const { onSelect } = setup();
    const row = screen.getByRole("button", { name: "字段 报修标题" });
    fireEvent.keyDown(row, { key: "Enter" });
    expect(onSelect).toHaveBeenCalledWith([0]);
    fireEvent.keyDown(row, { key: " " });
    expect(onSelect).toHaveBeenCalledWith([0]);
  });

  test("子表分节头可点选容器（Q-TC01-04 唯一入口）：onSelect 收容器路径", () => {
    const { onSelect } = setup();
    const head = screen.getByRole("button", { name: /^子表\s*items$/ });
    expect(head.getAttribute("aria-pressed")).toBe("false");
    fireEvent.click(head);
    expect(onSelect).toHaveBeenCalledWith([2]);
  });

  test("容器选中态 aria-pressed 回显", () => {
    setup({ selectedPath: [2] });
    expect(
      screen.getByRole("button", { name: /^子表\s*items$/ }).getAttribute("aria-pressed"),
    ).toBe("true");
  });

  test("操作钮不触发行选中（stopPropagation 容器）", () => {
    const { onSelect, onRemove } = setup();
    const row = screen.getByRole("button", { name: "字段 报修标题" });
    fireEvent.click(row.closest("div")!.querySelector("div")!);
    void onRemove;
    expect(onSelect).not.toHaveBeenCalled();
  });
});

describe("FieldListCard（添加入口 / 行内操作）", () => {
  test("主表「添加字段」回传 null；子表「添加列」回传容器路径", () => {
    const { onAdd } = setup();
    const addButtons = screen.getAllByRole("button", { name: "添加字段" });
    fireEvent.click(addButtons[0]!);
    expect(onAdd).toHaveBeenCalledWith(null);
    fireEvent.click(screen.getByRole("button", { name: "添加列" }));
    expect(onAdd).toHaveBeenCalledWith([2]);
  });

  test("行内上移下移删除回传路径；首行上移 / 末行下移禁用", () => {
    const { onMove, onRemove } = setup();
    // 主表首行（上移禁用）与子表末行（下移禁用；容器字段不进行——末行为品名）
    const firstRow = screen.getByRole("button", { name: "字段 报修标题" });
    const lastRow = screen.getByRole("button", { name: "字段 品名" });
    const upOfFirst = [...firstRow.querySelectorAll("button")].find(
      (button) => button.textContent === "上移",
    ) as HTMLButtonElement;
    expect(upOfFirst.disabled).toBe(true);
    const downOfLast = [...lastRow.querySelectorAll("button")].find(
      (button) => button.textContent === "下移",
    ) as HTMLButtonElement;
    expect(downOfLast.disabled).toBe(true);

    const downOfFirst = [...firstRow.querySelectorAll("button")].find(
      (button) => button.textContent === "下移",
    )!;
    fireEvent.click(downOfFirst);
    expect(onMove).toHaveBeenCalledWith([0], 1);
    const removeOfFirst = [...firstRow.querySelectorAll("button")].find(
      (button) => button.textContent === "删除",
    )!;
    fireEvent.click(removeOfFirst);
    expect(onRemove).toHaveBeenCalledWith([0]);
  });

  test("删除/移动操作不触发行选中（选中误触防）", () => {
    const { onSelect, onRemove } = setup();
    const row = screen.getByRole("button", { name: "字段 报修标题" });
    const removeButton = [...row.querySelectorAll("button")].find(
      (button) => button.textContent === "删除",
    )!;
    fireEvent.click(removeButton);
    expect(onRemove).toHaveBeenCalledWith([0]);
    expect(onSelect).not.toHaveBeenCalled();
  });
});

describe("FieldListCard（绑定列投影——R6 换轨）", () => {
  test("绑定列回显（列名 + PG 类型）；未绑定标红；绑定数据未供给回显 —", () => {
    setup({ bindings: BINDINGS });
    const boundRow = screen.getByRole("button", { name: "字段 报修标题" });
    expect(boundRow.textContent).toContain("title_col");
    expect(boundRow.textContent).toContain("varchar(128)");
    const unboundRow = screen.getByRole("button", { name: "字段 级别" });
    expect(unboundRow.textContent).toContain("未绑定");
    // 必填标（标题行 required = true）
    expect(boundRow.textContent).toContain("必填");
  });
});
