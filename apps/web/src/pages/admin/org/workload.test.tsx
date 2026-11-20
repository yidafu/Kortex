import { screen, waitFor, within } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { WorkloadPage } from "./workload-page";

// 负载快照页测试（stubFetch 信封形桩）。覆盖：人员清单 × /workloads 批量快照联排
// （personIds 批量参数 + 快照列渲染）、无快照人员「不落假 0」行内呈现、
// 整页无快照 Empty 空态。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const persons = () => [
  {
    id: 1,
    username: "wang-wei",
    name: "王伟",
    status: "ACTIVE",
    serviceRegionKeys: [],
    versionNo: 1,
  },
  {
    id: 2,
    username: "li-na",
    name: "李娜",
    status: "LEAVE",
    serviceRegionKeys: [],
    versionNo: 1,
  },
];

const workloads = () => ({
  workloads: [
    {
      personId: 1,
      inFlightCount: 7,
      signedCount: 5,
      candidateCount: 4,
      delegatedCount: 1,
      subtaskCount: 2,
      lastUpdated: "2026-11-17T01:00:00.000Z",
    },
  ],
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return <>{node}</>;
}

function renderPage() {
  return renderWithRouter({
    initialPath: "/admin/org/workload",
    mounts: { "/admin/org/workload": page(<WorkloadPage />) },
  });
}

beforeEach(async () => {
  await initLocale();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("负载快照（/admin/org/workload）", () => {
  it("人员 × 快照联排：personIds 批量参数 + 快照列渲染", async () => {
    stub.on("GET", /\/api\/persons\?/, () =>
      envelope({ items: persons(), page: 1, size: 20, total: 2, totalPages: 1 }),
    );
    stub.on("GET", /\/api\/workloads\?/, () => envelope(workloads()));
    renderPage();
    const table = await screen.findByRole("table");
    await waitFor(() => {
      expect(within(table).getByText("7")).toBeTruthy();
      expect(within(table).getByText("5")).toBeTruthy();
      expect(within(table).getByText("4")).toBeTruthy();
    });
    // 批量 personIds（重复 query 形）真实请求
    const wl = stub.calls.find((call) => call.url.includes("/api/workloads?"));
    expect(wl?.url).toContain("personIds=1");
    expect(wl?.url).toContain("personIds=2");
    // 无快照者不出现——李娜行「无快照」徽标（不落假 0，不显数字列）
    expect(within(table).getByText("无快照")).toBeTruthy();
  });

  it("整页无快照空态：Empty「所选人员均无负载快照（不落假 0）」", async () => {
    stub.on("GET", /\/api\/persons\?/, () =>
      envelope({ items: persons(), page: 1, size: 20, total: 2, totalPages: 1 }),
    );
    stub.on("GET", /\/api\/workloads\?/, () => envelope({ workloads: [] }));
    renderPage();
    await waitFor(() => {
      expect(screen.getByText(/所选人员均无负载快照/)).toBeTruthy();
    });
    expect(screen.queryByRole("table")).toBeNull();
  });
});
