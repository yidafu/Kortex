import { fireEvent, screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { ProxiesPage } from "./proxies-page";

// 代理配置页测试（stubFetch 信封形桩）。覆盖：选人 → 清单渲染（代理人名装配 + 长期段）、
// 区间互斥前端预检（与既有区间重叠 → 本地拒绝无请求）、后端 42201 同码兜底回显、
// 合法区间 POST 载荷（startAt ISO / endAt null = 长期 + 幂等头 + personId query 锚）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const persons = () => [
  {
    id: 1,
    username: "wang-wei",
    employeeNo: null,
    name: "王伟",
    status: "ACTIVE",
    serviceRegionKeys: [],
    versionNo: 1,
  },
  {
    id: 2,
    username: "li-na",
    employeeNo: null,
    name: "李娜",
    status: "ACTIVE",
    serviceRegionKeys: [],
    versionNo: 1,
  },
  {
    id: 3,
    username: "zhao-min",
    employeeNo: null,
    name: "赵敏",
    status: "ACTIVE",
    serviceRegionKeys: [],
    versionNo: 1,
  },
];

/** 被代理人王伟的既有代理：代理李娜，2026-11-18 ~ 2026-11-25 */
const existingProxies = () => [
  {
    id: 11,
    personId: 1,
    proxyPersonId: 2,
    startAt: "2026-11-18T00:00:00.000Z",
    endAt: "2026-11-25T00:00:00.000Z",
    reason: "休假代理",
  },
];

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return (
    <>
      <ToastHost />
      {node}
    </>
  );
}

function renderPage() {
  return renderWithRouter({
    initialPath: "/admin/org/proxies",
    mounts: { "/admin/org/proxies": page(<ProxiesPage />) },
  });
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
  stub.on("GET", /\/api\/persons\?/, () =>
    envelope({ items: persons(), page: 1, size: 50, total: 3, totalPages: 1 }),
  );
});

afterEach(() => {
  stub.restore();
});

describe("代理配置（/admin/org/proxies）", () => {
  it("选人加载清单：代理人名装配 + 长期段徽标", async () => {
    stub.on("GET", /\/api\/proxy-configs\?/, () =>
      envelope([
        {
          id: 12,
          personId: 1,
          proxyPersonId: 3,
          startAt: "2026-12-01T00:00:00.000Z",
          endAt: null,
          reason: null,
        },
      ]),
    );
    renderPage();
    // 人员候选到位后再选（select 受控——无对应 option 的 change 会被回落）
    await screen.findByRole("option", { name: "王伟（wang-wei）" });
    fireEvent.change(screen.getByRole("combobox", { name: "选择人员" }), {
      target: { value: "1" },
    });
    const table = await screen.findByRole("table");
    await waitFor(() => {
      expect(within(table).getByText("赵敏（zhao-min）")).toBeTruthy();
      // endAt null = 长期
      expect(within(table).getByText("长期")).toBeTruthy();
      // 清单请求带 personId 锚
      expect(
        stub.calls.some((call) => call.method === "GET" && call.url.includes("personId=1")),
      ).toBe(true);
    });
  });

  it("区间互斥前端预检：与既有区间重叠 → 本地拒绝（无 POST）", async () => {
    stub.on("GET", /\/api\/proxy-configs\?/, () => envelope(existingProxies()));
    renderPage();
    await screen.findByRole("option", { name: "王伟（wang-wei）" });
    fireEvent.change(screen.getByRole("combobox", { name: "选择人员" }), {
      target: { value: "1" },
    });
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "新增代理" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新增代理" }));
    const dialog = await screen.findByRole("dialog");
    await screen.findByRole("option", { name: "赵敏（zhao-min）" });
    fireEvent.change(within(dialog).getByRole("combobox", { name: "代理人" }), {
      target: { value: "3" },
    });
    // 2026-11-20 落在既有区间 2026-11-18 ~ 2026-11-25 内 → 重叠
    fireEvent.change(within(dialog).getByLabelText("开始时间"), {
      target: { value: "2026-11-20T09:00" },
    });
    fireEvent.change(within(dialog).getByLabelText("结束时间"), {
      target: { value: "2026-11-22T09:00" },
    });
    fireEvent.click(within(dialog).getByRole("button", { name: "创建" }));
    await waitFor(() => {
      expect(within(dialog).getByText(/与既有代理区间重叠（42201）/)).toBeTruthy();
    });
    // 前端预检拒绝——零网络请求
    expect(stub.calls.some((call) => call.method === "POST")).toBe(false);
  });

  it("后端 42201 同码兜底回显（非重叠区间提交被服务端拒——23P01 同码语义）", async () => {
    stub.on("GET", /\/api\/proxy-configs\?/, () => envelope(existingProxies()));
    stub.on("POST", /\/api\/proxy-configs\?/, () => ({
      status: 422,
      body: {
        code: 42201,
        message: "与既有代理区间重叠",
        data: [{ field: "startAt", message: "区间重叠" }],
        traceId: "test",
      },
    }));
    renderPage();
    await screen.findByRole("option", { name: "王伟（wang-wei）" });
    fireEvent.change(screen.getByRole("combobox", { name: "选择人员" }), {
      target: { value: "1" },
    });
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "新增代理" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "新增代理" }));
    const dialog = await screen.findByRole("dialog");
    await screen.findByRole("option", { name: "赵敏（zhao-min）" });
    fireEvent.change(within(dialog).getByRole("combobox", { name: "代理人" }), {
      target: { value: "3" },
    });
    // 12 月区间与既有 11 月区间不重叠 → 放行 POST → 后端 42201
    fireEvent.change(within(dialog).getByLabelText("开始时间"), {
      target: { value: "2026-12-01T09:00" },
    });
    fireEvent.click(within(dialog).getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find((call) => call.method === "POST");
      expect(post).toBeTruthy();
      expect(post?.url).toContain("personId=1");
      expect(post?.headers["idempotency-key"]).toBeTruthy();
      const body = post?.body as { startAt: string; endAt: unknown };
      // datetime-local → ISO（本地时区解析——12-01 09:00 档，UTC 落 12-01 当日）
      expect(body.startAt).toContain("2026-12-01");
      expect(body.endAt).toBeNull();
      // 错误信封回显：弹框内 errText 形态（消息 + 五位码）
      expect(within(dialog).getByText(/与既有代理区间重叠（42201）/)).toBeTruthy();
    });
  });
});
