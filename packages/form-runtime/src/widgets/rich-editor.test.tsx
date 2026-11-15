import { render } from "@testing-library/react";
import { describe, expect, it } from "vitest";
import type { WidgetRenderContext } from "../contract/widget-contract";
import { fieldOf } from "../fixtures";
import { RichEditorWidget } from "./rich-editor";

function ctxOf(value: unknown, readOnly = true): WidgetRenderContext {
  return {
    field: fieldOf({ key: "f", label: "富文本" }),
    value,
    disabled: false,
    readOnly,
    onChange: () => undefined,
    onBlur: () => undefined,
  };
}

/**
 * RichEditorWidget 只读分支是全包唯一的 dangerouslySetInnerHTML 落点。
 * 原 widgets-matrix.test.tsx 只用良性 "<p>rich</p>" 冒烟且仅断言 innerHTML 非空，
 * 恶意载荷能否穿过消毒层进入 DOM 从未被验证——此处补真实的攻击面回归。
 */
describe("RichEditorWidget 只读直显（XSS 防线集成）", () => {
  it("script / 事件属性 / javascript: 协议 / svg / iframe / data-* 全部不进入 innerHTML", () => {
    const payload = [
      '<p onclick="evil()">正文</p>',
      "<ScRiPt>alert(1)</ScRiPt>",
      '<svg onload="evil()"><g></g></svg>',
      '<iframe src="https://evil.example"></iframe>',
      '<a href="javascript:alert(1)">点我</a>',
      '<img src="x" data-evil="1" onerror="evil()">',
    ].join("");

    const { container } = render(<RichEditorWidget {...ctxOf(payload)} />);
    const html = container.innerHTML;

    expect(html).not.toMatch(/<script/i);
    expect(html).not.toMatch(/on(click|error|load)\s*=/i);
    expect(html).not.toMatch(/javascript:/i);
    expect(html).not.toMatch(/<svg/i);
    expect(html).not.toMatch(/<iframe/i);
    expect(html).not.toMatch(/data-evil/i);
    expect(container.textContent).toContain("正文");
  });

  it("合法富文本标签与样式保留", () => {
    const { container } = render(
      <RichEditorWidget {...ctxOf('<p style="color: red"><strong>加粗</strong></p>')} />,
    );
    expect(container.querySelector("p strong")?.textContent).toBe("加粗");
  });

  it("可编辑态走 textarea，源文本原样保留（消毒只发生在渲染端）", () => {
    const raw = "<script>alert(1)</script>";
    const { container } = render(<RichEditorWidget {...ctxOf(raw, false)} />);
    expect(container.querySelector("textarea")?.value).toBe(raw);
  });
});
