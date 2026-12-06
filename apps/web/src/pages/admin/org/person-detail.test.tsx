import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { clearToasts, ToastHost } from "@kortex/ui";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../../test/render-with-router";
import { PersonDetailPage } from "./person-detail-page";
import { PersonOrgsTab } from "./person-orgs-tab";
import { PersonRolesTab } from "./person-roles-tab";
import { PersonSkillsTab } from "./person-skills-tab";
import { PersonWorkloadTab } from "./person-workload-tab";

// 人员详情页族测试（stubFetch 信封形桩）。概览（基础字段 + 排班空态）+ 四页签
// 独立路由（组织归属主属∪兼职 / 角色 roleNames / 技能 skill-keys / 负载空态「不落假 0」）
// + 页签切换（URL 变更）+ 画像 moment 参数透传 + 生命周期状态机（请假 POST 载荷 CAS）。
// 页签子路由 = 兄弟叶子路由：mounts 表逐页签登记，页面内 useParams strict:false 读参。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const personDetail = () => ({
  person: {
    id: 1,
    username: "wang-wei",
    employeeNo: "E1001",
    name: "王伟",
    status: "ACTIVE",
    superiorId: null,
    homeRegionKey: "region-hz",
    serviceRegionKeys: ["region-a", "region-b"],
    mobile: "13800000001",
    email: "wang-wei@example.test",
    extJson: null,
    versionNo: 4,
  },
  orgRelations: [
    { id: 1, personId: 1, orgId: 10, relType: "PRIMARY" },
    { id: 2, personId: 1, orgId: 11, relType: "CONCURRENT" },
  ],
  orgs: [
    {
      id: 10,
      orgKey: "info",
      name: "信息部",
      orgType: "DEPT",
      path: "/group/info/",
      sortOrder: 1,
      status: "ENABLED",
      departureHandoverPolicy: "PROMPT_MANUAL",
      crewGroupRosterEnabled: true,
      versionNo: 1,
    },
    {
      id: 11,
      orgKey: "crew-b2",
      name: "二线班组",
      orgType: "CREW",
      path: "/company/crew-b2/",
      sortOrder: 2,
      status: "ENABLED",
      departureHandoverPolicy: "PROMPT_MANUAL",
      crewGroupRosterEnabled: true,
      versionNo: 1,
    },
  ],
  roleIds: [1, 2],
  skills: [{ skillKey: "grid-repair", level: 3 }],
  proxies: [],
});

/** 画像（roleNames 面 + onDuty null = RosterViewStub 缺位供给） */
const profile = () => ({
  profiles: [
    {
      personId: 1,
      username: "wang-wei",
      name: "王伟",
      status: "ACTIVE",
      concurrentOrgIds: [11],
      roleIds: [1, 2],
      roleKeys: ["dispatcher", "crew-chief"],
      roleNames: ["调度员", "班长"],
      skills: [{ skillKey: "grid-repair", level: 3 }],
      serviceRegionKeys: ["region-a", "region-b"],
      onDuty: null,
    },
  ],
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return (
    <>
      <ToastHost />
      {node}
    </>
  );
}

function renderPage(initialPath = "/admin/org/people/1") {
  return renderWithRouter({
    initialPath,
    mounts: {
      "/admin/org/people/$personId": page(<PersonDetailPage />),
      "/admin/org/people/$personId/orgs": page(<PersonOrgsTab />),
      "/admin/org/people/$personId/roles": page(<PersonRolesTab />),
      "/admin/org/people/$personId/skills": page(<PersonSkillsTab />),
      "/admin/org/people/$personId/workload": page(<PersonWorkloadTab />),
    },
  });
}

beforeEach(async () => {
  await initLocale();
  clearToasts();
  stub = stubFetch();
  stub.on("GET", /\/api\/persons\/1$/, () => envelope(personDetail()));
  stub.on("GET", /\/api\/person-profiles/, () => envelope(profile()));
  stub.on("GET", /\/api\/workloads/, () => envelope({ workloads: [] }));
});

afterEach(() => {
  stub.restore();
});

describe("人员详情（/admin/org/people/$personId）", () => {
  it("概览：基础字段网格 + 排班空态（onDuty null = RosterViewStub 缺位）", async () => {
    const { router } = renderPage();
    await waitFor(() => {
      expect(screen.getAllByText("E1001").length).toBe(2); // 工号 KeyCap + 网格 KV
    });
    // 基础面（username 工号 KeyCap 与网格 KV 各出现——计数断言）
    expect(screen.getAllByText("wang-wei").length).toBeGreaterThan(0);
    expect(screen.getByText("region-hz")).toBeTruthy();
    expect(screen.getByText("region-a, region-b")).toBeTruthy();
    // 排班空态（onDuty null = RosterViewStub 缺位）
    expect(screen.getByText(/排班视图缺位/)).toBeTruthy();
    // 动作区：编辑（primary）+ 状态迁移
    expect(screen.getByRole("button", { name: "编辑资料" })).toBeTruthy();
    expect(screen.getByRole("button", { name: "办理请假" })).toBeTruthy();
    // 五页签 RouteTabs（aria-label 与路由 titleKey 同源）
    expect(screen.getByRole("tablist", { name: "人员详情" })).toBeTruthy();
    // 页签切换 → 子路由
    fireEvent.click(screen.getByRole("tab", { name: /组织归属/ }));
    await waitFor(() => {
      expect(router.state.location.pathname).toBe("/admin/org/people/1/orgs");
      expect(screen.getByText("信息部 · 主属")).toBeTruthy();
    });
  });

  it("组织归属/角色/技能/负载四页签（子路由直挂）", async () => {
    renderPage("/admin/org/people/1/roles");
    await waitFor(() => {
      // 角色 roleNames（画像面；页签 = 兄弟叶子路由直挂）
      expect(screen.getByText("调度员")).toBeTruthy();
      expect(screen.getByText("班长")).toBeTruthy();
    });
    // RouteTabs 高亮角色页签
    expect(screen.getByRole("tab", { name: /角色/ }).getAttribute("aria-selected")).toBe("true");
  });

  it("技能页签：skill-keys + 等级（Tag 内联文本）", async () => {
    renderPage("/admin/org/people/1/skills");
    await waitFor(() => {
      expect(screen.getByText(/grid-repair · Lv\.3/)).toBeTruthy();
    });
  });

  it("负载页签：空态「不落假 0」语义", async () => {
    renderPage("/admin/org/people/1/workload");
    await waitFor(() => {
      expect(screen.getByText(/无负载快照/)).toBeTruthy();
    });
  });

  it("画像 moment 参数透传（当班+负载随 moment 附带——缺位期 null）", async () => {
    renderPage();
    await waitFor(() => {
      expect(screen.getByText(/排班视图缺位/)).toBeTruthy();
    });
    const profileCall = stub.calls.find((call) => call.url.includes("/api/person-profiles"));
    expect(profileCall?.url).toContain("personIds=1");
    expect(profileCall?.url).toContain("moment=");
  });

  it("生命周期状态机：办理请假 POST 载荷（status/version CAS）+ 成功 toast", async () => {
    stub.on("POST", /\/api\/persons\/1\/status$/, () =>
      envelope({ ...personDetail().person, status: "LEAVE", versionNo: 5 }),
    );
    renderPage();
    await waitFor(() => {
      expect(screen.getByRole("button", { name: "办理请假" })).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "办理请假" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/persons\/1\/status$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({ status: "LEAVE", version: 4 });
      expect(screen.getByRole("status").textContent).toContain("状态已变更");
    });
    // 离职 = 终态二次确认（确认弹框存在；RESIGNED 源 40901 由后端拒）
    expect(screen.getByRole("button", { name: "办理离职" })).toBeTruthy();
  });
});
