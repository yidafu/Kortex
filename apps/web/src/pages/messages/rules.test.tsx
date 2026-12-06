import { fireEvent, screen, waitFor } from "@testing-library/react";
import { initLocale } from "@kortex/i18n";
import { stubFetch } from "@kortex/test-utils/stub-fetch";
import type { ReactElement, ReactNode } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { renderWithRouter } from "../../test/render-with-router";
import { RuleEditorPage } from "./rule-editor-page";
import { RulesListPage } from "./rules-page";
import { ensureMessagesStrings } from "./strings";

// 通知规则页族测试（清单 + 编辑器判别渲染——todo-list 任务 9b 测试要点①）。
// 覆盖：清单渲染（发布判据 = lockedTemplateVersion 非空）、新建 POST 载荷（默认接收人 initiator +
// 幂等头）、未发布启用客户端预检（40972 前置提示）、编辑器七分支判别渲染（fixed_users /
// dispatch_result / expression 切换只渲染携带字段）、分支缺字段 42220 预检、PUT 载荷
// （versionNo 乐观锁 + 判别形态）。

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

const rule = (overrides: Record<string, unknown> = {}) => ({
  ruleKey: "sla-deadline-urge",
  name: "催办提醒",
  status: "DISABLED",
  eventType: "workorder.deadline.urge",
  scopeFormKey: null,
  conditionScript: null,
  channelKey: "in-site",
  templateKey: "tpl-urge",
  lockedTemplateVersion: null,
  recipientRules: [{ type: "initiator" }],
  ccRules: null,
  sendMode: "IMMEDIATE",
  mergeWindowSec: null,
  version: 0,
  versionNo: 2,
  createTime: null,
  updateTime: null,
  ...overrides,
});

let stub: ReturnType<typeof stubFetch>;

function page(node: ReactElement): ReactNode {
  return node;
}

beforeEach(async () => {
  await initLocale();
  ensureMessagesStrings();
  stub = stubFetch();
});

afterEach(() => {
  stub.restore();
});

describe("通知规则清单（/messages/rules）", () => {
  function renderList() {
    return renderWithRouter({
      initialPath: "/admin/messages/rules",
      mounts: { "/admin/messages/rules": page(<RulesListPage />) },
    });
  }

  it("清单渲染（发布判据/作用域/接收人数/状态）", async () => {
    stub.on("GET", /\/api\/message\/rules(\?|$)/, () =>
      envelope({
        items: [
          rule(),
          rule({
            ruleKey: "wo-overdue",
            status: "ENABLED",
            lockedTemplateVersion: 3,
            version: 2,
            scopeFormKey: "wo_alarm",
            recipientRules: [{ type: "fixed_users", users: ["a", "b"] }],
            ccRules: [{ type: "initiator" }],
            sendMode: "MERGE",
            mergeWindowSec: 300,
          }),
        ],
        total: 2,
      }),
    );
    renderList();
    await waitFor(() => {
      expect(screen.getByText("sla-deadline-urge")).toBeTruthy();
    });
    expect(screen.getByText("wo-overdue")).toBeTruthy();
    // 发布两轴：未发布规则显示待发布提示；已发布显示锁定版本
    expect(screen.getByText(/未发布/)).toBeTruthy();
    expect(screen.getByText(/锁定模板 v3/)).toBeTruthy();
    // 作用域两形态
    expect(screen.getByText("表单：wo_alarm")).toBeTruthy();
    // 接收人数与抄送形态
    expect(screen.getByText("1 类 + 抄送")).toBeTruthy();
    // MERGE 窗口
    expect(screen.getByText("合并 300s")).toBeTruthy();
    // 状态 Tag（ENABLED/DISABLED 同词两态——dot 区分）
    expect(screen.getAllByText("启用").length).toBeGreaterThan(0);
    expect(screen.getAllByText("停用").length).toBeGreaterThan(0);
  });

  it("新建规则：POST 载荷（默认接收人 initiator + 幂等头）", async () => {
    stub.on("GET", /\/api\/message\/rules(\?|$)/, () => envelope({ items: [], total: 0 }));
    stub.on("POST", /\/api\/message\/rules$/, () => envelope(rule()));
    renderList();
    fireEvent.click(await screen.findByRole("button", { name: "新建规则" }));
    fireEvent.change(screen.getByPlaceholderText("sla-deadline-urge"), {
      target: { value: "new-rule" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "名称" }), {
      target: { value: "新规则" },
    });
    fireEvent.change(screen.getByRole("combobox", { name: "事件类型（MessageEvents 注册表）" }), {
      target: { value: "workorder.overdue" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "渠道" }), {
      target: { value: "in-site" },
    });
    fireEvent.change(screen.getByRole("textbox", { name: "模板" }), {
      target: { value: "tpl-overdue" },
    });
    fireEvent.click(screen.getByRole("button", { name: "创建" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && /\/api\/message\/rules$/.test(call.url),
      );
      expect(post).toBeTruthy();
      expect(post?.body).toMatchObject({
        ruleKey: "new-rule",
        name: "新规则",
        eventType: "workorder.overdue",
        channelKey: "in-site",
        templateKey: "tpl-overdue",
        recipientRules: [{ type: "initiator" }],
        sendMode: "IMMEDIATE",
      });
      expect(post?.headers["idempotency-key"]).toBeTruthy();
    });
  });

  it("未发布规则启用 = 客户端预检提示（不发启用请求——40972 前置口径）", async () => {
    stub.on("GET", /\/api\/message\/rules(\?|$)/, () =>
      envelope({ items: [rule({ lockedTemplateVersion: null })], total: 1 }),
    );
    renderList();
    await waitFor(() => {
      expect(screen.getByText("sla-deadline-urge")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "启用" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("40972");
    });
    expect(stub.calls.some((call) => call.url.includes("/enable"))).toBe(false);
  });

  it("已发布规则启用走 enable 端点", async () => {
    stub.on("GET", /\/api\/message\/rules(\?|$)/, () =>
      envelope({ items: [rule({ lockedTemplateVersion: 1, status: "DISABLED" })], total: 1 }),
    );
    stub.on("POST", /\/api\/message\/rules\/sla-deadline-urge\/enable$/, () => envelope(rule()));
    renderList();
    await waitFor(() => {
      expect(screen.getByText("sla-deadline-urge")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "启用" }));
    await waitFor(() => {
      expect(
        stub.calls.some((call) => call.method === "POST" && call.url.includes("/enable")),
      ).toBe(true);
    });
  });

  it("发布走 publish 端点（幂等头）", async () => {
    stub.on("GET", /\/api\/message\/rules(\?|$)/, () => envelope({ items: [rule()], total: 1 }));
    stub.on("POST", /\/api\/message\/rules\/sla-deadline-urge\/publish$/, () =>
      envelope(rule({ lockedTemplateVersion: 1, version: 1 })),
    );
    renderList();
    await waitFor(() => {
      expect(screen.getByText("sla-deadline-urge")).toBeTruthy();
    });
    fireEvent.click(screen.getByRole("button", { name: "发布" }));
    await waitFor(() => {
      const post = stub.calls.find(
        (call) => call.method === "POST" && call.url.includes("/publish"),
      );
      expect(post).toBeTruthy();
      expect(post?.headers["idempotency-key"]).toBeTruthy();
    });
  });
});

describe("规则编辑器判别渲染（/messages/rules/$ruleKey）", () => {
  function renderEditor() {
    return renderWithRouter({
      initialPath: "/admin/messages/rules/sla-deadline-urge",
      mounts: {
        "/admin/messages/rules/$ruleKey": page(<RuleEditorPage />),
      },
    });
  }

  it("加载回显：发起人分支只渲染提示无字段（oneOf 判别）", async () => {
    stub.on("GET", /\/api\/message\/rules\/sla-deadline-urge$/, () => envelope(rule()));
    renderEditor();
    await waitFor(() => {
      expect(screen.getByTestId("recipient-branch-initiator")).toBeTruthy();
    });
    expect((screen.getByRole("textbox", { name: "名称" }) as HTMLInputElement).value).toBe(
      "催办提醒",
    );
    expect((screen.getByRole("textbox", { name: "渠道" }) as HTMLInputElement).value).toBe(
      "in-site",
    );
  });

  it("判别键切换 fixed_users：渲染人员键字段 + 空值保存 42220 预检", async () => {
    stub.on("GET", /\/api\/message\/rules\/sla-deadline-urge$/, () => envelope(rule()));
    renderEditor();
    await waitFor(() => {
      expect(screen.getByTestId("recipient-branch-initiator")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("combobox", { name: "接收人类型 1" }), {
      target: { value: "fixed_users" },
    });
    await waitFor(() => {
      expect(screen.getByTestId("recipient-branch-fixed_users")).toBeTruthy();
    });
    // 判别渲染：fixed_users 分支出现人员键字段；旧分支（initiator）消失
    expect(screen.getByRole("textbox", { name: "人员键（逗号分隔） 1" })).toBeTruthy();
    expect(screen.queryByTestId("recipient-branch-initiator")).toBeNull();
    // 空值保存 → 构造期校验前端预检
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      expect(screen.getByRole("alert").textContent).toContain("42220");
    });
    expect(stub.calls.some((call) => call.method === "PUT")).toBe(false);
    // 填人员键 → PUT 载荷判别形态正确
    fireEvent.change(screen.getByRole("textbox", { name: "人员键（逗号分隔） 1" }), {
      target: { value: " wang-wei, li-si , " },
    });
    stub.on("PUT", /\/api\/message\/rules\/sla-deadline-urge$/, () =>
      envelope(rule({ status: "DISABLED" })),
    );
    fireEvent.click(screen.getByRole("button", { name: "保存" }));
    await waitFor(() => {
      const put = stub.calls.find((call) => call.method === "PUT");
      expect(put).toBeTruthy();
      expect(put?.body).toMatchObject({
        ruleKey: "sla-deadline-urge",
        eventType: "workorder.deadline.urge",
        recipientRules: [{ type: "fixed_users", users: ["wang-wei", "li-si"] }],
        version: 2,
      });
    });
  });

  it("dispatch_result 分支渲染角色键字段 + org_role 渲染双字段", async () => {
    stub.on("GET", /\/api\/message\/rules\/sla-deadline-urge$/, () =>
      envelope(
        rule({
          recipientRules: [{ type: "dispatch_result", roleKey: "handler" }],
        }),
      ),
    );
    renderEditor();
    await waitFor(() => {
      expect(screen.getByTestId("recipient-branch-dispatch_result")).toBeTruthy();
    });
    expect(
      (screen.getByRole("textbox", { name: "分派结果角色键 1" }) as HTMLInputElement).value,
    ).toBe("handler");
    // 切 org_role：双字段渲染
    fireEvent.change(screen.getByRole("combobox", { name: "接收人类型 1" }), {
      target: { value: "org_role" },
    });
    await waitFor(() => {
      expect(screen.getByTestId("recipient-branch-org_role")).toBeTruthy();
    });
    expect(screen.getByRole("textbox", { name: "组织键 1" })).toBeTruthy();
    expect(screen.getByRole("textbox", { name: "角色键 1" })).toBeTruthy();
  });

  it("expression 分支渲染脚本字段 + task_assignee 无字段形态", async () => {
    stub.on("GET", /\/api\/message\/rules\/sla-deadline-urge$/, () =>
      envelope(rule({ recipientRules: [{ type: "task_assignee" }] })),
    );
    renderEditor();
    await waitFor(() => {
      expect(screen.getByTestId("recipient-branch-task_assignee")).toBeTruthy();
    });
    fireEvent.change(screen.getByRole("combobox", { name: "接收人类型 1" }), {
      target: { value: "expression" },
    });
    await waitFor(() => {
      expect(screen.getByTestId("recipient-branch-expression")).toBeTruthy();
    });
    expect(screen.getByRole("textbox", { name: "脚本 1" })).toBeTruthy();
  });

  it("404 规则缺 → 空态 + 返回按钮", async () => {
    stub.on("GET", /\/api\/message\/rules\/sla-deadline-urge$/, () => ({
      status: 404,
      body: { code: 40404, message: "NOT_FOUND", traceId: "test" },
    }));
    renderEditor();
    await waitFor(() => {
      expect(screen.getByText("目标不存在或已删除")).toBeTruthy();
    });
    expect(screen.getByRole("button", { name: "返回规则清单" })).toBeTruthy();
  });
});
