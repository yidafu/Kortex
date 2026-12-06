import { useNavigate } from "@tanstack/react-router";
import { Button, Empty, PageHeader, RouteTabs } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { useDictTypes } from "./api";
import type { DictType } from "./api-types";
import { adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 字典详情 scaffold（/admin/dicts/$dictKey 与 .../items 两页签共用——模板 B：
// PageHeader（显示名 + dictKey mono badge + 状态 Tag）+ RouteTabs（页签 = 子路由）。
// 取数 = 类型清单归并（复用 useDictTypes 缓存——清单/详情/页签同源翻新）。

const styles = stylex.create({
  loading: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

export function DictDetailScaffold(props: {
  /** 调用方自有 dictKey（页签子路由与 plain 路由是兄弟叶子——props 单源，不读受限 from） */
  dictKey: string;
  activeKey: "basic" | "items";
  actions?: ReactNode;
  children: ReactNode;
}) {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const typesQuery = useDictTypes();
  const current: DictType | null =
    (typesQuery.data ?? []).find((type) => type.dictKey === props.dictKey) ?? null;

  if (typesQuery.isPending) {
    return (
      <div {...stylex.props(adminStyles.page)}>
        <span {...stylex.props(styles.loading)}>{t("adminMeta.common.loading")}</span>
      </div>
    );
  }
  if (current === null) {
    return (
      <div {...stylex.props(adminStyles.page)}>
        <Empty
          text={t("adminMeta.dicts.notFound")}
          action={
            <Button
              size="sm"
              variant="secondary"
              onClick={() => void navigate({ to: "/admin/dicts" })}
            >
              {t("nav.item.admin.dicts")}
            </Button>
          }
        />
      </div>
    );
  }

  const base = `/admin/dicts/${props.dictKey}`;
  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={current.name}
        badge={current.dictKey}
        status={{
          label: t(
            current.status === "ENABLED" ? "adminMeta.common.enabled" : "adminMeta.common.disabled",
          ),
          tone: current.status === "ENABLED" ? "success" : "muted",
          dot: true,
        }}
        desc={t(
          current.structure === "TREE"
            ? "adminMeta.dicts.structureTree"
            : "adminMeta.dicts.structureFlat",
        )}
        actions={props.actions}
      />
      <RouteTabs
        ariaLabel={t("page.admin.dictDetail")}
        activeKey={props.activeKey}
        onNavigate={(to) => void navigate({ to })}
        tabs={[
          { key: "basic", label: t("admin.common.tabBasic"), to: base },
          { key: "items", label: t("page.admin.dictItems"), to: `${base}/items` },
        ]}
      />
      <div {...stylex.props(adminStyles.content)}>{props.children}</div>
    </div>
  );
}
