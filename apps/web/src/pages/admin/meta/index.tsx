import { useNavigate, useSearch } from "@tanstack/react-router";
import {
  Button,
  DataTable,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  Tag,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useDictTypesPage } from "./api";
import type { DictType } from "./api-types";
import { DictTypeCreateDialog } from "./dict-type-create-dialog";
import { AdminCard, RowActions, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { fmtDateTime, isE2eName } from "../../../lib/fmt";

// 字典类型列表页（/admin/dicts——模板 A 列表页：PageHeader + FilterBar + DataTable + URL 分页。
// 路由布局方案 §3.4：page/size/keyword 进 URL（validateSearch listSearch 已注册），刷新/回退/分享保态。
// 项维护迁 /admin/dicts/$dictKey/items 页签；建模工作台深链（?from=modeling）保留会话上下文条。

const styles = stylex.create({
  sessionStrip: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12,
    gap: 10,
    height: 38,
    marginBottom: 10,
    paddingInline: 12,
  },
  sessionCurrent: {
    color: "var(--kx-primary)",
    fontWeight: 500,
  },
});

export function AdminDictsListPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const search = useSearch({ from: "/admin/dicts" });
  const [createOpen, setCreateOpen] = useState(false);
  // 关键词草稿态（applied 分离——查询才落 URL，§5.1 筛选纪律）
  const [keywordDraft, setKeywordDraft] = useState(search.keyword ?? "");

  const page = search.page ?? 1;
  const pageSize = search.size ?? 20;
  const keyword = search.keyword ?? "";

  const typesQuery = useDictTypesPage(page, pageSize, keyword);
  const all = (typesQuery.data?.items ?? []).filter(
    (type) => showE2eFromUrl() || !isE2eName(type.dictKey, type.name),
  );
  const total = typesQuery.data?.total ?? 0;
  const fromSession = new URLSearchParams(window.location.search).get("from") === "modeling";

  function applySearch(next: { keyword?: string; page?: number; size?: number }): void {
    void navigate({
      to: "/admin/dicts",
      search: {
        ...(next.keyword !== undefined && next.keyword !== "" ? { keyword: next.keyword } : {}),
        ...(next.page !== undefined && next.page !== 1 ? { page: next.page } : {}),
        ...(next.size !== undefined && next.size !== 20 ? { size: next.size } : {}),
      },
    });
  }

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.dicts")}
        desc={t("admin.common.totalRows", { total })}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
            {t("adminMeta.dicts.createDict")}
          </Button>
        }
      />
      {fromSession && (
        <div {...stylex.props(styles.sessionStrip)} aria-label="建模会话上下文">
          <span {...stylex.props(styles.sessionCurrent)}>①类型配置（本页）</span>
          <span>›</span>
          <span>②表结构</span>
          <span>›</span>
          <span>③表单</span>
          <span>›</span>
          <span>④流程与绑定</span>
          <span>›</span>
          <span>⑤发布</span>
        </div>
      )}
      <FilterBar
        onQuery={() => applySearch({ keyword: keywordDraft.trim() })}
        onReset={() => {
          setKeywordDraft("");
          applySearch({ keyword: "" });
        }}
      >
        <FilterField label={t("adminMeta.dicts.keywordFilterLabel")}>
          <Input
            value={keywordDraft}
            onChange={setKeywordDraft}
            placeholder={t("adminMeta.dicts.keywordPlaceholder")}
            ariaLabel={t("adminMeta.dicts.keywordFilterLabel")}
            size="sm"
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(adminStyles.content)}>
        <AdminCard ariaLabel={t("nav.item.admin.dicts")}>
          <DataTable<DictType>
            ariaLabel={t("nav.item.admin.dicts")}
            loading={typesQuery.isPending}
            rows={all}
            rowKey={(type) => type.dictKey}
            empty={t("adminMeta.dicts.noTypes")}
            onRowClick={(type) =>
              void navigate({
                to: "/admin/dicts/$dictKey",
                params: { dictKey: type.dictKey },
              })
            }
            columns={[
              {
                key: "name",
                label: t("adminMeta.common.nameLabel"),
                render: (type) => <span {...stylex.props(adminStyles.nameCell)}>{type.name}</span>,
              },
              { key: "dictKey", label: "dict_key", mono: true },
              {
                key: "structure",
                label: t("adminMeta.dicts.structure"),
                render: (type) => (
                  <span {...stylex.props(adminStyles.badgeRow)}>
                    <Tag tone={type.structure === "TREE" ? "violet" : "primary"}>
                      {t(
                        type.structure === "TREE"
                          ? "adminMeta.dicts.structureTree"
                          : "adminMeta.dicts.structureFlat",
                      )}
                    </Tag>
                  </span>
                ),
              },
              {
                key: "status",
                label: t("adminMeta.wotypes.statusLabel"),
                render: (type) => (
                  <span {...stylex.props(adminStyles.badgeRow)}>
                    <Tag tone={type.status === "ENABLED" ? "success" : "muted"} dot>
                      {t(
                        type.status === "ENABLED"
                          ? "adminMeta.common.enabled"
                          : "adminMeta.common.disabled",
                      )}
                    </Tag>
                  </span>
                ),
              },
              // 项数：清单行契约（DictType）暂无 itemCount 字段——落「—」占位，随契约扩列补
              { key: "itemCount", label: t("adminMeta.dicts.itemCountCol"), align: "right" },
              {
                key: "updateTime",
                label: t("messages.common.updatedCol"),
                align: "right",
                render: (type) => (
                  <span {...stylex.props(adminStyles.muted)}>{fmtDateTime(type.updateTime)}</span>
                ),
              },
            ]}
            rowActions={(type) => (
              <RowActions>
                <Button
                  size="sm"
                  variant="secondary"
                  onClick={() =>
                    void navigate({
                      to: "/admin/dicts/$dictKey",
                      params: { dictKey: type.dictKey },
                    })
                  }
                >
                  {t("adminMeta.dicts.manage")}
                </Button>
              </RowActions>
            )}
          />
        </AdminCard>
        {total > 0 && (
          <Pagination
            page={page}
            pageSize={pageSize}
            total={total}
            onChange={(nextPage, nextPageSize) =>
              applySearch({ page: nextPage, size: nextPageSize })
            }
            ariaLabel="字典类型分页"
          />
        )}
        <div {...stylex.props(adminStyles.note)}>{t("adminMeta.dicts.ruleNote")}</div>
      </div>
      {createOpen && <DictTypeCreateDialog onClose={() => setCreateOpen(false)} />}
    </div>
  );
}
