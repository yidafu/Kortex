// 分派器 configSchema 共享表单测试（分派域 §4.2 词表渲染——分派规则编辑器 / 流程表单步⑥ 双消费方）。
// 覆盖：键集多选（逗号 Input + chips 删键）/ 枚举 / 数字 / 开关 / 多行脚本 / null schema 免配置提示 /
// 定义外存量键只读可见 + 逐键删除 + x-alias 标注 / 取数档 40435 档 / 区域列表选项源懒拉取。
// 受控组件口径：StatefulHost 回灌 onChange——chips / 下拉 / 开关的后续交互读到最新 config。
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen } from "@testing-library/react";
import { useState } from "react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import {
  ConfigSchemaFields,
  ConfigSchemaForm,
  aliasMapOf,
  extraKeysOf,
  hasRegionListKey,
  withConfigKey,
} from "./config-schema-form";
import type { DetailData } from "../dispatchers/model";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const baseDetail = (configSchema: unknown, mappableKeys: string[] = []): DetailData =>
  ({
    typeKey: "org",
    title: "组织子树圈人",
    family: "GENERATING",
    enabled: true,
    supportedRoles: ["HANDLER"],
    supportedOps: ["REPLACE", "UNION"],
    inputVars: [],
    configSchema,
    mappableKeys,
    referencedRules: [],
    recentDecisions7d: 0,
  }) as DetailData;

/** 键集/枚举/数字/开关/脚本五形态对照 schema */
const keySetSchema = {
  type: "object",
  title: "组织",
  properties: {
    orgKeys: { type: "array", title: "组织键集", items: { type: "string" }, "x-keyCatalog": "ORG" },
    leader: {
      type: "array",
      title: "主键",
      items: { type: "string" },
      "x-keyCatalog": "PERSON",
      "x-single": true,
      "x-alias": "target_username",
    },
    mode: { type: "string", title: "模式", "x-mode": true, enum: ["LEAST", "RANDOM"] },
    limit: { type: "integer", title: "上限" },
    exempt: { type: "boolean", title: "豁免" },
    expr: { type: "string", title: "脚本", "x-script": true },
  },
};

let stub: ReturnType<typeof stubFetch>;

/** 受控宿主：onChange 回灌 config（chips / 下拉 / 开关的后续交互读到最新态） */
function StatefulFields({
  data,
  initial,
  regionLists,
}: {
  data: DetailData;
  initial: Record<string, unknown>;
  regionLists?: { listKey: string; name: string; status: string }[];
}) {
  const [config, setConfig] = useState(initial);
  return (
    <ConfigSchemaFields
      typeKey="org"
      data={data}
      config={config}
      onChange={(next) => setConfig(next)}
      regionLists={(regionLists ?? []) as never}
      labelPrefix="org"
    />
  );
}

describe("ConfigSchemaFields（纯渲染档）", () => {
  it("键集多选：逗号 Input 结构化上提 + chips 删键 + 删空 = 删键", async () => {
    await initLocale();
    render(<StatefulFields data={baseDetail(keySetSchema)} initial={{ orgKeys: ["kx-ops"] }} />);
    const input = screen.getByRole("textbox", { name: "org.orgKeys" }) as HTMLInputElement;
    expect(input.value).toBe("kx-ops");
    fireEvent.change(input, { target: { value: "kx-ops, kx-biz， kx-net" } });
    expect((input as HTMLInputElement).value).toBe("kx-ops, kx-biz, kx-net");
    // chips 删键（aria-label = 前缀.键 值）
    fireEvent.click(screen.getByRole("button", { name: "org.orgKeys kx-biz" }));
    expect((screen.getByRole("textbox", { name: "org.orgKeys" }) as HTMLInputElement).value).toBe(
      "kx-ops, kx-net",
    );
    // 全部删空 = 删键（双通道「留空」语义——回写不含 orgKeys）
    fireEvent.click(screen.getByRole("button", { name: "org.orgKeys kx-ops" }));
    fireEvent.click(screen.getByRole("button", { name: "org.orgKeys kx-net" }));
    expect(screen.queryByRole("textbox", { name: "org.orgKeys" })).toBeTruthy();
    expect((screen.getByRole("textbox", { name: "org.orgKeys" }) as HTMLInputElement).value).toBe(
      "",
    );
  });

  it("单选形（x-single）：多 token 只收首个", async () => {
    await initLocale();
    render(<StatefulFields data={baseDetail(keySetSchema)} initial={{}} />);
    fireEvent.change(screen.getByRole("textbox", { name: "org.leader" }), {
      target: { value: "bob, alice" },
    });
    expect((screen.getByRole("textbox", { name: "org.leader" }) as HTMLInputElement).value).toBe(
      "bob",
    );
  });

  it("枚举 / 数字 / 开关 / 脚本四形态", async () => {
    await initLocale();
    render(<StatefulFields data={baseDetail(keySetSchema)} initial={{}} />);
    fireEvent.change(screen.getByRole("combobox", { name: "org.mode" }), {
      target: { value: "RANDOM" },
    });
    expect((screen.getByRole("combobox", { name: "org.mode" }) as HTMLSelectElement).value).toBe(
      "RANDOM",
    );
    fireEvent.change(screen.getByRole("spinbutton", { name: "org.limit" }), {
      target: { value: "12" },
    });
    expect((screen.getByRole("spinbutton", { name: "org.limit" }) as HTMLInputElement).value).toBe(
      "12",
    );
    // 开关 = Radix switch（button 形态）
    fireEvent.click(screen.getByRole("switch", { name: "org.exempt" }));
    expect(
      (screen.getByRole("switch", { name: "org.exempt" }) as HTMLButtonElement).getAttribute(
        "data-state",
      ),
    ).toBe("checked");
    fireEvent.change(screen.getByRole("textbox", { name: "org.expr" }), {
      target: { value: "ctx.org" },
    });
    expect((screen.getByRole("textbox", { name: "org.expr" }) as HTMLInputElement).value).toBe(
      "ctx.org",
    );
  });

  it("null schema 免配置提示（configNone）", async () => {
    await initLocale();
    render(<StatefulFields data={baseDetail({ type: "null", title: "在职收窄" })} initial={{}} />);
    expect(screen.getByText("该分派器无静态配置键（免配置类）")).toBeTruthy();
  });

  it("定义外存量键：只读可见 + 可删除（回写不含该键、定义内键原样保留）", async () => {
    await initLocale();
    render(
      <StatefulFields
        data={baseDetail(keySetSchema)}
        initial={{ orgKeys: ["kx-ops"], legacy_json: "x" }}
      />,
    );
    expect(screen.getByText("定义外的键")).toBeTruthy();
    expect(screen.getByText(/legacy_json/)).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "删除键 legacy_json" }));
    expect(screen.queryByText("定义外的键")).toBeNull();
    expect((screen.getByRole("textbox", { name: "org.orgKeys" }) as HTMLInputElement).value).toBe(
      "kx-ops",
    );
  });

  it("x-alias 别名键标注所指主键（D34 target_username → usernames）", async () => {
    await initLocale();
    const schema = {
      type: "object",
      title: "指定人员",
      properties: {
        usernames: {
          type: "array",
          title: "指定人员",
          items: { type: "string" },
          "x-keyCatalog": "PERSON",
          "x-alias": "target_username",
        },
      },
    };
    render(<StatefulFields data={baseDetail(schema)} initial={{ target_username: "bob" }} />);
    expect(screen.getByText(/→ usernames 的兼容别名/)).toBeTruthy();
  });

  it("纯函数：withConfigKey 删键保形 / extraKeysOf 含 null schema 全量 / aliasMapOf / hasRegionListKey", () => {
    expect(withConfigKey({ a: 1, b: 2 }, "a", undefined)).toEqual({ b: 2 });
    expect(withConfigKey({ a: 1 }, "c", 3)).toEqual({ a: 1, c: 3 });
    const schema = { properties: { a: { type: "string" } } };
    expect(extraKeysOf({ a: 1, ghost: 2 }, schema)).toEqual(["ghost"]);
    expect(extraKeysOf({ a: 1, ghost: 2 }, { type: "null" })).toEqual(["a", "ghost"]);
    const aliases = aliasMapOf({
      usernames: { "x-alias": "target_username" },
      orgKeys: {},
    } as never);
    expect(aliases.get("target_username")).toBe("usernames");
    expect(
      hasRegionListKey({ properties: { geoListKeys: { "x-listKeyCatalog": "REGION_LIST" } } }),
    ).toBe(true);
    expect(hasRegionListKey({ properties: { orgKeys: { "x-keyCatalog": "ORG" } } })).toBe(false);
    expect(hasRegionListKey(undefined)).toBe(false);
  });

  it("区域列表多选：建议下拉只列传入项 + 选中即入键集", async () => {
    await initLocale();
    const schema = {
      type: "object",
      title: "区域",
      properties: {
        geoListKeys: {
          type: "array",
          title: "区域列表限定",
          items: { type: "string" },
          "x-listKeyCatalog": "REGION_LIST",
        },
      },
    };
    render(
      <StatefulFields
        data={baseDetail(schema)}
        initial={{}}
        regionLists={[
          { listKey: "sz-core", name: "深圳核心", status: "ENABLED" },
          { listKey: "legacy", name: "停用列表", status: "DISABLED" },
        ]}
      />,
    );
    fireEvent.change(screen.getByRole("combobox", { name: "org.geoListKeys suggestions" }), {
      target: { value: "sz-core" },
    });
    expect(
      (screen.getByRole("textbox", { name: "org.geoListKeys" }) as HTMLInputElement).value,
    ).toBe("sz-core");
    // 建议下拉渲染传入的两项（ENABLED 过滤由宿主承担——Fields 直收 regionLists）
    const select = screen.getByRole("combobox", {
      name: "org.geoListKeys suggestions",
    }) as HTMLSelectElement;
    expect(select.textContent).toContain("深圳核心");
    expect(select.textContent).toContain("停用列表");
  });
});

describe("ConfigSchemaForm（取数档）", () => {
  afterEach(() => {
    stub.restore();
  });

  it("未注册 typeKey = 40435 → 「更换分派器」提示，无重试出口", async () => {
    await initLocale();
    stub = stubFetch();
    stub.on("GET", /\/api\/dispatch-dispatchers\/ghost$/, () => ({
      status: 404,
      body: { code: 40435, message: "分派器类型不存在", traceId: "t" },
    }));
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <ConfigSchemaForm typeKey="ghost" config={{}} onChange={() => {}} />
      </QueryClientProvider>,
    );
    await screen.findByText("该分派器类型不存在或已停用——保存将被拒绝，请更换分派器");
    expect(screen.queryByRole("button", { name: "重试" })).toBeNull();
  });

  it("区域列表选项源懒拉取：schema 含 region-list 键才请求 /region-lists", async () => {
    await initLocale();
    stub = stubFetch();
    let regionListCalls = 0;
    const withGeo = {
      ...keySetSchema,
      properties: {
        ...keySetSchema.properties,
        geoListKeys: {
          type: "array",
          title: "区域列表限定",
          items: { type: "string" },
          "x-listKeyCatalog": "REGION_LIST",
        },
      },
    };
    stub.on("GET", /\/api\/dispatch-dispatchers\/org$/, () => envelope(baseDetail(withGeo)));
    stub.on("GET", /\/api\/region-lists$/, () => {
      regionListCalls += 1;
      return envelope([{ listKey: "sz-core", name: "深圳核心", status: "ENABLED" }]);
    });
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <ConfigSchemaForm typeKey="org" config={{}} onChange={() => {}} compact />
      </QueryClientProvider>,
    );
    // 建议下拉就绪 = region-lists 已拉取且选项渲染
    await screen.findByRole("combobox", { name: "org.geoListKeys suggestions" });
    expect(regionListCalls).toBe(1);
  });
});
