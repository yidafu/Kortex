import { describe, expect, it } from "vitest";
import { sanitizeRichText } from "./sanitize";
import { schemaToFormFields } from "./json-schema";
import { valueToText } from "./widgets/shared";

describe("sanitizeRichText（白名单消毒）", () => {
  it("脚本与事件属性剥除", () => {
    const html =
      '<p onclick="evil()">x</p><script>alert(1)</script><img src="a.png" onerror="evil()">';
    const clean = sanitizeRichText(html);
    expect(clean).not.toContain("script");
    expect(clean).not.toContain("onclick");
    expect(clean).not.toContain("onerror");
    expect(clean).toContain("<p>x</p>");
  });

  it("白名单标签保留；target=_blank 统一补 rel（reverse tabnabbing 加固）", () => {
    const clean = sanitizeRichText('<a href="https://x.example" target="_blank">link</a>');
    expect(clean).toContain('target="_blank"');
    expect(clean).toContain('rel="noopener noreferrer"');
  });

  it("协议级拦截：javascript: / data: href 与大小写混写 script 全剥", () => {
    const clean = sanitizeRichText(
      '<a href="javascript:alert(1)">x</a><a href="data:text/html,<script>1</script>">y</a>' +
        "<ScRiPt>alert(2)</ScRiPt>",
    );
    expect(clean).not.toMatch(/javascript:/i);
    expect(clean).not.toMatch(/data:text\/html/i);
    expect(clean).not.toMatch(/<script/i);
    expect(clean).not.toContain("alert(");
  });

  it("白名单外标签与 data-* 属性剥除（ALLOW_DATA_ATTR=false）", () => {
    const clean = sanitizeRichText(
      '<svg onload="evil()"><g></g></svg><iframe src="https://evil.example"></iframe>' +
        '<p data-evil="1" class="ok">正文</p>',
    );
    expect(clean).not.toMatch(/<svg|<iframe|onload/i);
    expect(clean).not.toContain("data-evil");
    expect(clean).toContain('class="ok"');
    expect(clean).toContain("正文");
  });

  // 2026-11-15 审查批次 3：rich-editor 是仓库唯一 dangerouslySetInnerHTML 落点，
  // 补 mXSS（解析-序列化再解析变异）/ 协议混淆 / 非字符串输入三类负例矩阵。
  it("mXSS 变异载荷——嵌套与断裂标签重解析后仍不产生可执行内容", () => {
    const payloads = [
      '<svg><p><style><g title="</style><img src=x onerror=evil()>">',
      '<noscript><p title="</noscript><img src=x onerror=evil()>">',
      '<math><mtext><table><mglyph><style><!--</style><img src=x onerror=evil()>">',
      '<form><math><mtext></form><form><mglyph><style></math><img src=x onerror=evil()>">',
      "<p><!--><img src=x onerror=evil()>--></p>",
      "<listing><img src=1 onerror=evil()>&lt;/listing&gt;",
    ];
    for (const html of payloads) {
      const clean = sanitizeRichText(html);
      expect(clean, html).not.toMatch(/onerror|onload|<script|javascript:/i);
    }
  });

  it("协议混淆——控制字符/实体/大小写/空白/vbscript/base64 data 全剥", () => {
    const payloads = [
      '<a href="jav\u0009ascript:alert(1)">x</a>',
      '<a href="java&#x09;script:alert(1)">x</a>',
      '<a href="&#106;avascript:alert(1)">x</a>',
      '<a href="  JavaScript:alert(1)">x</a>',
      '<a href="vbscript:msgbox(1)">x</a>',
      '<a href="data:text/html;base64,PHNjcmlwdD5hbGVydCgxKTwvc2NyaXB0Pg==">x</a>',
      '<img src="java\nscript:alert(1)">',
    ];
    for (const html of payloads) {
      const clean = sanitizeRichText(html);
      expect(clean, html).not.toMatch(/javascript:|vbscript:|data:text\/html/i);
      expect(clean, html).not.toMatch(/onerror|onload/i);
    }
  });

  it("非字符串输入——valueToText 归一化后不产生可执行 HTML", () => {
    // 富文本 widget 的实际入参是 unknown；对象/数组经 String() 可把恶意 HTML 带进消毒入口。
    const inputs: unknown[] = [
      null,
      undefined,
      0,
      false,
      { toString: () => "<img src=x onerror=evil()>" },
      ["<svg onload=evil()>", "<script>alert(1)</script>"],
      { toString: () => '<a href="javascript:alert(1)">x</a>' },
    ];
    for (const value of inputs) {
      const clean = sanitizeRichText(valueToText(value));
      expect(clean, String(value)).not.toMatch(/onerror|onload|<script|<svg|javascript:/i);
    }
  });
});

describe("schemaToFormFields（config_schema → 字段定义，JSON Schema 子集）", () => {
  it("properties 保序映射 + required 数组", () => {
    const fields = schemaToFormFields({
      type: "object",
      properties: {
        rows: { type: "integer", title: "行数", minimum: 2, maximum: 30 },
        name: { type: "string", title: "名称", minLength: 1 },
        flag: { type: "boolean", title: "开关", default: true },
        day: { type: "string", format: "date" },
        at: { type: "string", format: "date-time" },
        tags: { type: "array", items: { type: "string" } },
      },
      required: ["rows"],
    });
    expect(fields.map((field) => field.key)).toEqual(["rows", "name", "flag", "day", "at", "tags"]);
    expect(fields[0]?.required).toBe(true);
    expect(fields[0]?.dataType).toBe("integer");
    expect(fields[0]?.fieldConfig?.min).toBe(2);
    expect(fields[2]?.dataType).toBe("boolean");
    expect(fields[3]?.dataType).toBe("date");
    expect(fields[5]?.dataType).toBe("enum_multi");
    // 无 title 回落键名
    expect(fields[1]?.label).toBe("名称");
    expect(fields[0]).toBeDefined();
  });

  it("枚举映射静态选项；嵌套 object 跳过；非法 schema 返回空集", () => {
    const fields = schemaToFormFields({
      properties: {
        level: { type: "string", enum: ["high", "low"] },
        nested: { type: "object", properties: { x: { type: "string" } } },
      },
    });
    expect(fields).toHaveLength(1);
    expect(fields[0]?.fieldConfig?.options).toEqual([
      { value: "high", label: "high" },
      { value: "low", label: "low" },
    ]);
    expect(schemaToFormFields(null)).toEqual([]);
    expect(schemaToFormFields({})).toEqual([]);
  });

  it("widget 缺省按注入默认映射（form-meta 真相）；未注入回落 input", () => {
    const fields = schemaToFormFields(
      { properties: { day: { type: "string", format: "date" } } },
      { defaultWidgets: { date: "date-picker" } },
    );
    expect(fields[0]?.widget).toBe("date-picker");
    const fallback = schemaToFormFields({
      properties: { day: { type: "string", format: "date" } },
    });
    expect(fallback[0]?.widget).toBe("input");
  });
});
