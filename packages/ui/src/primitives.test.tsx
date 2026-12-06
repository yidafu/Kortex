// 基础组件单源承接面（2026-12-06 裁定：基础组件统一走 @kortex/ui——裸交互元素收编所需的原语
// 与原生属性透传）。语义/角色/结构断言，不断类名（承 ui.test.tsx 口径）。
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import { Button } from "./button";
import { Checkbox } from "./checkbox";
import { FormField } from "./form-field";
import { FormSection, FormSectionItem } from "./form-section";
import { IconButton } from "./icon-button";
import { Link } from "./link";
import { LinkButton } from "./link-button";
import { ListRow } from "./list-row";
import { RadioGroup } from "./radio-group";
import { RowActions } from "./row-actions";
import { Segmented } from "./segmented";
import { Switch } from "./switch";
import { Table, TBody, Td, Th, THead, Tr } from "./table";

describe("Button——原生属性全透传", () => {
  it("aria-label / title / aria-pressed / style / className 直达原生 button", () => {
    render(
      <Button
        variant="ghost"
        aria-label="收起面板"
        title="收起面板"
        aria-pressed={true}
        className="mine"
        style={{ marginLeft: 8 }}
      >
        ‹
      </Button>,
    );
    const button = screen.getByRole("button", { name: "收起面板" });
    expect(button).toHaveAttribute("type", "button");
    expect(button).toHaveAttribute("title", "收起面板");
    expect(button).toHaveAttribute("aria-pressed", "true");
    expect(button.getAttribute("style")).toContain("margin-left: 8px");
    // 外部 className 与 stylex 原子类并存（不得整体覆盖）
    expect(button.className.split(" ")).toContain("mine");
    expect(button.className.split(" ").length).toBeGreaterThan(1);
  });

  it("onClick 收到原生事件；type 可改 submit", () => {
    const onClick = vi.fn();
    render(
      <Button type="submit" onClick={onClick}>
        提交
      </Button>,
    );
    const button = screen.getByRole("button", { name: "提交" });
    expect(button).toHaveAttribute("type", "submit");
    fireEvent.click(button);
    expect(onClick).toHaveBeenCalledTimes(1);
    expect(onClick.mock.calls[0]?.[0]).toHaveProperty("type", "click");
  });

  it("禁用态不触发 onClick（原生 disabled 语义）", () => {
    const onClick = vi.fn();
    render(
      <Button disabled onClick={onClick}>
        保存
      </Button>,
    );
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    expect(onClick).not.toHaveBeenCalled();
  });
});

describe("IconButton / LinkButton / Link", () => {
  it("IconButton 可达名必填位落 aria-label，禁用态可点性关闭", () => {
    const onClick = vi.fn();
    const { rerender } = render(
      <IconButton aria-label="删除列" onClick={onClick}>
        ×
      </IconButton>,
    );
    fireEvent.click(screen.getByRole("button", { name: "删除列" }));
    expect(onClick).toHaveBeenCalledTimes(1);
    rerender(
      <IconButton aria-label="删除列" disabled onClick={onClick}>
        ×
      </IconButton>,
    );
    fireEvent.click(screen.getByRole("button", { name: "删除列" }));
    expect(onClick).toHaveBeenCalledTimes(1);
  });

  it("LinkButton 透传 disabled 与 title；Link 渲染带 href 的链接", () => {
    const onOpen = vi.fn();
    render(
      <>
        <LinkButton title="/design/forms/a" onClick={onOpen}>
          打开表单
        </LinkButton>
        <LinkButton disabled>停用项</LinkButton>
        <Link href="/design/tables?from=modeling">去建表</Link>
      </>,
    );
    fireEvent.click(screen.getByRole("button", { name: "打开表单" }));
    expect(onOpen).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("button", { name: "停用项" })).toBeDisabled();
    const link = screen.getByRole("link", { name: "去建表" });
    expect(link).toHaveAttribute("href", "/design/tables?from=modeling");
  });
});

describe("ListRow——行选中语义单源", () => {
  it("缺省原生 button，aria-pressed 随 selected", () => {
    const onSelect = vi.fn();
    const { rerender } = render(<ListRow onClick={onSelect}>节点 A</ListRow>);
    const row = screen.getByRole("button", { name: "节点 A" });
    expect(row.tagName).toBe("BUTTON");
    expect(row).toHaveAttribute("aria-pressed", "false");
    rerender(
      <ListRow selected onClick={onSelect}>
        节点 A
      </ListRow>,
    );
    expect(screen.getByRole("button", { name: "节点 A" })).toHaveAttribute("aria-pressed", "true");
  });

  it("树层级缩进随 depth 落行内 paddingInlineStart", () => {
    render(<ListRow depth={2}>子节点</ListRow>);
    expect(screen.getByRole("button", { name: "子节点" })).toHaveAttribute(
      "style",
      expect.stringContaining("padding-inline-start: 42px"),
    );
  });

  it("containsInteractive 降级为 div[role=button]：行体 Enter/Space 激活，行内按钮按键不冒泡为行激活", () => {
    const onRow = vi.fn();
    const onAction = vi.fn();
    render(
      <ListRow containsInteractive selected onClick={onRow}>
        <span>字段 A</span>
        <button type="button" onClick={onAction}>
          上移
        </button>
      </ListRow>,
    );
    const row = screen.getByRole("button", { name: /字段 A/ });
    expect(row.tagName).toBe("DIV");
    expect(row).toHaveAttribute("tabindex", "0");
    expect(row).toHaveAttribute("aria-pressed", "true");
    fireEvent.keyDown(row, { key: "Enter" });
    fireEvent.keyDown(row, { key: " " });
    expect(onRow).toHaveBeenCalledTimes(2);
    fireEvent.keyDown(screen.getByRole("button", { name: "上移" }), { key: "Enter" });
    expect(onRow).toHaveBeenCalledTimes(2);
    fireEvent.click(screen.getByRole("button", { name: "上移" }));
    expect(onAction).toHaveBeenCalledTimes(1);
  });

  it("禁用行：aria-disabled + 不可聚焦 + 点击不触发", () => {
    const onClick = vi.fn();
    render(
      <ListRow disabled onClick={onClick}>
        停用类型
      </ListRow>,
    );
    const row = screen.getByRole("button", { name: "停用类型" });
    expect(row).toBeDisabled();
    fireEvent.click(row);
    expect(onClick).not.toHaveBeenCalled();
  });

  it("card / chip 形态与 RowActions——行动作点击不冒泡为行选中", () => {
    const onRow = vi.fn();
    const onRemove = vi.fn();
    render(
      <>
        <ListRow variant="card" selected>
          告警工单
        </ListRow>
        <ListRow variant="chip">已选类型</ListRow>
        <ListRow containsInteractive onClick={onRow}>
          <span>字段 B</span>
          <RowActions>
            <button type="button" onClick={onRemove}>
              删除
            </button>
          </RowActions>
        </ListRow>
      </>,
    );
    expect(screen.getByRole("button", { name: "告警工单" })).toHaveAttribute(
      "aria-pressed",
      "true",
    );
    expect(screen.getByRole("button", { name: "已选类型" })).toBeInTheDocument();
    fireEvent.click(screen.getByRole("button", { name: "删除" }));
    expect(onRemove).toHaveBeenCalledTimes(1);
    expect(onRow).not.toHaveBeenCalled();
  });
});

describe("Checkbox / RadioGroup / Switch / Segmented——选择类控件", () => {
  it("Checkbox 文案形态经 label 取得可达名，切换回传布尔", () => {
    const onChange = vi.fn();
    const { rerender } = render(<Checkbox label="必填" checked={false} onChange={onChange} />);
    const box = screen.getByRole("checkbox", { name: "必填" }) as HTMLInputElement;
    expect(box.checked).toBe(false);
    fireEvent.click(box);
    expect(onChange).toHaveBeenCalledWith(true);
    rerender(<Checkbox label="必填" checked onChange={onChange} />);
    expect((screen.getByRole("checkbox", { name: "必填" }) as HTMLInputElement).checked).toBe(true);
  });

  it("Checkbox 无文案形态以 aria-label 为名并透传 data-*", () => {
    render(<Checkbox aria-label="选 A" checked onChange={() => undefined} data-kx-pick="a" />);
    expect(screen.getByRole("checkbox", { name: "选 A" })).toHaveAttribute("data-kx-pick", "a");
  });

  it("RadioGroup 以 fieldset 成组，选中回传 value；空值全未选", () => {
    const onChange = vi.fn();
    render(
      <RadioGroup
        ariaLabel="级别"
        name="level"
        value={null}
        onChange={onChange}
        options={[
          { value: "high", label: "高" },
          { value: "low", label: "低" },
        ]}
      />,
    );
    const group = screen.getByRole("group", { name: "级别" });
    expect(group.tagName).toBe("FIELDSET");
    expect(group.querySelectorAll("input:checked")).toHaveLength(0);
    fireEvent.click(screen.getByRole("radio", { name: "低" }));
    expect(onChange).toHaveBeenCalledWith("low");
  });

  it("Switch 透传 data-* 与停用；Segmented 整组停用", () => {
    const onSwitch = vi.fn();
    const onSegment = vi.fn();
    render(
      <>
        <Switch ariaLabel="开关" checked={false} onChange={onSwitch} data-kx-widget="switch" />
        <Segmented
          ariaLabel="模式"
          disabled
          value="a"
          onChange={onSegment}
          options={[
            { value: "a", label: "甲" },
            { value: "b", label: "乙" },
          ]}
        />
      </>,
    );
    const control = screen.getByRole("switch", { name: "开关" });
    expect(control).toHaveAttribute("data-kx-widget", "switch");
    fireEvent.click(control);
    expect(onSwitch).toHaveBeenCalledWith(true);
    for (const radio of screen.getAllByRole("radio")) expect(radio).toBeDisabled();
    fireEvent.click(screen.getByRole("radio", { name: "乙" }));
    expect(onSegment).not.toHaveBeenCalled();
  });
});

describe("Table 族——封装表格单源", () => {
  it("表头/表体角色与 scope；表体行 hover 语义不落表头", () => {
    render(
      <Table ariaLabel="字段清单">
        <THead>
          <Tr>
            <Th>字段</Th>
            <Th align="right">长度</Th>
          </Tr>
        </THead>
        <TBody>
          <Tr>
            <Td mono>issue_title</Td>
            <Td align="right">{64}</Td>
          </Tr>
        </TBody>
      </Table>,
    );
    expect(screen.getByRole("table", { name: "字段清单" })).toBeInTheDocument();
    expect(screen.getByRole("columnheader", { name: "字段" })).toHaveAttribute("scope", "col");
    expect(screen.getAllByRole("cell")).toHaveLength(2);
    const [headRow, bodyRow] = screen.getAllByRole("row");
    expect(headRow).not.toHaveAttribute("tabindex");
    expect(bodyRow).not.toHaveAttribute("tabindex");
  });

  it("可点击表体行：tabIndex=0，行体 Enter 激活；行内按钮按键不冒泡为行激活", () => {
    const onRow = vi.fn();
    const onAction = vi.fn();
    render(
      <Table>
        <TBody>
          <Tr onClick={onRow}>
            <Td>WO-1</Td>
            <Td>
              <button type="button" onClick={onAction}>
                详情
              </button>
            </Td>
          </Tr>
        </TBody>
      </Table>,
    );
    const row = screen.getAllByRole("row")[0] as HTMLElement;
    expect(row).toHaveAttribute("tabindex", "0");
    fireEvent.keyDown(row, { key: "Enter" });
    expect(onRow).toHaveBeenCalledTimes(1);
    fireEvent.keyDown(screen.getByRole("button", { name: "详情" }), { key: "Enter" });
    expect(onRow).toHaveBeenCalledTimes(1);
  });
});

describe("FormField / FormSection——表单结构单源", () => {
  it("FormField：标签 + 必填星 + 提示 + 错误（role=alert），结构钩子可覆写", () => {
    render(
      <FormField
        label="名称"
        required
        data-kx-field="name"
        data-kx-state="editable"
        hint="不超过 64 字"
        error="名称重复"
      >
        <input type="text" aria-label="名称" defaultValue="" />
      </FormField>,
    );
    const field = document.querySelector('[data-kx-field="name"]');
    expect(field).toHaveAttribute("data-kx-state", "editable");
    expect(field?.querySelector('[data-kx-required=""]')).not.toBeNull();
    expect(field?.querySelector("[data-kx-hint]")).toHaveTextContent("不超过 64 字");
    expect(screen.getByRole("alert")).toHaveTextContent("名称重复");
  });

  it("FormSection：节题/列数/警示钩子；跨列单元 data-kx-span", () => {
    render(
      <FormSection title="基础信息" columns={3}>
        <FormSectionItem span={2}>
          <FormField label="标题">x</FormField>
        </FormSectionItem>
      </FormSection>,
    );
    const section = document.querySelector('section[data-kx-section="基础信息"]');
    expect(section).toHaveAttribute("data-columns", "3");
    expect(section).not.toHaveAttribute("data-kx-warning");
    expect(section?.querySelector('[data-kx-span="2"]')).toBeInTheDocument();
    expect(section).toHaveAttribute(
      "style",
      expect.stringContaining("grid-template-columns: repeat(3, minmax(0, 1fr))"),
    );
  });

  it("FormSection 警示节落 data-kx-warning；无标题落空串", () => {
    const { container } = render(<FormSection warning>散字段</FormSection>);
    const section = container.querySelector("section[data-kx-warning]");
    expect(section).toHaveAttribute("data-kx-section", "");
  });
});
