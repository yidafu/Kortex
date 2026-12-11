/**
 * 分节表测试（分节表 + AddFieldDialog 语义锚——原 canvas/designer/
 * field-list-section.test 语义对照迁移）：受控回路（行点击选中 → 语义回传）/ 容器选择 /
 * 添加入口 / 行内上移下移删除回传与首尾禁用 / 键盘可达（role=button + Enter/Space）/
 * 绑定列投影（R6 换轨）/ 空态。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { FieldListCard } from "./field-list-card";
import type { FieldBinding } from "../model/binding";
import type { FieldPath } from "../model/field-tree";
import type { FormBlockDef, FormFieldDef } from "@kortex/form-runtime";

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

const BLOCKS: FormBlockDef[] = [
  { blockKey: "apply", title: "申请信息", sortNo: 1 },
  { blockKey: "items-blk", title: "变更明细", sortNo: 2 },
];

const BLOCKED_FIELDS: FormFieldDef[] = [
  field({ key: "title", label: "报修标题", group: "apply" }),
  field({ key: "level", label: "级别", dataType: "integer", widget: "number", group: "apply" }),
  {
    key: "items",
    label: "明细",
    dataType: "subtable",
    widget: "table-editor",
    group: "items-blk",
    children: [field({ key: "item_name", label: "品名" })],
  },
  field({ key: "free", label: "自由字段" }),
];

const BINDINGS: FieldBinding[] = [
  { fieldKey: "title", tableName: "kx_repair_form", columnName: "title_col" },
];

function setup(overrides?: {
  fields?: readonly FormFieldDef[];
  selectedPath?: FieldPath | null;
  bindings?: readonly FieldBinding[];
  blocks?: readonly FormBlockDef[];
  withBlockCallbacks?: boolean;
}) {
  const onSelect = vi.fn();
  const onAdd = vi.fn();
  const onMove = vi.fn();
  const onRemove = vi.fn();
  const onBlockCreate = vi.fn();
  const onBlockRename = vi.fn();
  const onBlockRemove = vi.fn();
  const onBlockMove = vi.fn();
  const onBlockColumns = vi.fn();
  const onFieldAssign = vi.fn();
  render(
    <FieldListCard
      fields={overrides?.fields ?? FIELDS}
      selectedPath={overrides?.selectedPath ?? null}
      bindings={overrides?.bindings}
      columnTypeOf={() => "varchar(128)"}
      blocks={overrides?.blocks}
      onSelect={onSelect}
      onAdd={onAdd}
      onMove={onMove}
      onRemove={onRemove}
      {...(overrides?.withBlockCallbacks
        ? {
            onBlockCreate,
            onBlockRename,
            onBlockRemove,
            onBlockMove,
            onBlockColumns,
            onFieldAssign,
          }
        : {})}
    />,
  );
  return {
    onSelect,
    onAdd,
    onMove,
    onRemove,
    onBlockCreate,
    onBlockRename,
    onBlockRemove,
    onBlockMove,
    onBlockColumns,
    onFieldAssign,
  };
}

/** 块节头定位（title span → 最近分节头 div；SPAN 过滤排除归属下拉的 option 同名项） */
function blockHead(title: string): HTMLElement {
  const span = screen
    .getAllByText(title)
    .find((element) => element.tagName === "SPAN") as HTMLElement;
  expect(span, `块节头「${title}」`).toBeTruthy();
  return span.closest("div") as HTMLElement;
}

function headButton(head: HTMLElement, label: string): HTMLButtonElement {
  const button = [...head.querySelectorAll("button")].find(
    (entry) => entry.textContent === label,
  ) as HTMLButtonElement;
  expect(button, `节头按钮「${label}」`).toBeTruthy();
  return button;
}

describe("FieldListCard（分节结构）", () => {
  test("块列数选择器回传（1..3）", () => {
    const { onBlockColumns } = setup({
      fields: BLOCKED_FIELDS,
      blocks: BLOCKS,
      withBlockCallbacks: true,
    });
    fireEvent.change(screen.getByLabelText("块列数 申请信息"), { target: { value: "2" } });
    expect(onBlockColumns).toHaveBeenCalledWith("apply", 2);
  });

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

describe("FieldListCard（选中与键盘可达）", () => {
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

  test("操作钮不触发行选中（RowActions 容器阻断冒泡）", () => {
    const { onSelect, onRemove } = setup();
    const row = screen.getByRole("button", { name: "字段 报修标题" });
    // 行体自身 = ListRow div[role=button]；操作钮容器 = RowActions span（上移钮的父元素）
    const opsContainer = [...row.querySelectorAll("button")].find(
      (button) => button.textContent === "上移",
    )!.parentElement!;
    fireEvent.click(opsContainer);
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

/* ---------- R13 块分节（blocks 供给模式） ---------- */

describe("FieldListCard（块分节呈现——R13）", () => {
  test("按块目录序分节（节头 = 块 title + 计数）", () => {
    setup({ fields: BLOCKED_FIELDS, blocks: BLOCKS });
    expect(blockHead("申请信息").textContent).toContain("2 个字段");
    expect(blockHead("变更明细").textContent).toContain("1 个字段");
    // 子表 / 孙表分节照旧（level > 0 仍走 FieldListSection；子表 Tag + 行类型文案双现）
    expect(screen.getAllByText("子表").length).toBeGreaterThan(0);
  });

  test("未供给 blocks = 未分块模式零变化（无未分组节、主表分节照旧）", () => {
    setup();
    expect(screen.queryByText("未分组")).toBeNull();
    expect(screen.queryByText("归属块 title")).toBeNull();
    expect(screen.getByText("主表")).toBeTruthy();
  });

  test("子表容器整块随其 group 落块节（R13-d）；行点击回传容器路径", () => {
    const { onSelect } = setup({
      fields: BLOCKED_FIELDS,
      blocks: BLOCKS,
      withBlockCallbacks: true,
    });
    const containerRow = screen.getByRole("button", { name: "字段 明细" });
    expect(containerRow.textContent).toContain("子表");
    fireEvent.click(containerRow);
    expect(onSelect).toHaveBeenCalledWith([2]);
  });

  test("「未分组」节恒在尾部 + 警示文案注明后端权威；无块字段行标红「未归属」", () => {
    setup({ fields: BLOCKED_FIELDS, blocks: BLOCKS, withBlockCallbacks: true });
    const freeRow = screen.getByRole("button", { name: "字段 自由字段" });
    expect(freeRow.textContent).toContain("未归属");
    expect(blockHead("未分组").textContent).toContain(
      "未归属内容块——发布校验将拦截（以后端 Check13 为权威）",
    );
    expect(blockHead("未分组").textContent).toContain("1 个字段");
  });

  test("全归块时未分组节仍保留（空节——「+ 内容块」入口锚位）", () => {
    setup({
      fields: [field({ key: "a", label: "A", group: "apply" })],
      blocks: BLOCKS,
      withBlockCallbacks: true,
    });
    expect(blockHead("未分组").textContent).toContain("0 个字段");
  });

  test("添加入口携默认归属块：块节头 onAdd(null, blockKey)；未分组节 onAdd(null, null)", () => {
    const { onAdd } = setup({ fields: BLOCKED_FIELDS, blocks: BLOCKS, withBlockCallbacks: true });
    fireEvent.click(headButton(blockHead("申请信息"), "添加字段"));
    expect(onAdd).toHaveBeenCalledWith(null, "apply");
    fireEvent.click(headButton(blockHead("未分组"), "添加字段"));
    expect(onAdd).toHaveBeenCalledWith(null, null);
  });

  test("块上移/下移回传（首上移 / 尾下移禁用）", () => {
    const { onBlockMove } = setup({
      fields: BLOCKED_FIELDS,
      blocks: BLOCKS,
      withBlockCallbacks: true,
    });
    expect(headButton(blockHead("申请信息"), "上移").disabled).toBe(true);
    expect(headButton(blockHead("申请信息"), "下移").disabled).toBe(false);
    expect(headButton(blockHead("变更明细"), "上移").disabled).toBe(false);
    expect(headButton(blockHead("变更明细"), "下移").disabled).toBe(true);
    fireEvent.click(headButton(blockHead("变更明细"), "上移"));
    expect(onBlockMove).toHaveBeenCalledWith("items-blk", -1);
  });

  test("块删除仅空块可用：非空禁用；空块回传 onBlockRemove", () => {
    const { onBlockRemove } = setup({
      fields: BLOCKED_FIELDS,
      blocks: [...BLOCKS, { blockKey: "empty", title: "空块", sortNo: 3 }],
      withBlockCallbacks: true,
    });
    expect(headButton(blockHead("申请信息"), "删除").disabled).toBe(true);
    const emptyDelete = headButton(blockHead("空块"), "删除");
    expect(emptyDelete.disabled).toBe(false);
    fireEvent.click(emptyDelete);
    expect(onBlockRemove).toHaveBeenCalledWith("empty");
  });

  test("块重命名内联表单：预填现标题，确定回传新标题；取消不回传", () => {
    const { onBlockRename } = setup({
      fields: BLOCKED_FIELDS,
      blocks: BLOCKS,
      withBlockCallbacks: true,
    });
    fireEvent.click(headButton(blockHead("申请信息"), "重命名"));
    const input = screen.getByLabelText("块名称") as HTMLInputElement;
    expect(input.value).toBe("申请信息");
    fireEvent.change(input, { target: { value: "报修申请" } });
    fireEvent.click(screen.getByRole("button", { name: "确定" }));
    expect(onBlockRename).toHaveBeenCalledWith("apply", "报修申请");
    // 取消沿：无回传且表单收起
    fireEvent.click(headButton(blockHead("申请信息"), "重命名"));
    fireEvent.change(screen.getByLabelText("块名称"), { target: { value: "草稿名" } });
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    expect(onBlockRename).toHaveBeenCalledTimes(1);
    expect(screen.queryByLabelText("块名称")).toBeNull();
  });

  test("「+ 内容块」内联表单：空标题收起不回传；再开填写确定回传", () => {
    const { onBlockCreate } = setup({
      fields: BLOCKED_FIELDS,
      blocks: BLOCKS,
      withBlockCallbacks: true,
    });
    fireEvent.click(screen.getByRole("button", { name: "+ 内容块" }));
    fireEvent.click(screen.getByRole("button", { name: "确定" }));
    expect(onBlockCreate).not.toHaveBeenCalled();
    // 空标题沿直接收起（零静默建块）；重开填写回传
    expect(screen.queryByLabelText("新块名称")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "+ 内容块" }));
    fireEvent.change(screen.getByLabelText("新块名称"), { target: { value: "附件块" } });
    fireEvent.click(screen.getByRole("button", { name: "确定" }));
    expect(onBlockCreate).toHaveBeenCalledWith("附件块");
  });

  test("未挂 onBlockCreate 时「+ 内容块」入口隐藏", () => {
    setup({ fields: BLOCKED_FIELDS, blocks: BLOCKS });
    expect(screen.queryByRole("button", { name: "+ 内容块" })).toBeNull();
  });

  test("行「归属」选择器回传 moveFieldToBlock 语义（空值 = 移出块）", () => {
    const { onFieldAssign } = setup({
      fields: BLOCKED_FIELDS,
      blocks: BLOCKS,
      withBlockCallbacks: true,
    });
    const assign = screen.getByLabelText("归属块 title") as HTMLSelectElement;
    expect(assign.value).toBe("apply");
    fireEvent.change(assign, { target: { value: "items-blk" } });
    expect(onFieldAssign).toHaveBeenCalledWith([0], "items-blk");
    fireEvent.change(screen.getByLabelText("归属块 free"), { target: { value: "" } });
    expect(onFieldAssign).toHaveBeenCalledWith([3], null);
  });
});
