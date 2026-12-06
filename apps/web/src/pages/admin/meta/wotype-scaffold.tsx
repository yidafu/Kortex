import { useNavigate } from "@tanstack/react-router";
import { Button, Empty, PageHeader, RouteTabs } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useWoTypeTree } from "./api";
import type { WoType } from "./api-types";
import { adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 工单类型详情 scaffold（/admin/wo-types/$typeCode 与 .../form 两页签共用——模板 B：
// PageHeader（名称 + typeCode mono badge + 状态 Tag）+ RouteTabs（基本信息 / 表单绑定）。
// 取数 = 类型树归并（复用 useWoTypeTree 缓存）；换类型进详情由 key 重挂承载（DetailPanel 先例）。

export function WoTypeDetailScaffold(props: {
  /** 调用方自有 typeCode（页签子路由与 plain 路由是兄弟叶子——props 单源） */
  typeCode: string;
  activeKey: "basic" | "form";
  actions?: ReactNode;
  children: ReactNode;
}) {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const treeQuery = useWoTypeTree();
  const current: WoType | null =
    (treeQuery.data ?? []).find((node) => node.typeCode === props.typeCode) ?? null;

  if (treeQuery.isLoading) {
    return (
      <div {...stylex.props(adminStyles.page)}>
        <span {...stylex.props(adminStyles.muted)}>{t("adminMeta.common.loading")}</span>
      </div>
    );
  }
  if (current === null) {
    return (
      <div {...stylex.props(adminStyles.page)}>
        <Empty
          text={t("adminMeta.wotypes.notFound")}
          action={
            <Button
              size="sm"
              variant="secondary"
              onClick={() => void navigate({ to: "/admin/wo-types" })}
            >
              {t("nav.item.admin.woTypes")}
            </Button>
          }
        />
      </div>
    );
  }

  const base = `/admin/wo-types/${props.typeCode}`;
  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={current.name}
        badge={current.typeCode}
        status={{
          label: t(
            current.status === "ENABLED" ? "adminMeta.common.enabled" : "adminMeta.common.disabled",
          ),
          tone: current.status === "ENABLED" ? "success" : "muted",
          dot: true,
        }}
        actions={props.actions}
      />
      <RouteTabs
        ariaLabel={t("page.admin.woTypeDetail")}
        activeKey={props.activeKey}
        onNavigate={(to) => void navigate({ to })}
        tabs={[
          { key: "basic", label: t("admin.common.tabBasic"), to: base },
          { key: "form", label: t("page.admin.woTypeForm"), to: `${base}/form` },
        ]}
      />
      <div {...stylex.props(adminStyles.content)}>{props.children}</div>
    </div>
  );
}
