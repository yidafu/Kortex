import { useNavigate } from "@tanstack/react-router";
import { Button, Pagination, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useDictTypesPage } from "./api";
import { DictTypeCreateDialog } from "./dict-type-create-dialog";

// 字典类型列表页（管理区首项 /admin/dicts——原单页双页签拆分后本页只承载类型清单；
// 项维护迁 /admin/dicts/$dictKey 详情页，工单类型迁 /admin/wo-types 独立路由）。
// 建模工作台深链（?from=modeling）显示会话上下文条（照 /design/tables 先例——
// 会话第①步类型配置的资产维护落点）。
// 分页：GET /dict-types 契约带 page/size → 服务端分页（原全量扫描 + 触顶警示降级退役）。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  crumbbar: {
    alignItems: "center",
    display: "flex",
    gap: 10,
    padding: "8px 24px 0",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  sessionStrip: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12,
    gap: 10,
    height: 38,
    marginTop: 6,
    paddingInline: 24,
  },
  sessionCurrent: {
    color: "var(--kx-primary)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    padding: "16px 24px 8px",
  },
  p1: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 1560,
    margin: "0 auto",
    width: "100%",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    marginBottom: 10,
  },
  block: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    overflowX: "auto",
    padding: 12,
  },
  cols: {
    borderCollapse: "collapse",
    fontSize: 12.5,
    width: "100%",
  },
  colsTh: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    borderTopColor: "var(--kx-border)",
    borderTopStyle: "solid",
    borderTopWidth: 1,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    padding: "6px 8px",
    textAlign: "left",
  },
  colsTd: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    padding: "6px 8px",
    verticalAlign: "top",
  },
  mono: {
    fontFamily: "var(--kx-font-mono)",
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  nameCell: {
    fontWeight: 500,
    whiteSpace: "pre",
  },
  badgeRow: {
    alignItems: "center",
    display: "flex",
    gap: 4,
  },
  descCell: {
    color: "var(--kx-fg-muted)",
    whiteSpace: "pre-wrap",
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

export function AdminDictsListPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [createOpen, setCreateOpen] = useState(false);
  // 服务端分页态（翻页 = setState → queryKey 变化 → 真实 refetch；keepPreviousData 保持翻页平滑）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);

  const typesQuery = useDictTypesPage(page, pageSize);
  const all = typesQuery.data?.items ?? [];
  const total = typesQuery.data?.total ?? 0;
  const fromSession =
    typeof URLSearchParams !== "undefined" &&
    new URLSearchParams(typeof window !== "undefined" ? window.location.search : "").get("from") ===
      "modeling";

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>
          {fromSession ? "设计 / 业务建模会话 / " : "管理 / "}
        </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("nav.admin.dicts")}</span>
      </div>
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
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.p1)}>
          <div {...stylex.props(styles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
              {t("adminMeta.dicts.createDict")}
            </Button>
          </div>
          <div {...stylex.props(styles.block)}>
            {typesQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("adminMeta.common.loading")}</span>
            ) : all.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("adminMeta.dicts.noTypes")}</span>
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("adminMeta.common.nameLabel")}</th>
                    <th {...stylex.props(styles.colsTh)}>dict_key</th>
                    <th {...stylex.props(styles.colsTh)}>{t("adminMeta.dicts.structure")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("adminMeta.wotypes.statusLabel")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("adminMeta.common.description")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("adminMeta.dicts.manage")}</th>
                  </tr>
                </thead>
                <tbody>
                  {all.map((type) => (
                    <tr key={type.dictKey}>
                      <td {...stylex.props(styles.colsTd, styles.nameCell)}>{type.name}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{type.dictKey}</td>
                      <td>
                        <span {...stylex.props(styles.badgeRow)}>
                          <Tag tone={type.structure === "TREE" ? "violet" : "primary"}>
                            {t(
                              type.structure === "TREE"
                                ? "adminMeta.dicts.structureTree"
                                : "adminMeta.dicts.structureFlat",
                            )}
                          </Tag>
                        </span>
                      </td>
                      <td>
                        <span {...stylex.props(styles.badgeRow)}>
                          <Tag tone={type.status === "ENABLED" ? "success" : "muted"} dot>
                            {t(
                              type.status === "ENABLED"
                                ? "adminMeta.common.enabled"
                                : "adminMeta.common.disabled",
                            )}
                          </Tag>
                        </span>
                      </td>
                      <td {...stylex.props(styles.colsTd, styles.descCell)}>
                        {type.description ?? "—"}
                      </td>
                      <td>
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
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
          {total > 0 && (
            <Pagination
              page={page}
              pageSize={pageSize}
              total={total}
              onChange={(nextPage, nextPageSize) => {
                setPage(nextPage);
                setPageSize(nextPageSize);
              }}
              ariaLabel="字典类型分页"
            />
          )}
          <div {...stylex.props(styles.note)}>{t("adminMeta.dicts.ruleNote")}</div>
        </div>
      </div>
      {createOpen && <DictTypeCreateDialog onClose={() => setCreateOpen(false)} />}
    </div>
  );
}
