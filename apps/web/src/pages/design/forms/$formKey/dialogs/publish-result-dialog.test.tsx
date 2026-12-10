// 发布结果弹框：checkId 不再裸数字（补人话名称）+ 字段级 issue 可点击定位。
import { initLocale } from "@kortex/i18n";
import { fireEvent, render, screen } from "@testing-library/react";
import { beforeAll, describe, expect, test, vi } from "vitest";
import { PublishResultDialog } from "./publish-result-dialog";

const RESULT = {
  published: false,
  issues: [
    { checkId: "13", level: "ERROR", fieldKey: "title", message: "字段未归属内容块" },
    { checkId: "12", level: "WARN", fieldKey: null, message: "表结构待复核" },
  ],
};

describe("PublishResultDialog", () => {
  beforeAll(async () => {
    await initLocale();
  });

  test("按 checkId 分组并展示检查名称（不是裸数字）", () => {
    render(<PublishResultDialog result={RESULT} onClose={vi.fn()} />);
    expect(screen.getByText(/检查 13 · 内容块归属/)).toBeTruthy();
    expect(screen.getByText(/检查 12 · 字段全绑定/)).toBeTruthy();
    expect(screen.getByText("字段未归属内容块")).toBeTruthy();
  });

  test("字段键按钮触发定位回调（弹框关闭由宿主决定）", () => {
    const onLocateField = vi.fn();
    render(<PublishResultDialog result={RESULT} onClose={vi.fn()} onLocateField={onLocateField} />);
    fireEvent.click(screen.getByRole("button", { name: "title" }));
    expect(onLocateField).toHaveBeenCalledWith("title");
  });

  test("未供给定位回调时字段键只读展示", () => {
    render(<PublishResultDialog result={RESULT} onClose={vi.fn()} />);
    expect(screen.queryByRole("button", { name: "title" })).toBeNull();
    expect(screen.getByText("title")).toBeTruthy();
  });
});
