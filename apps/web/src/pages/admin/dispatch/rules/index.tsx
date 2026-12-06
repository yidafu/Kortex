// 分派规则列表页（/admin/dispatch/rules——路由布局方案 §6.3 分派段：名称/状态/版本/描述/更新时间
// + 详情页签「概览/版本」；发布/停用/复制随详情页头）。模板 A：PageHeader + FilterBar + DataTable
// + Pagination；行点击进详情。状态色照 UI 规范 §6 启停两轴（发布 success/停用 muted/草稿 draft）。
// 分页/筛选暂用本地态——路由未挂（C1 主会话接线后 validateSearch listSearch 收编 URL）。
import {
  Button,
  DataTable,
  Dialog,
  FilterBar,
  FilterField,
  Input,
  PageHeader,
  Pagination,
  RowActions,
  Select,
  Tag,
  toast,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useSearch } from "@tanstack/react-router";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { isE2eName } from "../../../../lib/fmt";
import {
  errText,
  useDispatchersForPick,
  useDispatchRuleMutations,
  useDispatchRulesPage,
  type DispatchRule,
  type RuleFilters,
} from "./api";
import { CopyRuleDialog } from "./copy-dialog";
import { ruleStatusLabel, ruleStatusTone } from "./rule-shared";
import { ensureDispatchRulesStrings } from "./strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    display: "flex",
    flexDirection: "column",
    paddingBottom: 12,
  },
  hintRow: { color: "var(--kx-fg-muted)", fontSize: 12, padding: "8px 14px 0" },
  formCol: { display: "flex", flexDirection: "column", gap: 12 },
  fieldLabel: { color: "var(--kx-fg-muted)", display: "block", fontSize: 12, marginBottom: 4 },
  fieldError: { color: "var(--kx-danger)", fontSize: 12, marginTop: 4 },
  errorRow: {
    backgroundColor: "color-mix(in srgb, var(--kx-danger) 8%, transparent)",
    borderRadius: 8,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    marginTop: 12,
    padding: "8px 12px",
  },
  nameCell: { display: "flex", flexDirection: "column", gap: 2 },
  nameText: { fontWeight: 500 },
  keyMuted: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  actions: { alignItems: "center", display: "flex", gap: 8, justifyContent: "flex-end" },
});

const KEYPAD_RE = /^[a-z0-9]+(-[a-z0-9]+)*$/;

const statusOptions = [
  { value: "", label: "全部状态" },
  { value: "DRAFT", label: "草稿" },
  { value: "PUBLISHED", label: "已发布" },
  { value: "DISABLED", label: "已停用" },
];

export function DispatchRulesListPage() {
  ensureDispatchRulesStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  // ?showE2E=1 放行 E2E 命名空间数据（路由未挂——useSearch 宽松读取，C1 接线后语义不变）
  const search = useSearch({ strict: false }) as { showE2E?: string };
  const showE2E = search.showE2E === "1";

  const [draft, setDraft] = useState<RuleFilters>({ keyword: "", status: "" });
  const [applied, setApplied] = useState<RuleFilters>({ keyword: "", status: "" });
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);

  const query = useDispatchRulesPage(applied, page, pageSize, showE2E);
  const { remove } = useDispatchRuleMutations();

  const [createOpen, setCreateOpen] = useState(false);
  const [moreRow, setMoreRow] = useState<DispatchRule | null>(null);
  const [copyOpen, setCopyOpen] = useState<DispatchRule | null>(null);
  const [listError, setListError] = useState("");

  // E2E 数据卫生过滤（逐渲染直接派生——过滤开销页级可忽略，useMemo 依赖每渲染变更反而告警）
  const allRows = query.data?.items ?? [];
  const rows = showE2E ? allRows : allRows.filter((row) => !isE2eName(row.ruleKey, row.name));
  const hiddenCount = allRows.length - rows.length;
  const total = query.data?.total ?? 0;

  const applyFilters = (): void => {
    setApplied(draft);
    setPage(1);
  };
  const resetFilters = (): void => {
    const cleared: RuleFilters = { keyword: "", status: "" };
    setDraft(cleared);
    setApplied(cleared);
    setPage(1);
  };

  const openDetail = (row: DispatchRule): void => {
    void navigate({ to: `/admin/dispatch/rules/${row.id}` });
  };

  const deleteDraft = (row: DispatchRule): void => {
    setListError("");
    remove.mutate(row.id, {
      onSuccess: () => {
        toast(t("dispatchRules.list.deleteOk"), "success");
        setMoreRow(null);
      },
      onError: (err) => {
        setListError(errText(err));
        setMoreRow(null);
      },
    });
  };

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("nav.item.admin.dispatch.rules")}
        desc={t("dispatchRules.common.totalRows", { total })}
        actions={
          <Button variant="primary" onClick={() => setCreateOpen(true)}>
            {t("dispatchRules.list.create")}
          </Button>
        }
      />
      <FilterBar
        onQuery={applyFilters}
        onReset={resetFilters}
        queryLabel={t("dispatchRules.common.query")}
        resetLabel={t("dispatchRules.common.reset")}
      >
        <FilterField label={t("dispatchRules.list.filterKeyword")}>
          <Input
            value={draft.keyword}
            onChange={(value) => setDraft((prev) => ({ ...prev, keyword: value }))}
            ariaLabel={t("dispatchRules.list.filterKeyword")}
            placeholder="rule-key"
            mono
          />
        </FilterField>
        <FilterField label={t("dispatchRules.list.filterStatus")}>
          <Select
            value={draft.status}
            onChange={(value) =>
              setDraft((prev) => ({ ...prev, status: value as RuleFilters["status"] }))
            }
            options={statusOptions}
            ariaLabel={t("dispatchRules.list.filterStatus")}
          />
        </FilterField>
      </FilterBar>
      <div {...stylex.props(styles.card)}>
        <DataTable<DispatchRule>
          ariaLabel={t("nav.item.admin.dispatch.rules")}
          columns={[
            {
              key: "name",
              label: t("dispatchRules.list.colName"),
              render: (row) => (
                <div {...stylex.props(styles.nameCell)}>
                  <span {...stylex.props(styles.nameText)}>{row.name}</span>
                  <span {...stylex.props(styles.keyMuted)}>{row.ruleKey}</span>
                </div>
              ),
            },
            {
              key: "status",
              label: t("dispatchRules.list.colStatus"),
              render: (row) => (
                <Tag tone={ruleStatusTone(row.status)} dot>
                  {ruleStatusLabel(row.status)}
                </Tag>
              ),
            },
            {
              key: "version",
              label: t("dispatchRules.list.colVersion"),
              align: "right",
              mono: true,
            },
            {
              key: "updateTime",
              label: t("dispatchRules.list.colUpdateTime"),
              render: (row) => (row.updateTime ?? "").slice(0, 16).replace("T", " ") || "—",
            },
          ]}
          rows={rows}
          rowKey={(row) => String(row.id)}
          loading={query.isPending}
          empty={
            applied.keyword !== "" || applied.status !== ""
              ? t("dispatchRules.list.emptyFiltered")
              : t("dispatchRules.list.empty")
          }
          onRowClick={openDetail}
          rowActions={(row) => (
            <RowActions>
              <Button size="sm" variant="secondary" onClick={() => openDetail(row)}>
                {t("dispatchRules.common.edit")}
              </Button>
              <Button size="sm" variant="secondary" onClick={() => setMoreRow(row)}>
                {t("dispatchRules.common.more")}
              </Button>
            </RowActions>
          )}
        />
        {hiddenCount > 0 && (
          <div {...stylex.props(styles.hintRow)}>
            {t("dispatchRules.list.e2eHidden", { count: hiddenCount })}
          </div>
        )}
        {query.isError && (
          <div {...stylex.props(styles.errorRow)} role="alert">
            {t("dispatchRules.common.loadFailed", { message: errText(query.error) })}
          </div>
        )}
        <Pagination
          page={page}
          pageSize={pageSize}
          total={total}
          onChange={(nextPage, nextPageSize) => {
            setPage(nextPage);
            setPageSize(nextPageSize);
          }}
          ariaLabel={t("nav.item.admin.dispatch.rules")}
        />
      </div>
      {listError !== "" && (
        <div role="alert" {...stylex.props(styles.errorRow)}>
          {listError}
        </div>
      )}
      {createOpen && (
        <CreateRuleDialog
          onClose={() => {
            setCreateOpen(false);
          }}
        />
      )}
      {moreRow !== null && (
        <Dialog
          open
          title={t("dispatchRules.list.moreTitle")}
          hint={`${moreRow.ruleKey} · v${moreRow.version}`}
          width={420}
          onOpenChange={(open) => {
            if (!open) setMoreRow(null);
          }}
        >
          <div {...stylex.props(styles.formCol)}>
            {moreRow.status === "DRAFT" && (
              <Button
                variant="danger"
                disabled={remove.isPending}
                onClick={() => deleteDraft(moreRow)}
              >
                {t("dispatchRules.list.deleteDraft")}
              </Button>
            )}
            <Button variant="secondary" onClick={() => setCopyOpen(moreRow)}>
              {t("dispatchRules.list.copy")}
            </Button>
          </div>
        </Dialog>
      )}
      {copyOpen !== null && (
        <CopyRuleDialog
          rule={copyOpen}
          onClose={() => {
            setCopyOpen(null);
          }}
        />
      )}
    </div>
  );
}

/** 新建规则草稿弹框（契约 POST /dispatch-rules——最小草稿：单分派器步骤，编排进详情页调整） */
function CreateRuleDialog({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const catalog = useDispatchersForPick(true);
  const { create } = useDispatchRuleMutations();
  const [ruleKey, setRuleKey] = useState("");
  const [name, setName] = useState("");
  const [dispatcher, setDispatcher] = useState("");
  const [error, setError] = useState("");

  const catalogItems = catalog.data ?? [];
  const effectiveDispatcher = dispatcher !== "" ? dispatcher : (catalogItems[0]?.typeKey ?? "");

  const submit = (): void => {
    const key = ruleKey.trim();
    if (key === "") {
      setError(t("dispatchRules.list.createKeyRequired"));
      return;
    }
    if (!KEYPAD_RE.test(key)) {
      setError(t("dispatchRules.list.ruleKeyInvalid"));
      return;
    }
    if (name.trim() === "") {
      setError(t("dispatchRules.list.createNameRequired"));
      return;
    }
    setError("");
    create.mutate(
      {
        ruleKey: key,
        name: name.trim(),
        steps:
          effectiveDispatcher === ""
            ? []
            : [{ dispatcher: effectiveDispatcher, config: {}, op: "REPLACE" }],
      },
      {
        onSuccess: (rule) => {
          toast(t("dispatchRules.list.createOk"), "success");
          onClose();
          void navigate({ to: `/admin/dispatch/rules/${rule.id}` });
        },
        onError: (err) => {
          setError(errText(err));
        },
      },
    );
  };

  return (
    <Dialog
      open
      title={t("dispatchRules.list.createTitle")}
      width={480}
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      footer={
        <div {...stylex.props(styles.actions)}>
          <Button variant="secondary" onClick={onClose}>
            {t("dispatchRules.common.cancel")}
          </Button>
          <Button variant="primary" disabled={create.isPending} onClick={submit}>
            {t("dispatchRules.common.confirm")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(styles.formCol)}>
        <div>
          <label {...stylex.props(styles.fieldLabel)}>
            {t("dispatchRules.list.createKeyLabel")}
          </label>
          <Input
            value={ruleKey}
            onChange={setRuleKey}
            ariaLabel={t("dispatchRules.list.createKeyLabel")}
            mono
          />
        </div>
        <div>
          <label {...stylex.props(styles.fieldLabel)}>
            {t("dispatchRules.list.createNameLabel")}
          </label>
          <Input
            value={name}
            onChange={setName}
            ariaLabel={t("dispatchRules.list.createNameLabel")}
          />
        </div>
        <div>
          <label {...stylex.props(styles.fieldLabel)}>
            {t("dispatchRules.list.createStepLabel")}
          </label>
          <Select
            value={effectiveDispatcher}
            onChange={setDispatcher}
            ariaLabel={t("dispatchRules.list.createStepLabel")}
            options={catalogItems.map((item) => ({
              value: item.typeKey,
              label: `${item.title} · ${item.typeKey}`,
            }))}
            placeholder={t("dispatchRules.list.createStepPlaceholder")}
          />
          <div {...stylex.props(styles.fieldError)}>{t("dispatchRules.list.createStepHint")}</div>
        </div>
        {error !== "" && (
          <div role="alert" {...stylex.props(styles.fieldError)}>
            {error}
          </div>
        )}
      </div>
    </Dialog>
  );
}
