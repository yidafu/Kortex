import { describe, expect, it, vi } from "vitest";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { act } from "react";
import { DynamicForm, type DynamicFormProps } from "./DynamicForm";
import { runSubmitPipeline } from "../pipeline/submit-pipeline";
import { fieldOf, pkgOf } from "../fixtures";
import type { RenderPackage, SubmitPayload } from "../contract/schema";
import type { FieldValues } from "../condition/evaluate";
import type { DictItem } from "../contract/schema";

const DEFAULT_WIDGETS = {
  string: "input",
  text: "textarea",
  integer: "number-input",
  decimal: "number-input",
  money: "amount-input",
  boolean: "switch",
  date: "date-picker",
  datetime: "datetime-picker",
  enum: "select",
  enum_multi: "multi-select",
  subtable: "table-editor",
} as const;

function renderForm(
  pkg: RenderPackage,
  props?: Partial<DynamicFormProps>,
): ReturnType<typeof render> {
  return render(
    <DynamicForm
      pkg={pkg}
      defaultWidgets={{ ...DEFAULT_WIDGETS }}
      onSubmit={() => undefined}
      {...props}
    />,
  );
}

describe("DynamicForm 渲染主链", () => {
  it("字段渲染 + 必填星标 + 分节布局（layout group 保真）", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "name", label: "名称", required: true }),
        fieldOf({ key: "note", label: "备注", dataType: "text" }),
      ],
      layout: [
        {
          type: "group",
          title: "基础信息",
          columns: 2,
          children: [{ type: "field", key: "name", span: 2 }],
        },
        { type: "field", key: "note" },
      ],
    });
    renderForm(pkg);
    expect(screen.getByText("名称")).toBeDefined();
    expect(screen.getByText("备注")).toBeDefined();
    expect(screen.getByText("基础信息")).toBeDefined();
    expect(screen.getByLabelText("名称")).toBeDefined();
    // 必填星标
    expect(document.querySelector('[data-kx-field="name"] [data-kx-required=""]')).not.toBeNull();
  });

  it("初值回填（data.main）与静态默认值兜底", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "a", label: "A" }),
        fieldOf({ key: "b", label: "B", dataType: "integer", fieldConfig: { defaultValue: "5" } }),
      ],
      main: { a: "from-server" },
    });
    renderForm(pkg);
    expect((screen.getByLabelText("A") as HTMLInputElement).value).toBe("from-server");
    expect((screen.getByLabelText("B") as HTMLInputElement).value).toBe("5");
  });

  it("computed 字段服务端试算值展示", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "total", label: "合计", dataType: "decimal", semanticRole: "computed" }),
      ],
    });
    // computed 字段不在 editableFields 也可展示（只读）
    pkg.nodeContext.editableFields = [];
    pkg.data.computed = { total: 42 };
    renderForm(pkg);
    expect((screen.getByLabelText("合计") as HTMLInputElement).value).toBe("42");
  });
});

describe("DynamicForm 字典与选项预取", () => {
  it("dictBatchLoader 优先（四查法第四查单请求）→ 选项渲染", async () => {
    const items: DictItem[] = [
      { code: "high", label: "高" },
      { code: "low", label: "低" },
    ];
    const batchLoader = vi.fn().mockResolvedValue({ level: items });
    const pkg = pkgOf({
      fields: [
        fieldOf({
          key: "level",
          label: "级别",
          dataType: "enum",
          widget: "select",
          dictKey: "level",
        }),
      ],
      dictRefs: [{ dictKey: "level", structure: "FLAT" }],
    });
    renderForm(pkg, { dictBatchLoader: batchLoader });
    await waitFor(() => {
      expect(batchLoader).toHaveBeenCalledWith(["level"]);
    });
    await waitFor(() => {
      expect(screen.getByRole("option", { name: "高" })).toBeDefined();
    });
  });

  it("dictLoader 逐键拉取（无批量端口时回退）", async () => {
    const loader = vi.fn().mockResolvedValue([{ code: "a", label: "A" }]);
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "e", label: "枚举", dataType: "enum", widget: "select", dictKey: "d1" }),
      ],
      dictRefs: [{ dictKey: "d1", structure: "FLAT" }],
    });
    renderForm(pkg, { dictLoader: loader });
    await waitFor(() => {
      expect(loader).toHaveBeenCalledWith("d1");
    });
    await waitFor(() => {
      expect(screen.getByRole("option", { name: "A" })).toBeDefined();
    });
  });
});

describe("DynamicForm 提交链（管线 + 在途锁 + oracle 锚）", () => {
  const pkg = pkgOf({
    fields: [
      fieldOf({ key: "name", label: "名称" }),
      fieldOf({ key: "qty", label: "数量", dataType: "integer" }),
    ],
  });

  it("提交产出规范化载荷（trim/数值化）；oracle 锚 = 与 runSubmitPipeline 逐字段一致", async () => {
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    const valuesSeen: FieldValues[] = [];
    renderForm(pkg, {
      onSubmit,
      onValuesChange: (values) => valuesSeen.push(values),
    });
    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "  告警单 " } });
    fireEvent.change(screen.getByLabelText("数量"), { target: { value: "3" } });
    await waitFor(() => {
      // 状态面持原始串（widget=number-input 时才是 number）；规范化发生在管线
      expect(valuesSeen.at(-1)).toMatchObject({ name: "  告警单 ", qty: "3" });
    });
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledTimes(1);
    });
    const payload = onSubmit.mock.calls[0]?.[0] as SubmitPayload;
    expect(payload.main).toEqual({ name: "告警单", qty: 3 });
    // oracle 锚（§3.7.4）：headless 链产物与内置链产物逐字段一致
    const headless = runSubmitPipeline(pkg, valuesSeen.at(-1) ?? {});
    expect(headless.ok).toBe(true);
    if (headless.ok) expect(headless.payload).toEqual(payload);
  });

  it("必填校验回显字段级错误、不触发出网回调", async () => {
    const onSubmit = vi.fn();
    renderForm(pkgOf({ fields: [fieldOf({ key: "name", label: "名称", required: true })] }), {
      onSubmit,
    });
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(screen.getByRole("alert")).toBeDefined();
    });
    expect(onSubmit).not.toHaveBeenCalled();
    // 输入后错误清除
    fireEvent.change(screen.getByLabelText("名称"), { target: { value: "x" } });
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledTimes(1);
    });
  });

  it("在途锁：提交期间按钮禁用、双击单发", async () => {
    let release: (() => void) | undefined;
    const onSubmit = vi.fn(
      () =>
        new Promise<void>((resolve) => {
          release = resolve;
        }),
    );
    renderForm(pkg, { onSubmit });
    const button = screen.getByRole("button", { name: "提交" }) as HTMLButtonElement;
    fireEvent.click(button);
    await waitFor(() => {
      expect(button.disabled).toBe(true);
    });
    fireEvent.click(button); // 双击吞没
    expect(onSubmit).toHaveBeenCalledTimes(1);
    await act(async () => {
      release?.();
    });
    await waitFor(() => {
      expect(button.disabled).toBe(false);
    });
  });

  it("H2 beforeSubmit veto：不进管线不出网", async () => {
    const onSubmit = vi.fn();
    const beforeSubmit = vi.fn().mockResolvedValue(false);
    renderForm(pkg, { onSubmit, beforeSubmit });
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(beforeSubmit).toHaveBeenCalled();
    });
    expect(onSubmit).not.toHaveBeenCalled();
  });

  it("helpers.setFieldErrors：422xx 字段错误回显", async () => {
    renderForm(pkg, {
      onSubmit: (_payload, helpers) => {
        helpers.setFieldErrors([{ field: "name", message: "名称重复" }]);
      },
    });
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(screen.getByText("名称重复")).toBeDefined();
    });
  });

  it("H4b valueGuards：reject 原值不落 + 字段级错误；value 变换后落状态", async () => {
    renderForm(pkg, {
      valueGuards: {
        qty: ({ next }) => {
          const numeric = Number(next);
          return next !== "" && Number.isFinite(numeric) && numeric > 100
            ? { reject: "数量超限" }
            : { value: next };
        },
      },
    });
    const input = screen.getByLabelText("数量") as HTMLInputElement;
    fireEvent.change(input, { target: { value: "200" } });
    await waitFor(() => {
      expect(screen.getByText("数量超限")).toBeDefined();
    });
    // 原值不落（reject 后状态保持前值）
    expect(
      screen.getByText("数量超限") && (screen.getByLabelText("数量") as HTMLInputElement).value,
    ).not.toBe("200");
    fireEvent.change(input, { target: { value: "50" } });
    await waitFor(() => {
      expect((screen.getByLabelText("数量") as HTMLInputElement).value).toBe("50");
    });
  });

  it("H1 onReady 通知一次", async () => {
    const onReady = vi.fn();
    renderForm(pkg, { onReady });
    await waitFor(() => {
      expect(onReady).toHaveBeenCalledTimes(1);
    });
  });
});

describe("DynamicForm 审批意见（nodeContext.comment）", () => {
  it("意见段渲染 + 必填校验 + 随包提交", async () => {
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    const pkg = pkgOf({
      fields: [fieldOf({ key: "a", label: "A" })],
      comment: { fieldKey: "comment", required: true },
    });
    renderForm(pkg, { onSubmit });
    const textarea = screen.getByLabelText("审批意见") as HTMLTextAreaElement;
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(screen.getByText("请填写审批意见")).toBeDefined();
    });
    expect(onSubmit).not.toHaveBeenCalled();
    fireEvent.change(textarea, { target: { value: "同意" } });
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledTimes(1);
    });
    const call = onSubmit.mock.calls[0];
    expect(call && (call[0] as SubmitPayload).comment).toBe("同意");
  });

  it("commentToolbar 插槽 insertComment 追加", () => {
    renderForm(
      pkgOf({
        fields: [fieldOf({ key: "a", label: "A" })],
        comment: { fieldKey: "comment", required: false },
      }),
      {
        commentToolbar: ({ insertComment }) => (
          <button type="button" onClick={() => insertComment("已核实")}>
            常用语
          </button>
        ),
      },
    );
    fireEvent.click(screen.getByRole("button", { name: "常用语" }));
    expect((screen.getByLabelText("审批意见") as HTMLTextAreaElement).value).toBe("已核实");
    fireEvent.click(screen.getByRole("button", { name: "常用语" }));
    expect((screen.getByLabelText("审批意见") as HTMLTextAreaElement).value).toBe("已核实 已核实");
  });
});

describe("DynamicForm 联动（结构化条件 any-of）", () => {
  it("hide/show 联动随值重算（HIDE > SHOW 保守优先）", async () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({
          key: "level",
          label: "级别",
          dataType: "enum",
          widget: "select",
          fieldConfig: {
            options: [
              { label: "高", value: "high" },
              { label: "低", value: "low" },
            ],
          },
        }),
        fieldOf({ key: "extra", label: "补充说明", dataType: "text" }),
      ],
      linkage: [
        {
          ruleKey: "r1",
          when: { type: "leaf", fieldKey: "level", operator: "eq", value: "high" },
          effect: "hide",
          targetKey: "extra",
        },
      ],
    });
    renderForm(pkg);
    expect(screen.getByLabelText("补充说明")).toBeDefined();
    fireEvent.change(screen.getByLabelText("级别"), { target: { value: "high" } });
    await waitFor(() => {
      expect(screen.queryByLabelText("补充说明")).toBeNull();
    });
    fireEvent.change(screen.getByLabelText("级别"), { target: { value: "low" } });
    await waitFor(() => {
      expect(screen.getByLabelText("补充说明")).toBeDefined();
    });
  });

  it("disable 联动落只读（不可输入）", async () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "flag", label: "开关", dataType: "boolean", widget: "switch" }),
        fieldOf({ key: "note", label: "说明" }),
      ],
      linkage: [
        {
          ruleKey: "r",
          when: { type: "leaf", fieldKey: "flag", operator: "eq", value: true },
          effect: "disable",
          targetKey: "note",
        },
      ],
    });
    renderForm(pkg);
    const note = screen.getByLabelText("说明") as HTMLInputElement;
    expect(note.readOnly).toBe(false);
    fireEvent.click(screen.getByLabelText("开关"));
    await waitFor(() => {
      expect((screen.getByLabelText("说明") as HTMLInputElement).readOnly).toBe(true);
    });
  });
});

describe("DynamicForm 渲染包重置（FE-PKG-06 身份 diff）", () => {
  it("同身份重拉不重置在填值；换节点整体重置", async () => {
    const basePkg = pkgOf({ fields: [fieldOf({ key: "a", label: "A" })] });
    const { rerender } = renderForm(basePkg);
    fireEvent.change(screen.getByLabelText("A"), { target: { value: "typed" } });
    await waitFor(() => {
      expect((screen.getByLabelText("A") as HTMLInputElement).value).toBe("typed");
    });
    // 同身份重拉（引用变、六元组不变）
    const sameIdentity = pkgOf({
      fields: [fieldOf({ key: "a", label: "A" })],
      main: { a: "server" },
    });
    rerender(
      <DynamicForm
        pkg={sameIdentity}
        defaultWidgets={{ ...DEFAULT_WIDGETS }}
        onSubmit={() => undefined}
      />,
    );
    expect((screen.getByLabelText("A") as HTMLInputElement).value).toBe("typed");
    // 换节点（身份变化）→ 重置为新包初值
    const otherNode = pkgOf({
      fields: [fieldOf({ key: "a", label: "A" })],
      main: { a: "fresh" },
    });
    otherNode.bindingRef.nodeKey = "n2";
    rerender(
      <DynamicForm
        pkg={otherNode}
        defaultWidgets={{ ...DEFAULT_WIDGETS }}
        onSubmit={() => undefined}
      />,
    );
    await waitFor(() => {
      expect((screen.getByLabelText("A") as HTMLInputElement).value).toBe("fresh");
    });
  });
});

describe("DynamicForm 子表（table-editor）", () => {
  const subtablePkg = () =>
    pkgOf({
      fields: [
        fieldOf({
          key: "items",
          label: "明细",
          dataType: "subtable",
          widget: "table-editor",
          children: [
            fieldOf({ key: "qty", label: "数量", dataType: "integer", widget: "number-input" }),
          ],
        }),
      ],
      editableFields: ["items", "items.qty"],
      rowOperations: { items: { add: true, delete: true } },
      subtables: [{ key: "items", primaryRowId: 7, rows: [{ rowId: 7, qty: 2 }] }],
    });

  it("既有行渲染 + 行内单元格复用 widget 管线（renderCell）", async () => {
    renderForm(subtablePkg());
    const cell = await screen.findByLabelText("数量");
    expect((cell as HTMLInputElement).value).toBe("2");
  });

  it("增行/删行/行内编辑随提交投影（rowId 保留）", async () => {
    const onSubmit = vi.fn().mockResolvedValue(undefined);
    renderForm(subtablePkg(), { onSubmit });
    fireEvent.click(screen.getByRole("button", { name: "添加一行" }));
    const cells = await screen.findAllByLabelText("数量");
    expect(cells).toHaveLength(2);
    fireEvent.change(cells[1] as HTMLInputElement, { target: { value: "9" } });
    fireEvent.click(screen.getByRole("button", { name: "提交" }));
    await waitFor(() => {
      expect(onSubmit).toHaveBeenCalledTimes(1);
    });
    const payload = onSubmit.mock.calls[0]?.[0] as SubmitPayload;
    expect(payload.subtables).toEqual([{ key: "items", rows: [{ rowId: 7, qty: 2 }, { qty: 9 }] }]);
  });

  it("CSV 导入行（import 开关开启时）", async () => {
    const pkg = subtablePkg();
    pkg.nodeContext.rowOperations = { items: { add: true, delete: true, import: true } };
    renderForm(pkg);
    const file = new File(["数量\n5\n6"], "rows.csv", { type: "text/csv" });
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    fireEvent.change(input, { target: { files: [file] } });
    await waitFor(() => {
      expect(screen.getAllByLabelText("数量")).toHaveLength(3);
    });
  });
});

describe("DynamicForm 视角语义（渲染包携带，FE §8.4）", () => {
  it("HISTORY 不显示提交按钮且全只读", () => {
    renderForm(pkgOf({ fields: [fieldOf({ key: "a", label: "A" })], viewMode: "HISTORY" }), {
      onSubmit: () => undefined,
    });
    expect((screen.getByLabelText("A") as HTMLInputElement).readOnly).toBe(true);
    expect(screen.queryByRole("button", { name: "提交" })).toBeNull();
  });
});

describe("DynamicForm 块分节（R13 §4.14.1 最小呈现）", () => {
  it("blocks 存在时按块目录分节（节标题 = 块 title；group 归节）", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "device", label: "设备", group: "apply" }),
        fieldOf({ key: "phone", label: "电话", group: "apply" }),
        fieldOf({ key: "comment", label: "意见", group: "approve" }),
      ],
      blocks: [
        { blockKey: "approve", title: "审批块", sortNo: 2 },
        { blockKey: "apply", title: "申请块", sortNo: 1 },
      ],
    });
    const { container } = renderForm(pkg);
    // 节序 = sortNo 序（申请块在前）；字段落各自节
    const sections = [...container.querySelectorAll("section[data-kx-section]")];
    expect(sections.map((section) => section.getAttribute("data-kx-section"))).toEqual([
      "申请块",
      "审批块",
    ]);
    expect(screen.getByLabelText("设备")).toBeDefined();
    expect(screen.getByLabelText("意见")).toBeDefined();
    // 无 warning 标记（全字段归块）
    expect(container.querySelector("section[data-kx-warning]")).toBeNull();
  });

  it("无 group / 悬空 group 字段入尾部「未分组」警示节（data-kx-warning）", () => {
    const pkg = pkgOf({
      fields: [
        fieldOf({ key: "a", label: "A", group: "blk" }),
        fieldOf({ key: "free", label: "自由" }),
      ],
      blocks: [{ blockKey: "blk", title: "基础", sortNo: 1 }],
    });
    const { container } = renderForm(pkg);
    const warning = container.querySelector("section[data-kx-warning]");
    expect(warning).not.toBeNull();
    expect(warning?.getAttribute("data-kx-section")).toBe("未分组");
    expect(warning?.querySelector('[data-kx-field="free"]')).not.toBeNull();
    expect(screen.getByText("未分组")).toBeDefined();
  });

  it("子表容器整块随其 group 落节（R13-d 不拆半）；blocks 缺席渲染结构零变化", () => {
    const subtable = fieldOf({
      key: "items",
      label: "明细",
      dataType: "subtable",
      widget: "table-editor",
      group: "items-block",
      children: [
        fieldOf({ key: "qty", label: "数量", dataType: "integer", widget: "number-input" }),
      ],
    });
    const pkg = pkgOf({
      fields: [subtable],
      editableFields: ["items", "items.qty"],
      rowOperations: { items: { add: true, delete: true } },
      blocks: [{ blockKey: "items-block", title: "明细块", sortNo: 1 }],
    });
    const { container } = renderForm(pkg);
    expect(screen.getByText("明细块")).toBeDefined();
    // 子表容器整体在明细块节内（列字段随容器，不独立归节）
    const blockSection = container.querySelector('section[data-kx-section="明细块"]');
    expect(blockSection?.querySelector('[data-kx-field="items"]')).not.toBeNull();

    // blocks 缺席 → 回落布局展开（无标题匿名节、无 warning——既有渲染结构零变化）
    const plain = pkgOf({
      fields: [fieldOf({ key: "solo", label: "单字段" })],
      editableFields: ["solo"],
    });
    const { container: plainContainer, unmount } = renderForm(plain);
    const plainSections = plainContainer.querySelectorAll("section[data-kx-section]");
    expect(plainSections).toHaveLength(1);
    expect(plainSections[0]?.getAttribute("data-kx-section")).toBe("");
    expect(plainContainer.querySelector("section[data-kx-warning]")).toBeNull();
    expect(screen.getByLabelText("单字段")).toBeDefined();
    unmount();
  });
});
