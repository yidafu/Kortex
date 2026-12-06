import { useLocation, useNavigate } from "@tanstack/react-router";
import { Button, Input, PageHeader } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useMemo, useState } from "react";
import type { OrgUnit } from "./api-types";
import { OrgFormDialog } from "./org-form-dialog";
import { OrgTree } from "./org-tree";
import { AdminCard, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { isE2eName } from "../../../lib/fmt";

// 组织架构页（/admin/org/units——列表 → 详情纪律：树项选中即进 /admin/org/units/$orgId
// 独立详情页（unit-detail.tsx），本页不再承载右栏详情（禁则 §7.10-3：详情留本地 state）。
// 保留写对话框入口：新建根组织（PageHeader 主操作）；子组织/编辑/移动/停用随详情页动作区。
// 树 = 懒加载（逐层取数）+ 搜索（名称/org_key 包含）+ E2E 命名空间过滤（?showE2E=1 放行）。

const styles = stylex.create({
  searchRow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    marginBottom: 10,
  },
  searchSlot: { display: "inline-flex", maxWidth: 320, width: "100%" },
});

export function OrgAdminPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const [createRootOpen, setCreateRootOpen] = useState(false);
  const [keyword, setKeyword] = useState("");

  /** 树渲染过滤：E2E 命名空间默认隐藏 + 关键词包含（懒加载树只滤已加载层——层取数随 queryKey 缓存） */
  const match = useMemo(() => {
    const showE2e = showE2eFromUrl();
    void location.search; // showE2E 原始查询串随导航重读
    const kw = keyword.trim().toLowerCase();
    return (unit: OrgUnit): boolean => {
      if (!showE2e && isE2eName(unit.name, unit.orgKey)) return false;
      if (kw === "") return true;
      return unit.name.toLowerCase().includes(kw) || unit.orgKey.toLowerCase().includes(kw);
    };
  }, [keyword, location.search]);

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.org.units")}
        desc={t("org.home.pickHint")}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateRootOpen(true)}>
            {t("org.home.createRoot")}
          </Button>
        }
      />
      <div {...stylex.props(styles.searchRow)}>
        <span {...stylex.props(styles.searchSlot)}>
          <Input
            value={keyword}
            onChange={setKeyword}
            placeholder={t("admin.org.treeSearchPlaceholder")}
            ariaLabel={t("admin.org.treeSearch")}
            size="sm"
          />
        </span>
      </div>
      <div {...stylex.props(adminStyles.content)}>
        <AdminCard ariaLabel={t("nav.item.admin.org.units")}>
          <OrgTree
            selectedId={null}
            onSelect={(unit) =>
              void navigate({ to: "/admin/org/units/$orgId", params: { orgId: String(unit.id) } })
            }
            match={match}
          />
        </AdminCard>
        <div {...stylex.props(adminStyles.note)}>{t("org.home.pickHint")}</div>
      </div>
      {createRootOpen && (
        <OrgFormDialog parent={null} existing={null} onClose={() => setCreateRootOpen(false)} />
      )}
    </div>
  );
}
