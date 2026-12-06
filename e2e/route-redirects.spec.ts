// 旧路由重定向抽验（路由布局方案 §4.4——重定向保留一个版本周期；§8 M1 验收「旧 URL → 新 URL」）。
// 断言 = 客户端重定向落点 URL + 页面非 404；后端可用（webServer bootRun）时页面正常渲染。
import { expect, test } from "@playwright/test";

const CASES: { from: string; to: RegExp }[] = [
  { from: "/", to: /\/workbench\/orders$/ },
  { from: "/workbench/launch", to: /\/workbench\/orders\/new$/ },
  { from: "/admin/form-widgets", to: /\/admin\/widgets$/ },
  { from: "/admin/org", to: /\/admin\/org\/units$/ },
  { from: "/admin/sla", to: /\/admin\/sla\/policies$/ },
  { from: "/messages/rules", to: /\/admin\/messages\/rules$/ },
  { from: "/messages/outbox", to: /\/admin\/messages\/dead-letters$/ },
];

for (const { from, to } of CASES) {
  test(`旧路径 ${from} → 新路径重定向`, async ({ page }) => {
    await page.goto(from);
    await expect(page).toHaveURL(to);
    await expect(page.locator("body")).not.toContainText(/页面不存在|Not Found/);
  });
}
