// 分区布局路由组件（路由布局方案 §2.1/§3.2：左栏二级导航常驻 + 面包屑行 + 按原型分档的内容容器；
// 面包屑/导航高亮/文档标题唯一数据源 = 路由 staticData——页面内禁止手写 crumb）。
// layout 档：designer = 全幅出血（隐藏左栏与面包屑，画布自管高度链——P3）；plain = 无左栏但保留
// 容器与面包屑（个人通知中心等壳级页）；其余按 §3.3 宽度档给 maxWidth（width 可覆写）。
import { IconButton, SideNav, Breadcrumbs, type Crumb, type SideNavGroup } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { useEffect, useMemo, useState, useSyncExternalStore } from "react";
import { useMatches, useNavigate } from "@tanstack/react-router";
import * as stylex from "@stylexjs/stylex";
import { resolveCrumbKey, zoneByKey, zoneOfNav } from "../nav-manifest";
import { useTodoCount } from "../lib/nav-badges";

const COLLAPSE_KEY = "kx.sidenav.collapsed";

export interface ZoneMeta {
  /** 左栏高亮键（= nav-manifest 叶子键） */
  nav?: string;
  /** 面包屑父级键序列（nav-manifest 分区/分组/叶子键；末级自动取 titleKey） */
  breadcrumb?: readonly string[];
  /** 页面标题 i18n 键（末级面包屑 + document.title） */
  titleKey?: string;
  layout?: "list" | "detail" | "form" | "designer" | "dashboard" | "wizard" | "plain";
  /** 宽度覆写（数据查询 L=1720 等；缺省按 layout 档） */
  width?: number;
}

/** 取最深一条带 staticData 的 match（根 match 无导航元数据自动跳过） */
export function zoneMetaOf(matches: readonly { staticData: unknown }[]): ZoneMeta {
  for (let i = matches.length - 1; i >= 0; i -= 1) {
    const data = matches[i]?.staticData as ZoneMeta | undefined;
    if (
      data !== undefined &&
      data !== null &&
      (data.nav !== undefined || data.layout !== undefined)
    ) {
      return data;
    }
  }
  return {};
}

function initCollapsed(): boolean {
  try {
    const saved = localStorage.getItem(COLLAPSE_KEY);
    if (saved === "1") return true;
    if (saved === "0") return false;
  } catch {
    // 隐私模式等存取失败：按断点默认
  }
  return window.matchMedia("(max-width: 1279px)").matches;
}

/** <1024 整页桌面端提示（UI 规范 §10） */
function useTooNarrow(): boolean {
  return useSyncExternalStore(
    (cb) => {
      const mql = window.matchMedia("(max-width: 1023px)");
      mql.addEventListener("change", cb);
      return () => {
        mql.removeEventListener("change", cb);
      };
    },
    () => window.matchMedia("(max-width: 1023px)").matches,
    () => false,
  );
}

const WIDTH_BY_LAYOUT: Record<NonNullable<ZoneMeta["layout"]>, number | undefined> = {
  list: 1560,
  detail: 1560,
  dashboard: 1720,
  form: 720,
  wizard: 960,
  designer: undefined,
  plain: undefined,
};

const styles = stylex.create({
  body: {
    display: "grid",
    flex: 1,
    gridTemplateColumns: "216px minmax(0, 1fr)",
    minHeight: 0,
  },
  bodyFull: {
    display: "flex",
    flex: 1,
    flexDirection: "column",
    minHeight: 0,
  },
  content: {
    minHeight: 0,
    minWidth: 0,
  },
  // list/detail/dashboard 档的内容层滚动盒。form 档不带：P4 页面高度链不约束、实际滚动轴在文档，
  // 模板 C 的底部 sticky 操作条以视口为吸附参照——本层若成滚动容器（overflow:auto 但从不滚动）
  // 会把后代 sticky 整个吃掉（2026-12-05 新建表页视觉走查实证）。
  contentScroll: {
    overflowY: "auto",
  },
  pagePadded: {
    padding: "8px 24px 24px",
  },
  page: {
    marginInline: "auto",
    padding: "8px 24px 24px",
    width: "100%",
  },
  notice: {
    alignItems: "center",
    color: "var(--kx-fg-muted)",
    display: "flex",
    flex: 1,
    fontSize: 13,
    justifyContent: "center",
    padding: 24,
    textAlign: "center",
  },
});

/** 侧栏折叠态（localStorage 持久；1024–1279 无存档默认折叠——§10） */
export function useSideNavCollapsed(): [boolean, () => void] {
  const [collapsed, setCollapsed] = useState(initCollapsed);
  const toggle = () => {
    setCollapsed((prev) => {
      const next = !prev;
      try {
        localStorage.setItem(COLLAPSE_KEY, next ? "1" : "0");
      } catch {
        // 存取失败忽略——会话内仍生效
      }
      return next;
    });
  };
  return [collapsed, toggle];
}

export function ZoneLayout({ children }: { children: React.ReactNode }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const matches = useMatches();
  const meta = zoneMetaOf(matches);
  const layout = meta.layout ?? "list";
  const fullBleed = layout === "designer";
  const noSideNav = fullBleed || layout === "plain";
  const tooNarrow = useTooNarrow();
  const [collapsed, toggleCollapsed] = useSideNavCollapsed();
  const todoCount = useTodoCount();

  const zoneManifest = zoneByKey(zoneOfNav(meta.nav ?? ""));

  const groups: SideNavGroup[] = useMemo(
    () =>
      zoneManifest.groups.map((group) => ({
        key: group.key,
        label: t(group.labelKey),
        items: group.items.map((item) => ({
          key: item.key,
          label: t(item.labelKey),
          to: item.to,
          disabled: item.to === undefined,
          disabledReason: item.disabledReason,
          badge: item.badge === "todos" ? todoCount : undefined,
        })),
      })),
    [zoneManifest, t, todoCount],
  );

  const crumbs: Crumb[] = useMemo(() => {
    const items: Crumb[] = (meta.breadcrumb ?? []).map((key) => {
      const resolved = resolveCrumbKey(key);
      return { label: t(resolved.labelKey), to: resolved.to };
    });
    if (meta.titleKey !== undefined) {
      items.push({ label: t(meta.titleKey) });
    }
    return items;
  }, [meta.breadcrumb, meta.titleKey, t]);

  useEffect(() => {
    if (meta.titleKey !== undefined) {
      document.title = `${t(meta.titleKey)} · Kortex2`;
    }
  }, [meta.titleKey, t]);

  if (tooNarrow) {
    return (
      <div {...stylex.props(styles.bodyFull)}>
        <div {...stylex.props(styles.notice)}>请使用桌面端访问（≥1024px）。</div>
      </div>
    );
  }

  const maxWidth = meta.width ?? WIDTH_BY_LAYOUT[layout];

  if (noSideNav) {
    return (
      <div {...stylex.props(styles.bodyFull)}>
        <div {...stylex.props(styles.content, !fullBleed && styles.pagePadded)}>
          {fullBleed ? (
            children
          ) : (
            <div {...stylex.props(styles.page)} style={{ maxWidth }}>
              <Breadcrumbs items={crumbs} onNavigate={(to) => void navigate({ to })} />
              {children}
            </div>
          )}
        </div>
      </div>
    );
  }

  return (
    <div {...stylex.props(styles.body)}>
      <SideNav
        groups={groups}
        activeKey={meta.nav}
        collapsed={collapsed}
        onNavigate={(to) => void navigate({ to })}
        footer={
          <IconButton
            size="md"
            aria-label={collapsed ? "展开导航" : "收起导航"}
            title={collapsed ? "展开导航" : "收起导航"}
            style={{ fontSize: 12, height: 32, width: "100%" }}
            onClick={toggleCollapsed}
          >
            {collapsed ? "»" : "« 收起"}
          </IconButton>
        }
      />
      <div {...stylex.props(styles.content, layout !== "form" && styles.contentScroll)}>
        <div {...stylex.props(styles.page)} style={{ maxWidth }}>
          <Breadcrumbs items={crumbs} onNavigate={(to) => void navigate({ to })} />
          {children}
        </div>
      </div>
    </div>
  );
}
