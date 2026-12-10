// 设计器元条门禁测试：三态按钮可用性 + 停用/启用入口 + 只读态工单类型下拉。
import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, test, vi } from "vitest";
import { DesignerMetaBar, type DesignerMetaBarProps } from "./designer-meta-bar";

function renderBar(overrides: Partial<DesignerMetaBarProps> = {}): void {
  const props: DesignerMetaBarProps = {
    name: "设备异动",
    formKey: "device-change",
    status: "DRAFT",
    currentVersion: 0,
    bizPrefix: null,
    dirty: false,
    saving: false,
    schemaReady: true,
    fieldsFinalized: false,
    onSave: vi.fn(),
    onPreview: vi.fn(),
    onSchemaIo: vi.fn(),
    onVersions: vi.fn(),
    onSaveAs: vi.fn(),
    onPublish: vi.fn(),
    onFinalize: vi.fn(),
    ...overrides,
  };
  render(<DesignerMetaBar {...props} />);
}

function button(name: string): HTMLButtonElement {
  return screen.getByRole("button", { name }) as HTMLButtonElement;
}

describe("DesignerMetaBar（状态门禁）", () => {
  test("DRAFT：保存/定稿/发布可用，且无停用/启用入口", () => {
    renderBar();
    expect(button("保存").disabled).toBe(false);
    expect(button("定稿").disabled).toBe(false);
    expect(button("发布").disabled).toBe(false);
    expect(screen.queryByRole("button", { name: "停用" })).toBeNull();
    expect(screen.queryByRole("button", { name: "启用" })).toBeNull();
  });

  test("PUBLISHED：呈现停用入口；已定稿时定稿按钮置灰", () => {
    const onDisable = vi.fn();
    renderBar({ status: "PUBLISHED", currentVersion: 3, fieldsFinalized: true, onDisable });
    expect(button("定稿").disabled).toBe(true);
    expect(button("发布").disabled).toBe(false);
    fireEvent.click(button("停用"));
    expect(onDisable).toHaveBeenCalledTimes(1);
  });

  test("DISABLED：写动作全禁，仅启用可点；工单类型下拉禁用", () => {
    const onEnable = vi.fn();
    renderBar({
      status: "DISABLED",
      currentVersion: 3,
      onEnable,
      woTypeCode: null,
      woTypeOptions: [{ value: "A0100", label: "告警（A0100）" }],
      onWoTypeChange: vi.fn(),
    });
    expect(button("保存").disabled).toBe(true);
    expect(button("定稿").disabled).toBe(true);
    expect(button("发布").disabled).toBe(true);
    expect(button("预览").disabled).toBe(false);
    expect((screen.getByLabelText("绑定工单类型") as HTMLSelectElement).disabled).toBe(true);
    fireEvent.click(button("启用"));
    expect(onEnable).toHaveBeenCalledTimes(1);
  });
});
