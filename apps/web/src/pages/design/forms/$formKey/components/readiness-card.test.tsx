import { render, screen } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import type { FieldBinding } from "@kortex/form-designer";
import type { FormFieldDef } from "@kortex/form-runtime";
import { beforeEach, describe, expect, it } from "vitest";
import { ReadinessCard } from "./readiness-card";

/** 发布编排的就绪投影（此前整个 design/forms 页面族零测试）。 */
describe("ReadinessCard（发布前就绪检查）", () => {
  beforeEach(() => {
    initLocale();
  });

  const field = (key: string, dictKey?: string): FormFieldDef => ({
    key,
    label: key,
    dataType: "string",
    widget: "input",
    ...(dictKey === undefined ? {} : { dictKey }),
  });

  const binding = (fieldKey: string): FieldBinding => ({
    fieldKey,
    tableName: "kx_work_order",
    columnName: fieldKey,
  });

  it("全部叶子字段已绑定且表结构就绪 → 完备 + 就绪", () => {
    render(
      <ReadinessCard
        fields={[field("a"), field("b")]}
        bindings={[binding("a"), binding("b")]}
        schemaReady
      />,
    );
    expect(screen.getByText("完备")).toBeInTheDocument();
    expect(screen.getByText("就绪")).toBeInTheDocument();
    expect(screen.queryByText("字典引用")).not.toBeInTheDocument();
  });

  it("未绑定字段数按叶子字段实数呈现（subtable 容器不计入）", () => {
    const fields: FormFieldDef[] = [
      field("a"),
      field("b"),
      { ...field("rows"), dataType: "subtable", children: [field("qty")] },
    ];
    render(<ReadinessCard fields={fields} bindings={[binding("a")]} schemaReady />);
    // 叶子 = a / b / qty = 3，已绑 a → 未绑定 2
    expect(screen.getByText("未绑定 2")).toBeInTheDocument();
  });

  it("表结构未就绪时明确提示先建表过审", () => {
    render(<ReadinessCard fields={[field("a")]} bindings={[binding("a")]} schemaReady={false} />);
    expect(screen.getByText("未就绪（先建表过审）")).toBeInTheDocument();
  });

  it("字典引用按字段 dictKey 去重呈现", () => {
    render(
      <ReadinessCard
        fields={[field("a", "fault-category"), field("b", "fault-category"), field("c")]}
        bindings={[binding("a"), binding("b"), binding("c")]}
        schemaReady
      />,
    );
    expect(screen.getByText("字典引用")).toBeInTheDocument();
    expect(screen.getAllByText("fault-category")).toHaveLength(1);
  });
});
