// 路由清单测试（路由布局方案 §8 M1 交付物：从路由表生成断言——每个导航项有目标、
// 每条业务路由有 staticData（nav/titleKey/layout）、旧 URL 在重定向表、面包屑键可解析、
// 全部标题键在 i18n 词典有值。死链/漏登记/漏文案即红）。
import { initLocale } from "@kortex/i18n";
import { i18next } from "@kortex/i18n";
import { beforeAll, describe, expect, it } from "vitest";
import { routeTree, LEGACY_REDIRECTS } from "./routes";
import { NAV_ZONES, resolveCrumbKey, type NavLeaf } from "./nav-manifest";

interface WalkedRoute {
  path: string;
  staticData: unknown;
  hasComponent: boolean;
}

function walkRoute(
  node: { options?: { path?: string }; children?: unknown[] },
  parent: string,
): WalkedRoute[] {
  const segment = node.options?.path;
  const full =
    segment === undefined || segment === ""
      ? parent
      : (parent + "/" + segment).replace(/\/+/g, "/");
  const own: WalkedRoute = {
    path: full,
    staticData: (node as { options?: { staticData?: unknown } }).options?.staticData,
    hasComponent: (node as { options?: { component?: unknown } }).options?.component !== undefined,
  };
  const kids = Array.isArray(node.children) ? node.children : [];
  return [
    own,
    ...kids.flatMap((child) => walkRoute(child as Parameters<typeof walkRoute>[0], full)),
  ];
}

function leafItems(): NavLeaf[] {
  return NAV_ZONES.flatMap((zone) => zone.groups.flatMap((group) => group.items as NavLeaf[]));
}

describe("路由清单（路由布局方案 §8 M1）", () => {
  /** 并行批次在途、随收口批（C1）接线的路由——2026-11-25 收口批已全量接线，集合清空；
   * 机制保留（后续批次在途路由再入列，过期条目即红）。
   * 注：/admin/widgets/$widgetKey/references 未立路由——引用为详情页内卡片（W4 批定案） */
  const PENDING_ROUTES: ReadonlySet<string> = new Set([]);
  let routes: WalkedRoute[];

  beforeAll(async () => {
    await initLocale();
    routes = walkRoute(routeTree as unknown as Parameters<typeof walkRoute>[0], "");
  });

  it("旧 URL 全部在重定向表内（§4.4——保留一个版本周期）", () => {
    const paths = new Set(routes.map((r) => r.path));
    for (const legacy of LEGACY_REDIRECTS) {
      expect(paths.has(legacy.from), `旧路由未登记：${legacy.from}`).toBe(true);
    }
  });

  it("每个启用的导航项目标路由存在（无死链；PENDING_ROUTES 为批次在途白名单）", () => {
    const paths = new Set(routes.map((r) => r.path));
    for (const leaf of leafItems()) {
      if (leaf.to === undefined) continue; // 下批项（disabled 渲染）豁免
      if (PENDING_ROUTES.has(leaf.to)) {
        expect(
          paths.has(leaf.to),
          `PENDING_ROUTES 已过期：${leaf.to} 路由已登记，请从白名单摘除`,
        ).toBe(false);
        continue;
      }
      expect(paths.has(leaf.to), `导航项 ${leaf.key} 目标不存在：${leaf.to}`).toBe(true);
    }
  });

  it("每条业务路由有 staticData（nav/titleKey/layout 齐备；根/分区根与重定向豁免）", () => {
    const exempt = new Set<string>([
      "",
      "/workbench",
      "/design",
      "/admin",
      ...LEGACY_REDIRECTS.map((r) => r.from),
      ...LEGACY_REDIRECTS.map((r) => r.to),
    ]);
    for (const route of routes) {
      if (exempt.has(route.path)) continue;
      if (route.staticData === undefined) {
        // 无 staticData 且无组件 = 重定向路由——必须在重定向表
        if (!route.hasComponent) {
          expect(
            LEGACY_REDIRECTS.some((r) => r.from === route.path),
            `未登记的重定向路由：${route.path}`,
          ).toBe(true);
          continue;
        }
        throw new Error(`路由缺 staticData：${route.path}`);
      }
      const meta = route.staticData as { nav?: string; titleKey?: string; layout?: string };
      expect(meta.titleKey, `路由缺 titleKey：${route.path}`).toBeTruthy();
      expect(meta.layout, `路由缺 layout：${route.path}`).toBeTruthy();
    }
  });

  it("staticData.breadcrumb 键全部可解析（nav-manifest 单一数据源）", () => {
    for (const route of routes) {
      const meta = route.staticData as { breadcrumb?: readonly string[] } | undefined;
      for (const key of meta?.breadcrumb ?? []) {
        const resolved = resolveCrumbKey(key);
        expect(resolved.labelKey).not.toBe(key);
      }
    }
  });

  it("标题与导航键在 i18n 词典有值（漏文案即红）", () => {
    for (const leaf of leafItems()) {
      expect(i18next.t(leaf.labelKey), `导航键缺文案：${leaf.labelKey}`).not.toBe(leaf.labelKey);
    }
    for (const route of routes) {
      const meta = route.staticData as { titleKey?: string } | undefined;
      if (meta?.titleKey === undefined) continue;
      expect(i18next.t(meta.titleKey), `标题键缺文案：${meta.titleKey}`).not.toBe(meta.titleKey);
    }
  });
});
