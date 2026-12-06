// 属性轨状态条测试（§2-10 面板三段第三段）：默认收起一行摘要（就绪 · 绑定 n/m · 定稿态）
// + 展开后三卡呈现（语义标记 / 定稿 / 就绪检查）——R14 属性轨 footer 承载。
import { fireEvent, render, screen } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import type { FieldBinding } from "@kortex/form-designer";
import type { FormFieldDef } from "@kortex/form-runtime";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { RailStatusStrip } from "./rail-status-strip";

describe("RailStatusStrip（状态条——默认收起 / 展开三卡）", () => {
  beforeEach(() => {
    initLocale();
  });

  const field = (key: string): FormFieldDef => ({
    key,
    label: key,
    dataType: "string",
    widget: "input",
  });

  const binding = (fieldKey: string): FieldBinding => ({
    fieldKey,
    tableName: "kx_work_order",
    columnName: fieldKey,
  });

  const base = {
    fields: [field("a"), field("b")],
    bindings: [binding("a"), binding("b")],
    schemaReady: true,
    fieldsFinalized: false,
    emptyCount: 0,
    onFinalize: vi.fn(),
  };

  it("默认收起：一行摘要可见（就绪 · 绑定 2/2 · 未定稿），三卡不在 DOM", () => {
    render(<RailStatusStrip {...base} />);
    expect(screen.getByText("就绪 · 绑定 2/2 · 未定稿")).toBeInTheDocument();
    expect(screen.queryByText("就绪检查")).not.toBeInTheDocument();
    expect(screen.queryByText("定稿字段")).not.toBeInTheDocument();
    expect(screen.queryByText("语义标记")).not.toBeInTheDocument();
  });

  it("未就绪 / 有未绑定 / 已定稿：摘要逐位反映", () => {
    render(
      <RailStatusStrip {...base} bindings={[binding("a")]} schemaReady={false} fieldsFinalized />,
    );
    expect(screen.getByText("未就绪 · 绑定 1/2 · 已定稿")).toBeInTheDocument();
  });

  it("展开后三卡可见；再点收起（aria-expanded 随态）", () => {
    render(<RailStatusStrip {...base} />);
    const head = screen.getByRole("button", { name: /状态条/ });
    expect(head.getAttribute("aria-expanded")).toBe("false");
    fireEvent.click(head);
    expect(head.getAttribute("aria-expanded")).toBe("true");
    expect(screen.getByText("就绪检查")).toBeInTheDocument();
    expect(screen.getByText("定稿字段")).toBeInTheDocument();
    expect(screen.getByText("语义标记")).toBeInTheDocument();
    fireEvent.click(head);
    expect(screen.queryByText("就绪检查")).not.toBeInTheDocument();
  });

  it("定稿按钮透传 onFinalize", () => {
    render(<RailStatusStrip {...base} />);
    fireEvent.click(screen.getByRole("button", { name: /状态条/ }));
    fireEvent.click(screen.getByRole("button", { name: "定稿字段" }));
    expect(base.onFinalize).toHaveBeenCalledTimes(1);
  });
});
