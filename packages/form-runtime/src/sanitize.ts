/**
 * 富文本内容消毒（FE §10：富文本字段内容渲染统一经白名单消毒——DOMPurify），
 * 其余内容 React 转义默认安全。
 */

import DOMPurify from "dompurify";

// reverse tabnabbing 加固（audit2-b P3）：白名单放行 target 后统一补 rel（DOMPurify
// 官方钩子位：afterSanitizeAttributes 在属性白名单过滤之后执行，钩内写入不再复检）。
// 模块级注册一次。
DOMPurify.addHook("afterSanitizeAttributes", (node) => {
  if (node instanceof Element && node.tagName === "A" && node.getAttribute("target") === "_blank") {
    node.setAttribute("rel", "noopener noreferrer");
  }
});

/** 白名单消毒：仅保留安全标签与样式属性，脚本/事件属性一律剥除 */
export function sanitizeRichText(html: string): string {
  return DOMPurify.sanitize(html, {
    ALLOWED_TAGS: [
      "a",
      "b",
      "blockquote",
      "br",
      "code",
      "col",
      "colgroup",
      "div",
      "em",
      "h1",
      "h2",
      "h3",
      "h4",
      "h5",
      "h6",
      "hr",
      "i",
      "img",
      "li",
      "ol",
      "p",
      "pre",
      "s",
      "span",
      "strong",
      "sub",
      "sup",
      "table",
      "tbody",
      "td",
      "tfoot",
      "th",
      "thead",
      "tr",
      "u",
      "ul",
    ],
    ALLOWED_ATTR: [
      "alt",
      "class",
      "colspan",
      "height",
      "href",
      "rowspan",
      "src",
      "style",
      "target",
      "width",
    ],
    ALLOW_DATA_ATTR: false,
  });
}
