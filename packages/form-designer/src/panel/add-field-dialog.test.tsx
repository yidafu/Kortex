/**
 * 添加字段弹框测试（分节表 + AddFieldDialog 语义锚——原 add-field-dialog.test
 * 语义对照迁移 + K2 换轨）：打开即重置全新草稿（键预生成）/ 三连校验拒写 / D40 禁嵌套
 * （子表列位不出示子表）/ 字典键目录注入 / deadline 标记落 semanticRole / 兼容集过滤
 * （默认组件取 form-meta 映射）。
 */

import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { AddFieldDialog } from "./add-field-dialog";
import type { DictKeyOption } from "../property/property-card";
import type { DictBinding } from "../model/schema";
import type {
  DefaultWidgetMap,
  FormBlockDef,
  FormFieldDef,
  WidgetMeta,
} from "@kortex/form-runtime";

const WIDGETS: WidgetMeta[] = [
  {
    widgetKey: "input",
    name: "单行输入",
    dataTypes: ["string", "integer", "text"],
    source: "BUILTIN",
    status: "ENABLED",
  },
  {
    widgetKey: "select",
    name: "下拉选择",
    dataTypes: ["string", "enum", "enum_multi"],
    source: "BUILTIN",
    status: "ENABLED",
    dictStructure: null,
  },
  {
    widgetKey: "tree-select",
    name: "树形选择",
    dataTypes: ["enum"],
    source: "BUILTIN",
    status: "ENABLED",
    dictStructure: "TREE",
  },
];

const DICT_OPTIONS: DictKeyOption[] = [
  { value: "fault_category", label: "故障分类（fault_category）" },
];

function resolveDict(dictKey: string): DictBinding {
  return { dictKey, structure: "FLAT" };
}

const DEFAULT_WIDGETS: DefaultWidgetMap = { string: "input", enum: "select" };

const BLOCKS: FormBlockDef[] = [
  { blockKey: "apply", title: "申请信息", sortNo: 1 },
  { blockKey: "approve", title: "审批意见", sortNo: 2 },
];

function renderDialog(props: {
  open?: boolean;
  parentPath?: Parameters<typeof AddFieldDialog>[0]["parentPath"];
  onCreated?: (field: FormFieldDef) => void;
  fields?: readonly FormFieldDef[];
  blocks?: readonly FormBlockDef[];
  defaultBlockKey?: string | null;
}): ReturnType<typeof render> {
  return render(
    <AddFieldDialog
      open={props.open ?? false}
      parentPath={props.parentPath ?? null}
      fields={props.fields ?? []}
      widgets={WIDGETS}
      defaultWidgets={DEFAULT_WIDGETS}
      resolveDictStructure={resolveDict}
      dictKeyOptions={DICT_OPTIONS}
      blocks={props.blocks}
      defaultBlockKey={props.defaultBlockKey}
      onClose={() => undefined}
      onCreated={props.onCreated ?? vi.fn()}
    />,
  );
}

/** 先关后开：草稿重置挂在 open 翻转沿——直挂 open=true 会跳过重置 */
function openDialog(props?: Parameters<typeof renderDialog>[0]): void {
  const view = renderDialog({ ...props, open: false });
  view.rerender(
    <AddFieldDialog
      open
      parentPath={props?.parentPath ?? null}
      fields={props?.fields ?? []}
      widgets={WIDGETS}
      defaultWidgets={DEFAULT_WIDGETS}
      resolveDictStructure={resolveDict}
      dictKeyOptions={DICT_OPTIONS}
      blocks={props?.blocks}
      defaultBlockKey={props?.defaultBlockKey}
      onClose={() => undefined}
      onCreated={props?.onCreated ?? vi.fn()}
    />,
  );
}

describe("AddFieldDialog（要素一次填就）", () => {
  test("打开即重置全新草稿：键预生成 field_1（全树唯一域避撞）", () => {
    openDialog();
    const keyInput = screen.getByLabelText("字段标识") as HTMLInputElement;
    expect(keyInput.value).toBe("field_1");
  });

  test("键预生成避开既有键（flattenFields 全树拍平域）", () => {
    openDialog({
      fields: [{ key: "field_1", label: "占位", dataType: "string", widget: "input" }],
    });
    expect((screen.getByLabelText("字段标识") as HTMLInputElement).value).toBe("field_2");
  });

  test("合法创建回传：widget 取 defaultWidgets 映射、标签缺省带键名", () => {
    const onCreated = vi.fn();
    openDialog({ onCreated });
    fireEvent.change(screen.getByLabelText("字段名称"), { target: { value: "报修标题" } });
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    expect(onCreated).toHaveBeenCalledTimes(1);
    const created = onCreated.mock.calls[0]?.[0] as FormFieldDef;
    expect(created).toMatchObject({ key: "field_1", label: "报修标题", widget: "input" });
  });

  test("键三连校验拒写：SQL 关键字（desc）与格式非法均拦截", () => {
    const onCreated = vi.fn();
    openDialog({ onCreated });
    const keyInput = screen.getByLabelText("字段标识");
    fireEvent.change(keyInput, { target: { value: "desc" } });
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    expect(onCreated).not.toHaveBeenCalled();
    expect(screen.getByRole("alert").textContent).toContain("SQL 关键字");
    fireEvent.change(keyInput, { target: { value: "Bad-Key" } });
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    expect(onCreated).not.toHaveBeenCalled();
    expect(screen.getByRole("alert").textContent).toContain("标识需满足");
  });

  test("必填与 deadline 标记落字段（semanticRole=deadline）", () => {
    const onCreated = vi.fn();
    openDialog({ onCreated });
    fireEvent.click(screen.getByRole("switch", { name: "是否必填" }));
    fireEvent.click(screen.getByRole("switch", { name: "截止时间标记" }));
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    const created = onCreated.mock.calls[0]?.[0] as FormFieldDef;
    expect(created.required).toBe(true);
    expect(created.semanticRole).toBe("deadline");
  });
});

describe("AddFieldDialog（字典键目录注入——K2 无手输降级）", () => {
  test("切 enum 出示字典键下拉（目录项注入，非手输 Input）；选中落 dictKey", () => {
    const onCreated = vi.fn();
    openDialog({ onCreated });
    fireEvent.change(screen.getByLabelText("数据类型"), { target: { value: "enum" } });
    const dictSelect = screen.getByLabelText("字典键") as HTMLSelectElement;
    expect(dictSelect.tagName).toBe("SELECT");
    fireEvent.change(dictSelect, { target: { value: "fault_category" } });
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    expect(onCreated).toHaveBeenCalledWith(
      expect.objectContaining({ dataType: "enum", dictKey: "fault_category" }),
    );
  });

  test("绑 FLAT 字典后兼容集不纳入 TREE 专用条目（resolveDictStructure 桩恒 FLAT 口径）", () => {
    // 登记缺口：本用例原名为「绑 TREE 字典后兼容集重滤（tree-select 进、select 出）」，
    // 与本文件 :50-52 的 resolveDict() 恒返 { structure: "FLAT" } 相反——TREE 重滤臂
    // （model/schema.ts:147-151 的 widget.dictStructure === dictBinding.structure）
    // 在本组件从未被驱动；改桩驱动该臂需换 renderDialog/openDialog 的注入拓扑且本机
    // 无法跑测试验证，故按名实如实化处置。TREE 兼容集另有两处覆盖：
    // property/cards/widget-card.test.tsx:65-73（卡面注入 TREE 桩）与
    // model/schema.test.ts:89-96（compatibleWidgets 直调，钉 ["select","tree-select"]）。
    openDialog();
    fireEvent.change(screen.getByLabelText("数据类型"), { target: { value: "enum" } });
    const widgetSelect = screen.getByLabelText("组件类型") as HTMLSelectElement;
    const unbound = [...widgetSelect.options].map((option) => option.value);
    expect(unbound).toContain("select"); // 通用条目（dictStructure null）
    expect(unbound).not.toContain("tree-select"); // TREE 专用条目不适用
    fireEvent.change(screen.getByLabelText("字典键"), { target: { value: "fault_category" } });
    const bound = [...(screen.getByLabelText("组件类型") as HTMLSelectElement).options].map(
      (option) => option.value,
    );
    expect(bound).toContain("select"); // FLAT 形态匹配（通用 ∪ FLAT）
    expect(bound).not.toContain("tree-select");
  });

  test("非字典形态不出字典键行", () => {
    openDialog();
    expect(screen.queryByLabelText("字典键")).toBeNull();
  });
});

describe("AddFieldDialog（D40 禁嵌套）", () => {
  test("主表根：数据类型下拉出示「子表」", () => {
    openDialog({ parentPath: null });
    const select = screen.getByLabelText("数据类型") as HTMLSelectElement;
    expect([...select.options].some((option) => option.value === "subtable")).toBe(true);
  });

  test("子表列位（parentPath 非空）：不出示「子表」，孙表通道关闭；残留 dataType 越界回落 string", () => {
    openDialog({ parentPath: [0] });
    const select = screen.getByLabelText("数据类型") as HTMLSelectElement;
    expect([...select.options].some((option) => option.value === "subtable")).toBe(false);
    // subtable 选项不在集内 → effectiveType 回落 string；组件行出示（非 subtable）
    expect(screen.getByLabelText("组件类型")).toBeTruthy();
  });

  test("subtable 创建：不出组件/字典/必填/deadline 行（子表初始空列）", () => {
    const onCreated = vi.fn();
    openDialog({ onCreated, parentPath: null });
    fireEvent.change(screen.getByLabelText("数据类型"), { target: { value: "subtable" } });
    expect(screen.queryByLabelText("组件类型")).toBeNull();
    expect(screen.queryByRole("switch", { name: "是否必填" })).toBeNull();
    expect(screen.queryByLabelText("字典键")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    const created = onCreated.mock.calls[0]?.[0] as FormFieldDef;
    expect(created.dataType).toBe("subtable");
    expect(created.children).toEqual([]);
  });
});

describe("AddFieldDialog（关闭回路）", () => {
  test("取消按钮回调 onClose", () => {
    const onClose = vi.fn();
    render(
      <AddFieldDialog
        open
        parentPath={null}
        fields={[]}
        widgets={WIDGETS}
        onClose={onClose}
        onCreated={vi.fn()}
      />,
    );
    fireEvent.click(screen.getByRole("button", { name: "取消" }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });
});

/* ---------- R13 块归属选择器（主表根级必选）---------- */

describe("AddFieldDialog（块归属选择器——R13）", () => {
  test("主表根级 + 目录非空：出示归属块下拉（sortNo 序），默认取落点所在块", () => {
    openDialog({ blocks: BLOCKS, defaultBlockKey: "approve" });
    const select = screen.getByLabelText("归属内容块") as HTMLSelectElement;
    expect(select.value).toBe("approve");
    expect([...select.options].map((option) => option.label)).toEqual([
      "选择内容块",
      "申请信息",
      "审批意见",
    ]);
  });

  test("无默认落点块时空值待选；未选即添加被拦（alert 注明发布校验）", () => {
    const onCreated = vi.fn();
    openDialog({ blocks: BLOCKS, onCreated });
    const select = screen.getByLabelText("归属内容块") as HTMLSelectElement;
    expect(select.value).toBe("");
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    expect(onCreated).not.toHaveBeenCalled();
    expect(screen.getByRole("alert").textContent).toContain("请选择归属内容块");
    // 选块后错误清且创建落 group
    fireEvent.change(select, { target: { value: "apply" } });
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    expect(onCreated).toHaveBeenCalledWith(
      expect.objectContaining({ key: "field_1", group: "apply" }),
    );
  });

  test("子表容器创建同必选（R13-d 整块）；创建落 group", () => {
    const onCreated = vi.fn();
    openDialog({ blocks: BLOCKS, defaultBlockKey: "apply", onCreated });
    fireEvent.change(screen.getByLabelText("数据类型"), { target: { value: "subtable" } });
    expect(screen.getByLabelText("归属内容块")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "添加" }));
    expect(onCreated).toHaveBeenCalledWith(
      expect.objectContaining({ dataType: "subtable", group: "apply" }),
    );
  });

  test("列位不出示（列随容器块不持归属）；目录缺席 / 空目录均不出示", () => {
    openDialog({ blocks: BLOCKS, parentPath: [0] });
    expect(screen.queryByLabelText("归属内容块")).toBeNull();
    openDialog({ parentPath: null });
    expect(screen.queryByLabelText("归属内容块")).toBeNull();
    openDialog({ blocks: [], parentPath: null });
    expect(screen.queryByLabelText("归属内容块")).toBeNull();
  });

  test("defaultBlockKey 非法值（目录无此键）回落空值待选", () => {
    openDialog({ blocks: BLOCKS, defaultBlockKey: "ghost" });
    expect((screen.getByLabelText("归属内容块") as HTMLSelectElement).value).toBe("");
  });
});
