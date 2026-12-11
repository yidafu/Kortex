// 设计器数据管线的纯函数回归锚：
// ① 读侧废弃行过滤（漏接线会让删除的字段在保存后复活，再保存撞「已废弃字段键不可复用」）；
// ② 保存失败呈现（40922 冲突与 42201 字段级明细分流，明细不再被吞）。
import { ApiError } from "@kortex/api-client";
import type { FormFieldRow } from "@kortex/form-designer";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, renderHook, waitFor } from "@testing-library/react";
import type { ReactNode } from "react";
import { describe, expect, test } from "vitest";
import { saveFailureOf, toDesignerFields, useFormDesigner } from "./use-form-designer";

/** 平台信封（code 0 = 成功；openapi-fetch 解包 data） */
function envelope<T>(data: T): { body: unknown } {
  return { body: { code: 0, message: "ok", data } };
}

function row(fieldKey: string, overrides: Partial<FormFieldRow> = {}): FormFieldRow {
  return {
    fieldKey,
    parentFieldKey: null,
    label: fieldKey,
    dataType: "string",
    widget: "input",
    required: false,
    readonly: false,
    hidden: false,
    dictKey: null,
    dictLeafOnly: false,
    semanticRole: null,
    sensitiveLevel: null,
    sortNo: 1,
    groupName: null,
    extJson: null,
    ...overrides,
  };
}

describe("toDesignerFields（读侧废弃行过滤）", () => {
  test("废弃字段不进入设计器画布（删除后保存不会复活）", () => {
    const rows = [
      row("title", { sortNo: 1 }),
      row("removed", { sortNo: 2, deprecated: true }),
      row("note", { sortNo: 3 }),
    ];
    expect(toDesignerFields(rows).map((field) => field.key)).toEqual(["title", "note"]);
  });

  test("废弃容器的存活列联动剔除（不孤儿归位到主表尾）", () => {
    const rows = [
      row("title", { sortNo: 1 }),
      row("items", { dataType: "subtable", sortNo: 2, deprecated: true }),
      row("qty", { parentFieldKey: "items", dataType: "integer", sortNo: 1 }),
      row("note", { sortNo: 3 }),
    ];
    expect(toDesignerFields(rows).map((field) => field.key)).toEqual(["title", "note"]);
  });

  test("存活字段按 sortNo 保序进入字段树", () => {
    const rows = [row("b", { sortNo: 2 }), row("a", { sortNo: 1 })];
    expect(toDesignerFields(rows).map((field) => field.key)).toEqual(["a", "b"]);
  });

  test("hook 接线：GET /fields 的废弃行不进入 schema（删除后保存不会复活）", async () => {
    const stub = stubFetch();
    try {
      // 具体路径先登记（stubFetch 取首个命中——base `/forms/f1` 不能吞掉子路径）
      stub.on("GET", /\/api\/forms\/f1\/fields$/, () =>
        envelope([row("title", { sortNo: 1 }), row("removed", { sortNo: 2, deprecated: true })]),
      );
      stub.on("GET", /\/api\/forms\/f1\/bindings$/, () => envelope([]));
      stub.on("GET", /\/api\/forms\/f1\/layout$/, () => envelope({ blocks: [] }));
      stub.on("GET", /\/api\/forms\/f1$/, () =>
        envelope({ formKey: "f1", name: "表单", status: "DRAFT", currentVersion: 0 }),
      );

      const queryClient = new QueryClient({
        defaultOptions: { queries: { retry: false } },
      });
      const wrapper = ({ children }: { children: ReactNode }) => (
        <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
      );
      const { result } = renderHook(() => useFormDesigner("f1"), { wrapper });
      await waitFor(() => {
        expect(result.current.schema?.fields.map((field) => field.key)).toEqual(["title"]);
      });
    } finally {
      stub.restore();
    }
  });

  test("保存 = 单次 PUT /draft：fields 整批 + 合并后的 layout（保留其它段）", async () => {
    const stub = stubFetch();
    try {
      stub.on("GET", /\/api\/forms\/f1\/fields$/, () => envelope([row("title")]));
      stub.on("GET", /\/api\/forms\/f1\/bindings$/, () => envelope([]));
      stub.on("GET", /\/api\/forms\/f1\/layout$/, () => envelope({ columns: 2, blocks: [] }));
      stub.on("GET", /\/api\/forms\/f1$/, () =>
        envelope({ formKey: "f1", name: "表单", status: "DRAFT", currentVersion: 0 }),
      );
      stub.on("PUT", /\/api\/forms\/f1\/draft$/, () => envelope(null));

      const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
      const wrapper = ({ children }: { children: ReactNode }) => (
        <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
      );
      const { result } = renderHook(() => useFormDesigner("f1"), { wrapper });
      await waitFor(() => {
        // 空字段初值也会先落 schema——必须等到服务端字段到达再改，避免把空树写回去
        expect(result.current.schema?.fields.map((field) => field.key)).toEqual(["title"]);
      });
      act(() => {
        result.current.change({
          fields: result.current.schema?.fields ?? [],
          blocks: [{ blockKey: "b1", title: "基本信息" }],
        });
      });
      act(() => {
        result.current.save();
      });
      await waitFor(() => {
        expect(stub.calls.some((call) => call.method === "PUT")).toBe(true);
      });
      const puts = stub.calls.filter((call) => call.method === "PUT");
      expect(puts).toHaveLength(1); // 三写收敛为单次调用
      expect(puts[0]?.url).toContain("/api/forms/f1/draft");
      expect(puts[0]?.body).toMatchObject({
        fields: [{ fieldKey: "title" }],
        layout: { columns: 2, blocks: [{ blockKey: "b1", title: "基本信息" }] },
        bindings: [],
      });
    } finally {
      stub.restore();
    }
  });

  test("删字段后保存裁剪悬空绑定，声明行始终保留", async () => {
    const stub = stubFetch();
    try {
      stub.on("GET", /\/api\/forms\/f1\/fields$/, () => envelope([row("title")]));
      stub.on("GET", /\/api\/forms\/f1\/bindings$/, () =>
        envelope([
          { fieldKey: "", tableName: "wo_main", columnName: "" },
          { fieldKey: "removed", tableName: "wo_main", columnName: "old_col" },
          { fieldKey: "title", tableName: "wo_main", columnName: "title" },
        ]),
      );
      stub.on("GET", /\/api\/forms\/f1\/layout$/, () => envelope({ blocks: [] }));
      stub.on("GET", /\/api\/forms\/f1$/, () =>
        envelope({ formKey: "f1", name: "表单", status: "DRAFT", currentVersion: 0 }),
      );
      stub.on("PUT", /\/api\/forms\/f1\/draft$/, () => envelope(null));

      const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
      const wrapper = ({ children }: { children: ReactNode }) => (
        <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
      );
      const { result } = renderHook(() => useFormDesigner("f1"), { wrapper });
      await waitFor(() => {
        // 读侧即裁剪：字段树里已无 removed，悬空绑定不进草稿
        expect(result.current.bindingsDraft.map((binding) => binding.fieldKey)).toEqual([
          "",
          "title",
        ]);
      });
      act(() => {
        result.current.change({
          fields: result.current.schema?.fields ?? [],
          blocks: [],
        });
      });
      act(() => {
        result.current.save();
      });
      await waitFor(() => {
        expect(stub.calls.some((call) => call.method === "PUT")).toBe(true);
      });
      const put = stub.calls.find((call) => call.method === "PUT");
      expect(put?.body).toMatchObject({
        bindings: [
          { fieldKey: "", tableName: "wo_main", columnName: "" },
          { fieldKey: "title", tableName: "wo_main", columnName: "title" },
        ],
      });
    } finally {
      stub.restore();
    }
  });
  test("layout 装载块列数与字段跨列，保存回写 blocks.columns + fieldSpans", async () => {
    const stub = stubFetch();
    try {
      stub.on("GET", /\/api\/forms\/f1\/fields$/, () => envelope([row("title")]));
      stub.on("GET", /\/api\/forms\/f1\/bindings$/, () => envelope([]));
      stub.on("GET", /\/api\/forms\/f1\/layout$/, () =>
        envelope({
          blocks: [{ blockKey: "b1", title: "基本信息", sortNo: 1, columns: 2 }],
          fieldSpans: { title: 2 },
        }),
      );
      stub.on("GET", /\/api\/forms\/f1$/, () =>
        envelope({ formKey: "f1", name: "表单", status: "DRAFT", currentVersion: 0 }),
      );
      stub.on("PUT", /\/api\/forms\/f1\/draft$/, () => envelope(null));

      const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
      const wrapper = ({ children }: { children: ReactNode }) => (
        <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
      );
      const { result } = renderHook(() => useFormDesigner("f1"), { wrapper });
      await waitFor(() => {
        expect(result.current.schema?.blocks?.[0]?.columns).toBe(2);
        expect(result.current.schema?.fields[0]?.span).toBe(2);
      });
      act(() => {
        const block = result.current.schema?.blocks?.[0];
        result.current.change({
          fields: (result.current.schema?.fields ?? []).map((field) => ({
            ...field,
            span: undefined,
          })),
          blocks: block !== undefined ? [{ ...block, columns: 3 }] : [],
        });
      });
      act(() => {
        result.current.save();
      });
      await waitFor(() => {
        expect(stub.calls.some((call) => call.method === "PUT")).toBe(true);
      });
      const put = stub.calls.find((call) => call.method === "PUT");
      expect(put?.body).toMatchObject({
        layout: {
          blocks: [{ blockKey: "b1", title: "基本信息", sortNo: 1, columns: 3 }],
          fieldSpans: {},
        },
      });
    } finally {
      stub.restore();
    }
  });
});

describe("saveFailureOf（保存失败呈现）", () => {
  test("40922 呈现为冲突文案且不携带字段明细（不自动合并）", () => {
    const error = new ApiError(409, 40922, "表单已被并发修改");
    expect(saveFailureOf(error)).toEqual({
      message: "保存冲突：表单已被他人修改，请刷新后重试（不自动合并）",
      issues: [],
    });
  });

  test("42201 保留错误码与逐字段明细（供横幅点击定位）", () => {
    const error = new ApiError(422, 42201, "字段校验未通过", "error.validation", [
      { field: "title", message: "标识重复" },
      { field: "items", message: "子表无列" },
    ]);
    expect(saveFailureOf(error)).toEqual({
      message: "保存失败（42201）：字段校验未通过",
      issues: [
        { field: "title", message: "标识重复" },
        { field: "items", message: "子表无列" },
      ],
    });
  });

  test("非 ApiError 回落原始 message", () => {
    expect(saveFailureOf(new Error("network"))).toEqual({
      message: "保存失败：network",
      issues: [],
    });
  });
});
