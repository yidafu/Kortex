import { useNavigate } from "@tanstack/react-router";
import { Button, Pagination, Select, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import {
  EMPTY_FILTERS,
  errText,
  useFormWidgetDetail,
  useFormWidgetMutations,
  useFormWidgetsPage,
} from "./api";
import type { WidgetFilters } from "./api";
import type { FormWidget } from "./api-types";
import { WidgetFormDialog } from "./widget-form-dialog";

// 组件注册表管理页（/admin/form-widgets——管理区导航「组件管理」，消费 D20 注册表契约
// /form-widgets 族：GET list / GET detail / POST register / PUT update / POST status）。
// D20 双通道并存口径（design.yaml /form-meta summary）：管理面面向组件治理（含 DISABLED 行
// 与 CRUD），渲染元数据消费走只读聚合 /form-meta（form-designer widget-panel 供给链）——
// 本页 query 键族 ["form-widgets", ...] 与 designer 页 ["form-meta"] 无键冲突。
// 写端点后端实现由并行代理在 kortex-design 落码，本页只消费契约（测试走 stubFetch 桩信封）。
// 分页：契约 listFormWidgets 带 page/size → 服务端分页（对齐 meta 页任务 2 口径）。
// 编辑权限（后端 40920 前端同构收敛）：CUSTOM/PLUGIN 可编辑——BUILTIN 编辑钮禁用态 + tooltip；
// PLUGIN 编辑仅 sort_no 可改（弹框内其余控件禁用）。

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
  filters: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 10,
  },
  filterSlot: { display: "inline-flex", width: 170 },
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
    flexWrap: "wrap",
    gap: 4,
  },
  opsRow: {
    alignItems: "center",
    display: "flex",
    gap: 4,
    whiteSpace: "nowrap",
  },
  textInput: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    boxSizing: "border-box",
    color: "var(--kx-fg)",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    height: 28,
    paddingInline: 8,
    width: "100%",
    ":focus": { outline: "none", borderColor: "var(--kx-border-2)" },
    ":focusVisible": {
      borderColor: "var(--kx-primary)",
      outline: "2px solid var(--kx-primary)",
      outlineOffset: 0,
    },
  },
  refsCell: {
    backgroundColor: "var(--kx-surface-2)",
    padding: "10px 12px",
  },
  refsGrid: { marginTop: 8 },
  linkBtn: {
    backgroundColor: "transparent",
    borderStyle: "none",
    borderWidth: 0,
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12.5,
    padding: 0,
    textDecoration: "underline",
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

const SOURCE_OPTIONS = [
  { value: "BUILTIN", labelKey: "widgets.sourceBuiltin" },
  { value: "CUSTOM", labelKey: "widgets.sourceCustom" },
  { value: "PLUGIN", labelKey: "widgets.sourcePlugin" },
] as const;

function sourceTone(source: FormWidget["source"]): "violet" | "primary" | "warning" {
  if (source === "BUILTIN") return "violet";
  if (source === "PLUGIN") return "warning";
  return "primary";
}

export function FormWidgetsAdminPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [filters, setFilters] = useState<WidgetFilters>(EMPTY_FILTERS);
  // 服务端分页态（翻页 = setState → queryKey 变化 → 真实 refetch；keepPreviousData 平滑翻页）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [formOpen, setFormOpen] = useState(false);
  const [editing, setEditing] = useState<FormWidget | null>(null);
  // 引用详情展开行（detail 端点才携带 references——清单行不含）
  const [refsKey, setRefsKey] = useState<string | null>(null);

  const listQuery = useFormWidgetsPage({ page, pageSize, filters });
  const { changeStatus } = useFormWidgetMutations();
  const refsQuery = useFormWidgetDetail(refsKey);

  const items = listQuery.data?.items ?? [];
  const total = listQuery.data?.total ?? 0;

  function applyFilters(next: WidgetFilters): void {
    setFilters(next);
    setPage(1);
  }

  async function toggleStatus(widget: FormWidget): Promise<void> {
    const nextStatus = widget.status === "ENABLED" ? "DISABLED" : "ENABLED";
    try {
      await changeStatus.mutateAsync({
        widgetKey: widget.widgetKey,
        body: { status: nextStatus, version: widget.versionNo },
      });
      toast(
        t("widgets.statusChangeOk", {
          action: t(
            nextStatus === "ENABLED" ? "widgets.statusEnableAction" : "widgets.statusDisableAction",
          ),
        }),
        "success",
      );
    } catch (e) {
      // 40921 = 默认组件不可停用——错误信封 code 随 errText 附加回显（`消息（40921）`）
      toast(errText(e), "danger");
    }
  }

  /** 引用详情展开行（GET /form-widgets/{widgetKey} 的 references 面） */
  function renderRefsRow(widget: FormWidget): ReactNode {
    if (refsKey !== widget.widgetKey) return null;
    const detail = refsQuery.data;
    return (
      <tr key={`${widget.widgetKey}-refs`}>
        <td {...stylex.props(styles.colsTd)} colSpan={8}>
          <div {...stylex.props(styles.refsCell)}>
            <span {...stylex.props(styles.muted)}>
              {t("widgets.refsTitle", { widgetKey: widget.widgetKey })}
            </span>
            {refsQuery.isPending ? (
              <div {...stylex.props(styles.refsGrid, styles.empty)}>{t("widgets.loading")}</div>
            ) : detail === null || detail === undefined ? (
              <div {...stylex.props(styles.refsGrid, styles.empty)}>
                {t("widgets.refsLoadFailed")}
              </div>
            ) : detail.references.length === 0 ? (
              <div {...stylex.props(styles.refsGrid, styles.empty)}>{t("widgets.refsEmpty")}</div>
            ) : (
              <>
                <div {...stylex.props(styles.refsGrid)}>
                  {t("widgets.refsCount", { count: detail.referenceCount })}
                </div>
                <table {...stylex.props(styles.cols, styles.refsGrid)}>
                  <thead>
                    <tr>
                      <th {...stylex.props(styles.colsTh)}>{t("widgets.refColForm")}</th>
                      <th {...stylex.props(styles.colsTh)}>{t("widgets.refColField")}</th>
                      <th {...stylex.props(styles.colsTh)}>{t("widgets.refColState")}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {detail.references.map((ref) => (
                      <tr key={`${ref.formKey}-${ref.fieldKey}`}>
                        <td {...stylex.props(styles.colsTd)}>
                          <button
                            type="button"
                            {...stylex.props(styles.linkBtn)}
                            title={`/design/forms/${ref.formKey}`}
                            onClick={() =>
                              void navigate({
                                to: "/design/forms/$formKey",
                                params: { formKey: ref.formKey },
                              })
                            }
                          >
                            {ref.formName ?? ref.formKey}
                          </button>
                        </td>
                        <td {...stylex.props(styles.colsTd, styles.mono)}>{ref.fieldKey}</td>
                        <td {...stylex.props(styles.colsTd, styles.muted)}>{ref.state ?? "—"}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </>
            )}
          </div>
        </td>
      </tr>
    );
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("nav.admin.widgets")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.p1)}>
          <div {...stylex.props(styles.toolrow)}>
            <Button
              size="sm"
              variant="primary"
              onClick={() => {
                setEditing(null);
                setFormOpen(true);
              }}
            >
              {t("widgets.register")}
            </Button>
          </div>
          <div {...stylex.props(styles.filters)}>
            <span {...stylex.props(styles.filterSlot)}>
              <Select
                value={filters.source}
                onChange={(next) => {
                  applyFilters({ ...filters, source: next as WidgetFilters["source"] });
                }}
                size="sm"
                ariaLabel={t("widgets.filterSource")}
                placeholder={t("widgets.sourceAll")}
                options={SOURCE_OPTIONS.map((opt) => ({
                  value: opt.value,
                  label: t(opt.labelKey),
                }))}
              />
            </span>
            <span {...stylex.props(styles.filterSlot)}>
              <Select
                value={filters.status}
                onChange={(next) => {
                  applyFilters({ ...filters, status: next as WidgetFilters["status"] });
                }}
                size="sm"
                ariaLabel={t("widgets.filterStatus")}
                placeholder={t("widgets.statusAll")}
                options={[
                  { value: "ENABLED", label: t("widgets.statusEnabled") },
                  { value: "DISABLED", label: t("widgets.statusDisabled") },
                ]}
              />
            </span>
            <span {...stylex.props(styles.filterSlot)}>
              <input
                value={filters.category}
                onChange={(e) => {
                  applyFilters({ ...filters, category: e.target.value });
                }}
                placeholder={t("widgets.filterCategory")}
                aria-label={t("widgets.filterCategory")}
                {...stylex.props(styles.textInput)}
              />
            </span>
            <span {...stylex.props(styles.filterSlot)}>
              <input
                value={filters.keyword}
                onChange={(e) => {
                  applyFilters({ ...filters, keyword: e.target.value });
                }}
                placeholder={t("widgets.filterKeyword")}
                aria-label={t("widgets.filterKeyword")}
                {...stylex.props(styles.textInput)}
              />
            </span>
          </div>
          <div {...stylex.props(styles.block)}>
            {listQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("widgets.loading")}</span>
            ) : items.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("widgets.noWidgets")}</span>
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colWidgetKey")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colName")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colSource")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colCategory")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colDataTypes")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colDefaultFor")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colStatus")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("widgets.colOps")}</th>
                  </tr>
                </thead>
                <tbody>
                  {items.flatMap((widget) => [
                    <tr key={widget.widgetKey}>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{widget.widgetKey}</td>
                      <td {...stylex.props(styles.colsTd, styles.nameCell)}>
                        <span {...stylex.props(styles.badgeRow)}>
                          {widget.name}
                          {(widget.defaultFor ?? []).length > 0 && (
                            <Tag tone="success">{t("widgets.defaultForBadge")}</Tag>
                          )}
                        </span>
                      </td>
                      <td>
                        <span {...stylex.props(styles.badgeRow)}>
                          <Tag tone={sourceTone(widget.source)}>{widget.source}</Tag>
                          {widget.source === "PLUGIN" && widget.pluginId !== null && (
                            <span {...stylex.props(styles.mono, styles.muted)}>
                              {widget.pluginId}
                            </span>
                          )}
                        </span>
                      </td>
                      <td {...stylex.props(styles.colsTd, styles.muted)}>
                        {widget.category ?? "—"}
                      </td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>
                        {widget.dataTypes.join(" · ")}
                      </td>
                      <td {...stylex.props(styles.colsTd)}>
                        {(widget.defaultFor ?? []).length === 0 ? (
                          <span {...stylex.props(styles.muted)}>—</span>
                        ) : (
                          <span {...stylex.props(styles.mono)}>
                            {(widget.defaultFor ?? []).join(" · ")}
                          </span>
                        )}
                      </td>
                      <td>
                        <span {...stylex.props(styles.badgeRow)}>
                          <Tag dot tone={widget.status === "ENABLED" ? "success" : "muted"}>
                            {t(
                              widget.status === "ENABLED"
                                ? "widgets.statusEnabled"
                                : "widgets.statusDisabled",
                            )}
                          </Tag>
                        </span>
                      </td>
                      <td>
                        <span {...stylex.props(styles.opsRow)}>
                          {widget.source === "BUILTIN" ? (
                            <span title={t("widgets.editDisabledHint")}>
                              <Button size="sm" variant="ghost" disabled>
                                {t("widgets.edit")}
                              </Button>
                            </span>
                          ) : (
                            <Button
                              size="sm"
                              variant="ghost"
                              onClick={() => {
                                setEditing(widget);
                                setFormOpen(true);
                              }}
                            >
                              {t("widgets.edit")}
                            </Button>
                          )}
                          <Button
                            size="sm"
                            variant="ghost"
                            disabled={changeStatus.isPending}
                            onClick={() => void toggleStatus(widget)}
                          >
                            {t(widget.status === "ENABLED" ? "widgets.disable" : "widgets.enable")}
                          </Button>
                          <Button
                            size="sm"
                            variant="ghost"
                            onClick={() => {
                              setRefsKey(refsKey === widget.widgetKey ? null : widget.widgetKey);
                            }}
                          >
                            {refsKey === widget.widgetKey
                              ? t("widgets.referencesClose")
                              : t("widgets.references")}
                          </Button>
                        </span>
                      </td>
                    </tr>,
                    renderRefsRow(widget),
                  ])}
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
              ariaLabel="组件注册表分页"
            />
          )}
          <div {...stylex.props(styles.note)}>{t("widgets.note")}</div>
        </div>
      </div>
      {formOpen && <WidgetFormDialog widget={editing} onClose={() => setFormOpen(false)} />}
    </div>
  );
}
