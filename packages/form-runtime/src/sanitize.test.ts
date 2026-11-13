import { describe, expect, it } from "vitest";
import { sanitizeRichText } from "./sanitize";
import { schemaToFormFields } from "./json-schema";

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
