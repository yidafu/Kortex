/**
 * storage 卡 = 绑定编辑器测试（§2-6「storage 绑定编辑器」行语义锚——R6 换轨新增面，
 * 无原用例）：选表守门（他族占用禁选）/ 列绑定写读回显 / 不相容禁用 + 原因 / 未绑定
 * 标红 + 完备性计数 / 换表整卡重绑 / 拓扑段容器声明与组内占位排除。
 * 声明行约定：主表 = {fieldKey: "", tableName, columnName: ""}；容器 = {容器key, table, ""}。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { StorageCard } from "./storage-card";
import type { FormDesignContext, StorageColumnEntry, StorageTableEntry } from "../property-card";
import type { FieldBinding } from "../../model/binding";
import type { FormFieldDef } from "@kortex/form-runtime";

function field(overrides: Partial<FormFieldDef>): FormFieldDef {
  return { key: "title", label: "标题", dataType: "string", widget: "input", ...overrides };
}

/** 主表声明行（选表段落定——绑定段门开条件） */
const MAIN_DECL: FieldBinding = { fieldKey: "", tableName: "kx_repair_form", columnName: "" };

const TABLES: StorageTableEntry[] = [
  { tableName: "kx_repair_form", schemaVersion: 3, ownerFormKey: null },
  {
    tableName: "others_table",
    schemaVersion: 1,
    ownerFormKey: "another_form",
    displayName: "他族表",
  },
  {
    tableName: "kx_repair_form_v2",
    schemaVersion: 5,
    ownerFormKey: "repair",
    displayName: "本族续用表",
  },
];

const COLUMNS: StorageColumnEntry[] = [
  { columnName: "title_col", pgType: "varchar(128)", nullable: true },
  { columnName: "level_col", pgType: "bigint", nullable: true },
];

function ctx(overrides?: Partial<FormDesignContext>): FormDesignContext {
  return {
    formKey: "repair",
    widgets: [],
    fields: [field({})],
    tables: TABLES,
    columnsOf: () => COLUMNS,
    columnCompatReason: undefined,
    bindings: [MAIN_DECL],
    onBindingChange: vi.fn(),
    ...overrides,
  };
}

function renderCard(
  cardField: FormFieldDef,
  context: FormDesignContext,
): { onBindingChange: ReturnType<typeof vi.fn> } {
  const onBindingChange = context.onBindingChange ?? vi.fn();
  render(
    <StorageCard field={cardField} context={{ ...context, onBindingChange }} onChange={vi.fn()} />,
  );
  return { onBindingChange: onBindingChange as ReturnType<typeof vi.fn> };
}

describe("StorageCard（① 选表段——共表守门）", () => {
  test("他族占用表禁选（一表单族一表组——前端引导不替代后端 422 闸）", () => {
    renderCard(field({}), ctx());
    const select = screen.getByLabelText("主表") as HTMLSelectElement;
    const occupied = [...select.options].find((option) => option.value === "others_table");
    const free = [...select.options].find((option) => option.value === "kx_repair_form");
    expect(occupied?.disabled).toBe(true);
    expect(occupied?.textContent).toContain("他族占用");
    expect(free?.disabled).toBe(false);
  });

  test("本族历史版本同表（ownerFormKey = 当前 formKey）为「续用」正常态放行", () => {
    renderCard(field({}), ctx());
    const select = screen.getByLabelText("主表") as HTMLSelectElement;
    expect(
      [...select.options].find((option) => option.value === "kx_repair_form_v2")?.disabled,
    ).toBe(false);
  });

  test('选表落声明行（fieldKey = ""）——绑定段门开条件', () => {
    const { onBindingChange } = renderCard(field({}), ctx({ bindings: [] }));
    fireEvent.change(screen.getByLabelText("主表"), { target: { value: "kx_repair_form" } });
    expect(onBindingChange).toHaveBeenCalledWith([MAIN_DECL]);
  });

  test("换表 = 草稿期整卡重绑：已绑字段集解绑（含子表声明与列绑定），重落声明行", () => {
    const bindings: FieldBinding[] = [
      { fieldKey: "", tableName: "old_table", columnName: "" },
      { fieldKey: "title", tableName: "old_table", columnName: "t" },
      { fieldKey: "items", tableName: "old_sub", columnName: "" },
    ];
    const { onBindingChange } = renderCard(field({}), ctx({ bindings }));
    fireEvent.change(screen.getByLabelText("主表"), { target: { value: "kx_repair_form" } });
    expect(onBindingChange).toHaveBeenCalledWith([MAIN_DECL]);
  });
});

describe("StorageCard（② 绑定段——回显 / 完备性）", () => {
  test("未选主表：列绑定不可用提示（门未开）", () => {
    renderCard(field({}), ctx({ bindings: [] }));
    expect(screen.getByText("先在选表段选择主表，再逐字段绑定列。")).toBeTruthy();
  });

  test("未绑定行标红 + 完备性计数（未绑定 N 个叶子字段）", () => {
    renderCard(field({}), ctx());
    expect(screen.getByText("未绑定 1 个叶子字段")).toBeTruthy();
    const select = screen.getByLabelText("列绑定 title") as HTMLSelectElement;
    expect(select.getAttribute("aria-invalid")).toBe("true");
  });

  test("列绑定回显：binding 命中 → 列选择器显绑定列、计数归零", () => {
    renderCard(
      field({}),
      ctx({
        bindings: [
          MAIN_DECL,
          { fieldKey: "title", tableName: "kx_repair_form", columnName: "title_col" },
        ],
      }),
    );
    const select = screen.getByLabelText("列绑定 title") as HTMLSelectElement;
    expect(select.value).toBe("title_col");
    expect(screen.queryByText("未绑定 1 个叶子字段")).toBeNull();
  });

  test("选列写绑定（upsert fieldKey→tableName/columnName，声明行保留）", () => {
    const { onBindingChange } = renderCard(field({}), ctx());
    fireEvent.change(screen.getByLabelText("列绑定 title"), { target: { value: "level_col" } });
    expect(onBindingChange).toHaveBeenCalledWith([
      MAIN_DECL,
      { fieldKey: "title", tableName: "kx_repair_form", columnName: "level_col" },
    ]);
  });

  test("不相容列禁用 + 相容列可选（矩阵经 ctx.columnCompatReason 注入——设计器不自写矩阵）", () => {
    renderCard(
      field({}),
      ctx({
        columnCompatReason: (dataType, pgType) =>
          dataType === "string" && pgType.startsWith("bigint") ? "类型不相容" : null,
      }),
    );
    const select = screen.getByLabelText("列绑定 title") as HTMLSelectElement;
    const incompatible = [...select.options].find((option) => option.value === "level_col");
    const compatible = [...select.options].find((option) => option.value === "title_col");
    expect(incompatible?.disabled).toBe(true);
    expect(compatible?.disabled).toBe(false);
  });

  test("子表叶子未绑（容器未选表）：行呈现未绑定且选择器禁用", () => {
    const subLeaf = field({ key: "item_name", label: "品名" });
    renderCard(
      field({}),
      ctx({
        fields: [
          field({}),
          {
            key: "items",
            label: "明细",
            dataType: "subtable",
            widget: "table-editor",
            children: [subLeaf],
          },
        ],
      }),
    );
    const select = screen.getByLabelText("列绑定 items.item_name") as HTMLSelectElement;
    expect(select.disabled).toBe(true);
  });
});

describe("StorageCard（③ 拓扑段——FORM_SUB 声明位）", () => {
  const SUBTREE: readonly FormFieldDef[] = [
    field({}),
    {
      key: "items",
      label: "明细",
      dataType: "subtable",
      widget: "table-editor",
      children: [field({ key: "item_name", label: "品名" })],
    },
  ];

  test('选子表写容器声明行（columnName = "" 提案形态；主表已占组内不可复选）', () => {
    const { onBindingChange } = renderCard(field({}), ctx({ fields: SUBTREE }));
    // 主表 kx_repair_form 已占位——子表选组内另一表
    fireEvent.change(screen.getByLabelText("子表绑定 items"), {
      target: { value: "kx_repair_form_v2" },
    });
    const calls = onBindingChange.mock.calls.at(-1)?.[0] as FieldBinding[];
    expect(calls.some((binding) => binding.fieldKey === "items" && binding.columnName === "")).toBe(
      true,
    );
  });

  test("组内已占位表排除：主表与已声明容器表不再出现在其他容器选项", () => {
    const fields: readonly FormFieldDef[] = [
      ...SUBTREE,
      {
        key: "parts",
        label: "工时",
        dataType: "subtable",
        widget: "table-editor",
        children: [field({ key: "hours", label: "小时" })],
      },
    ];
    renderCard(
      field({}),
      ctx({
        fields,
        bindings: [MAIN_DECL, { fieldKey: "items", tableName: "sub_a", columnName: "" }],
      }),
    );
    const select = screen.getByLabelText("子表绑定 parts") as HTMLSelectElement;
    const values = [...select.options].map((option) => option.value);
    expect(values).not.toContain("sub_a");
    expect(values).not.toContain("kx_repair_form");
  });
});
