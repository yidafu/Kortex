// 启停失败文案单测：40927 状态机变化提示刷新，40425 不存在，其余保留服务端码与 message。
import { ApiError } from "@kortex/api-client";
import { describe, expect, test } from "vitest";
import { actionFailureText } from "./status-actions";

describe("actionFailureText（启停/发布/定稿失败呈现）", () => {
  test("40927 提示状态已变化并刷新（不重试）", () => {
    expect(actionFailureText(new ApiError(409, 40927, "状态机前置不符"), "停用")).toBe(
      "停用失败：表单状态已变化（无草稿变更或当前状态不允许），请刷新后重试",
    );
  });

  test("40425 提示表单不存在", () => {
    expect(actionFailureText(new ApiError(404, 40425, "表单不存在"), "启用")).toBe(
      "启用失败：表单不存在",
    );
  });

  test("其它 ApiError 保留错误码与 message；非 ApiError 回落原始 message", () => {
    expect(actionFailureText(new ApiError(500, 50001, "内部错误"), "发布")).toBe(
      "发布失败（50001）：内部错误",
    );
    expect(actionFailureText(new Error("network"), "定稿")).toBe("定稿失败：network");
    expect(actionFailureText("boom", "启用")).toBe("启用失败：boom");
  });
});
