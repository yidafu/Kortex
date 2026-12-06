import { IconButton, TopNav, ToastHost, type TopNavZone } from "@kortex/ui";
import { APP_TITLE } from "@kortex/i18n";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useMatches, useNavigate } from "@tanstack/react-router";
import { ActorDialog } from "./actor-dialog";
import { currentActorId } from "../lib/actor";
import { useUnreadCount } from "../pages/messages/api";
import { NAV_ZONES, zoneOfNav } from "../nav-manifest";
import { zoneMetaOf } from "./zone-layout";

const styles = stylex.create({
  shell: {
    backgroundColor: "var(--kx-bg)",
    color: "var(--kx-fg)",
    display: "flex",
    flexDirection: "column",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    lineHeight: 1.55,
    minHeight: "100vh",
  },
  header: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 16,
    height: 48,
    paddingInline: 16,
  },
  brand: {
    alignItems: "center",
    display: "flex",
    gap: 8,
  },
  logo: {
    alignItems: "center",
    backgroundColor: "var(--kx-primary)",
    borderRadius: 6,
    color: "var(--kx-primary-fg)",
    display: "inline-flex",
    fontSize: 12,
    fontWeight: 600,
    height: 24,
    justifyContent: "center",
    width: 24,
  },
  brandName: {
    fontSize: 13,
    fontWeight: 600,
  },
  flex: {
    flex: 1,
  },
  badge: {
    alignItems: "center",
    backgroundColor: "var(--kx-danger)",
    borderRadius: 999,
    color: "#fff",
    display: "inline-flex",
    fontSize: 10,
    fontWeight: 600,
    height: 14,
    justifyContent: "center",
    lineHeight: 1,
    minWidth: 14,
    padding: "0 3px",
    position: "absolute",
    right: -5,
    top: -5,
  },
  main: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    minWidth: 0,
  },
});

/**
 * 应用骨架（AppShell——UI 规范 §3 + 路由布局方案 §2.1）：
 * 顶栏 48px = 品牌 + 三分区切换钮（工作台/设计中心/系统管理，分区落点 = nav-manifest landing）
 * + 铃铛（通知中心 /messages，未读角标 30s 轮询）+ 头像（身份弹框）。
 * 分区高亮唯一数据源 = 路由 staticData.nav（useMatches；分区布局由 ZoneLayout 承载，
 * 本壳不再用 pathname 正则推断——路由布局方案 §7.2 禁则）。
 */
export function AppShell({ children }: { children: ReactNode }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const matches = useMatches();
  // 操作人身份（开发档载体——头像点击弹框设置；本地态仅驱动头像字与可访问名，真源 localStorage）
  const [actorId, setActorId] = useState(() => currentActorId());
  const [actorOpen, setActorOpen] = useState(false);
  const unreadQuery = useUnreadCount();
  const unread = unreadQuery.data?.count ?? 0;
  const activeNav = zoneMetaOf(matches).nav;
  const currentZone = activeNav !== undefined ? zoneOfNav(activeNav) : undefined;
  const zones: TopNavZone[] = NAV_ZONES.map((zone) => ({
    key: zone.key,
    label: t(zone.labelKey),
    to: zone.landing,
    current: zone.key === currentZone,
  }));
  return (
    <div {...stylex.props(styles.shell)}>
      <header {...stylex.props(styles.header)}>
        <div {...stylex.props(styles.brand)}>
          <span {...stylex.props(styles.logo)}>K2</span>
          <span {...stylex.props(styles.brandName)}>{t(APP_TITLE)}</span>
        </div>
        <TopNav zones={zones} onNavigate={(to) => void navigate({ to })} />
        <span {...stylex.props(styles.flex)} />
        <IconButton
          variant="secondary"
          size="md"
          aria-label={t("shell.messages.open")}
          title={t("shell.messages.open")}
          style={{ fontSize: 14, position: "relative" }}
          onClick={() => void navigate({ to: "/messages" })}
        >
          <span aria-hidden="true">🔔</span>
          {unread > 0 && (
            <span {...stylex.props(styles.badge)} aria-hidden="true">
              {unread > 99 ? "99+" : unread}
            </span>
          )}
        </IconButton>
        <IconButton
          size="md"
          aria-label={t("shell.actor.open", { id: actorId })}
          title={actorId}
          style={{
            backgroundColor: "var(--kx-primary-soft)",
            borderRadius: "50%",
            color: "var(--kx-primary)",
            fontSize: 12,
          }}
          onClick={() => setActorOpen(true)}
        >
          {actorId.slice(0, 1).toUpperCase()}
        </IconButton>
        {actorOpen && (
          <ActorDialog
            onClose={() => {
              setActorOpen(false);
              setActorId(currentActorId());
            }}
          />
        )}
      </header>
      <main {...stylex.props(styles.main)}>{children}</main>
      <ToastHost />
    </div>
  );
}
