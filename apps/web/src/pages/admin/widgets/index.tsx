import { useLocation, useNavigate, useSearch } from "@tanstack/react-router";
import {
  Button,
  DataTable,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  Select,
  Tag,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, useFormWidgetMutations, useFormWidgetsPage } from "./api";
import type { WidgetFilters } from "./api";
import type { FormWidget } from "./api-types";
import { WidgetFormDialog } from "./widget-form-dialog";
import { RowActions, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { isE2eName } from "../../../lib/fmt";

// 组件注册表管理页（/admin/widgets——消费 D20 注册表契约 /form-widgets 族：GET list /
// POST register / PUT update / POST status；详情与引用面迁 /admin/widgets/$widgetKey）。
// D20 双通道并存口径（design.yaml /form-meta summary）：管理面面向组件治理（含 DISABLED 行
// 与 CRUD），渲染元数据消费走只读聚合 /form-meta——本页 query 键族 ["form-widgets", ...]
// 与 designer 页 ["form-meta"] 无键冲突。
// URL 状态：keyword/status/page/size 进 URL（validateSearch listSearch 注册位）；source/category
// 不在 listSearch 位——本地态（applied 分离），随路由表扩位再收编。
// 写端点错误码：40920 来源越界 / 40921 默认组件不可停用 / 42238 封闭集不开放注册。

const styles = stylex.create({
  filterSlots: {
    alignItems: "flex-end",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
  },
  filterSlot: { display: "inline-flex", width: 170 },
});

const SOURCE_OPTIONS = [
  { value: "BUILTIN", labelKey: "widgets.sourceBuiltin" },
  { value: "CUSTOM", labelKey: "widgets.sourceCustom" },
  { value: "PLUGIN", labelKey: "widgets.sourcePlugin" },
] as const;

function sourceLabel(t: (key: string) => string, source: FormWidget["source"]): string {
  const hit = SOURCE_OPTIONS.find((opt) => opt.value === source);
  return hit !== undefined ? t(hit.labelKey) : source;
}

function sourceTone(source: FormWidget["source"]): "violet" | "primary" | "warning" {
  if (source === "BUILTIN") return "violet";
  if (source === "PLUGIN") return "warning";
  return "primary";
}

export function FormWidgetsAdminPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const search = useSearch({ from: "/admin/widgets" });

  // URL 态（keyword/status/page/size）+ 本地态（source/category——validateSearch 位外）
  const [keywordDraft, setKeywordDraft] = useState(search.keyword ?? "");
  const [sourceLocal, setSourceLocal] = useState<WidgetFilters["source"]>("");
  const [categoryLocal, setCategoryLocal] = useState("");
  const [formOpen, setFormOpen] = useState(false);
  const [editing, setEditing] = useState<FormWidget | null>(null);

  const page = search.page ?? 1;
  const pageSize = search.size ?? 20;
  const status = (search.status ?? "") as WidgetFilters["status"];
  const keyword = search.keyword ?? "";
  const filters: WidgetFilters = {
    source: sourceLocal,
    status,
    category: categoryLocal,
    keyword,
  };

  const listQuery = useFormWidgetsPage({ page, pageSize, filters });
  const { changeStatus } = useFormWidgetMutations();

  const items = (listQuery.data?.items ?? []).filter(
    (widget) => showE2eFromUrl() || !isE2eName(widget.widgetKey, widget.name),
  );
  const total = listQuery.data?.total ?? 0;

  function applySearch(next: { keyword?: string; status?: string; page?: number; size?: number }) {
    void navigate({
      to: "/admin/widgets",
      search: {
        ...(next.keyword !== undefined && next.keyword !== "" ? { keyword: next.keyword } : {}),
        ...(next.status !== undefined && next.status !== "" ? { status: next.status } : {}),
        ...(next.page !== undefined && next.page !== 1 ? { page: next.page } : {}),
        ...(next.size !== undefined && next.size !== 20 ? { size: next.size } : {}),
      },
    });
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

  void location.search; // showE2E 原始查询串随导航重读（showE2eFromUrl 直读 window.location）

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("nav.item.admin.widgets")}
        desc={t("admin.common.totalRows", { total })}
        actions={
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
        }
      />
      <FilterBar
        onQuery={() => applySearch({ keyword: keywordDraft.trim() })}
        onReset={() => {
          setKeywordDraft("");
          setSourceLocal("");
          setCategoryLocal("");
          applySearch({ keyword: "", status: "" });
        }}
      >
        <FilterField label={t("widgets.filterSource")}>
          <span {...stylex.props(styles.filterSlot)}>
            <Select
              value={sourceLocal}
              onChange={(next) => setSourceLocal(next as WidgetFilters["source"])}
              size="sm"
              ariaLabel={t("widgets.filterSource")}
              placeholder={t("widgets.sourceAll")}
              options={SOURCE_OPTIONS.map((opt) => ({ value: opt.value, label: t(opt.labelKey) }))}
            />
          </span>
        </FilterField>
        <FilterField label={t("widgets.filterStatus")}>
          <span {...stylex.props(styles.filterSlot)}>
            <Select
              value={status}
              onChange={(next) => applySearch({ status: next })}
              size="sm"
              ariaLabel={t("widgets.filterStatus")}
              placeholder={t("widgets.statusAll")}
              options={[
                { value: "ENABLED", label: t("widgets.statusEnabled") },
                { value: "DISABLED", label: t("widgets.statusDisabled") },
              ]}
            />
          </span>
        </FilterField>
        <FilterField label={t("widgets.filterCategory")}>
          <Input
            value={categoryLocal}
            onChange={setCategoryLocal}
            placeholder={t("widgets.filterCategory")}
            ariaLabel={t("widgets.filterCategory")}
            size="sm"
          />
        </FilterField>
        <FilterField label={t("widgets.filterKeyword")}>
          <Input
            value={keywordDraft}
            onChange={setKeywordDraft}
            placeholder={t("widgets.filterKeyword")}
            ariaLabel={t("widgets.filterKeyword")}
            size="sm"
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(adminStyles.content)}>
        <DataTable<FormWidget>
          ariaLabel={t("nav.item.admin.widgets")}
          loading={listQuery.isPending}
          rows={items}
          rowKey={(widget) => widget.widgetKey}
          empty={t("widgets.noWidgets")}
          onRowClick={(widget) =>
            void navigate({
              to: "/admin/widgets/$widgetKey",
              params: { widgetKey: widget.widgetKey },
            })
          }
          columns={[
            { key: "widgetKey", label: t("widgets.colWidgetKey"), mono: true },
            {
              key: "name",
              label: t("widgets.colName"),
              render: (widget) => (
                <span {...stylex.props(adminStyles.badgeRow)}>
                  <span {...stylex.props(adminStyles.nameCell)}>{widget.name}</span>
                  {(widget.defaultFor ?? []).length > 0 && (
                    <Tag tone="success">{t("widgets.defaultForBadge")}</Tag>
                  )}
                </span>
              ),
            },
            {
              key: "source",
              label: t("widgets.colSource"),
              render: (widget) => (
                <span {...stylex.props(adminStyles.badgeRow)}>
                  <Tag tone={sourceTone(widget.source)}>{sourceLabel(t, widget.source)}</Tag>
                  {widget.source === "PLUGIN" && widget.pluginId !== null && (
                    <span {...stylex.props(adminStyles.mono, adminStyles.muted)}>
                      {widget.pluginId}
                    </span>
                  )}
                </span>
              ),
            },
            {
              key: "dataTypes",
              label: t("widgets.colDataTypes"),
              render: (widget) => (
                <span {...stylex.props(adminStyles.mono)}>{widget.dataTypes.join(" · ")}</span>
              ),
            },
            {
              key: "defaultFor",
              label: t("widgets.colDefaultFor"),
              render: (widget) =>
                (widget.defaultFor ?? []).length === 0 ? (
                  <span {...stylex.props(adminStyles.muted)}>—</span>
                ) : (
                  <span {...stylex.props(adminStyles.mono)}>
                    {(widget.defaultFor ?? []).join(" · ")}
                  </span>
                ),
            },
            {
              key: "status",
              label: t("widgets.colStatus"),
              render: (widget) => (
                <Tag dot tone={widget.status === "ENABLED" ? "success" : "muted"}>
                  {t(
                    widget.status === "ENABLED"
                      ? "widgets.statusEnabled"
                      : "widgets.statusDisabled",
                  )}
                </Tag>
              ),
            },
            // 更新时间：清单行契约（FormWidget）暂无时间戳列——落「—」占位，随契约扩列补
            { key: "updateTime", label: t("messages.common.updatedCol"), align: "right" },
          ]}
          rowActions={(widget) => (
            <RowActions>
              <Button
                size="sm"
                variant="secondary"
                onClick={() =>
                  void navigate({
                    to: "/admin/widgets/$widgetKey",
                    params: { widgetKey: widget.widgetKey },
                  })
                }
              >
                {t("admin.widgets.detail")}
              </Button>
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
            </RowActions>
          )}
        />
        {total > 0 && (
          <Pagination
            page={page}
            pageSize={pageSize}
            total={total}
            onChange={(nextPage, nextPageSize) =>
              applySearch({ page: nextPage, size: nextPageSize })
            }
            ariaLabel="组件注册表分页"
          />
        )}
        <div {...stylex.props(adminStyles.note)}>{t("widgets.note")}</div>
      </div>
      {formOpen && <WidgetFormDialog widget={editing} onClose={() => setFormOpen(false)} />}
    </div>
  );
}
