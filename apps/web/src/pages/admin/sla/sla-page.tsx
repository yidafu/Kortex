import { Button, DataTable, Dialog, PageHeader, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, slaUpsertOf, useSlaPolicies, useSlaPolicyMutations } from "./api";
import { PolicyFormDialog } from "./policy-form-dialog";
import type { SlaClockConfig, SlaPolicy } from "./api-types";
import { AdminCard, RowActions, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { fmtDateTime, isE2eName } from "../../../lib/fmt";

// SLA 策略清单页（/admin/sla/policies——子导航由左栏「SLA」分组承载（§6.3：删除顶层按钮伪页签），
// 后端 S1 策略 CRUD 已就绪。模板 A：PageHeader + DataTable（slaKey mono/名称/TTO/TTR/升级链/
// 状态/更新时间），行点击进 /admin/sla/policies/$slaKey 详情（policy-detail 三页签）。
// 清单 = 契约「资产数小全量返回」无分页参数——不接前端切片降级（口径：契约无 page/size，直接全量渲染）。
// 行操作 = 详情 / 编辑（CAS 40994 弹框回显）/ 启停（PUT 整行回填 + version）/ 删除（version CAS）。

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", flex: 1, minWidth: 0 },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    padding: "12px 24px 16px",
  },
  inner: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 1560,
    margin: "0 auto",
    width: "100%",
  },
  toolrow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8, marginBottom: 10 },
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
  cols: { borderCollapse: "collapse", fontSize: 12.5, width: "100%" },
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
  mono: { fontFamily: "var(--kx-font-mono)" },
  muted: { color: "var(--kx-fg-muted)" },
  nameCell: { fontWeight: 500 },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
  opsRow: { display: "flex", flexWrap: "wrap", gap: 4 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
  error: { color: "var(--kx-danger)", fontSize: 12, marginTop: 8 },
});

/** 口径摘要（TTO/TTR 列呈现——DURATION PT2H / AT 09:00 / ABSOLUTE） */
function clockText(clock: SlaClockConfig): string {
  if (clock.type === "DURATION") return `DURATION ${clock.duration ?? ""}`;
  if (clock.type === "AT") return `AT ${clock.at ?? ""}`;
  return "ABSOLUTE";
}

export function SlaPoliciesListPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const policiesQuery = useSlaPolicies();
  const { update, remove } = useSlaPolicyMutations();
  const [dialogTarget, setDialogTarget] = useState<SlaPolicy | null>(null);
  const [createOpen, setCreateOpen] = useState(false);
  const [removeTarget, setRemoveTarget] = useState<SlaPolicy | null>(null);
  const [opError, setOpError] = useState("");

  const rows = (policiesQuery.data ?? []).filter(
    (policy) => showE2eFromUrl() || !isE2eName(policy.slaKey, policy.name),
  );

  async function toggleStatus(policy: SlaPolicy): Promise<void> {
    setOpError("");
    const body = slaUpsertOf(policy, { enabled: !policy.enabled });
    try {
      await update.mutateAsync({ slaKey: policy.slaKey, body });
    } catch (e) {
      setOpError(errText(e));
    }
  }

  async function confirmRemove(): Promise<void> {
    if (removeTarget === null) return;
    setOpError("");
    try {
      await remove.mutateAsync({ slaKey: removeTarget.slaKey, version: removeTarget.versionNo });
      setRemoveTarget(null);
    } catch (e) {
      setOpError(errText(e));
    }
  }

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("nav.item.admin.sla.policies")}
        desc={t("admin.common.totalRows", { total: rows.length })}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
            {t("sla.policies.createPolicy")}
          </Button>
        }
      />
      <div {...stylex.props(styles.panel)}>
        <div>
          <AdminCard ariaLabel={t("nav.item.admin.sla.policies")}>
            <DataTable<SlaPolicy>
              ariaLabel={t("nav.item.admin.sla.policies")}
              loading={policiesQuery.isPending}
              rows={rows}
              rowKey={(policy) => policy.slaKey}
              empty={t("sla.policies.empty")}
              onRowClick={(policy) =>
                void navigate({
                  to: "/admin/sla/policies/$slaKey",
                  params: { slaKey: policy.slaKey },
                })
              }
              columns={[
                { key: "slaKey", label: t("sla.policies.colKey"), mono: true },
                {
                  key: "name",
                  label: t("sla.policies.colName"),
                  render: (policy) => (
                    <span {...stylex.props(adminStyles.nameCell)}>{policy.name}</span>
                  ),
                },
                {
                  key: "tto",
                  label: t("sla.policies.colTto"),
                  render: (policy) => (
                    <span {...stylex.props(adminStyles.mono)}>{clockText(policy.tto)}</span>
                  ),
                },
                {
                  key: "ttr",
                  label: t("sla.policies.colTtr"),
                  render: (policy) => (
                    <span {...stylex.props(adminStyles.mono)}>{clockText(policy.ttr)}</span>
                  ),
                },
                {
                  key: "escalationKey",
                  label: t("sla.policies.colEscalation"),
                  render: (policy) =>
                    policy.escalationKey !== null && policy.escalationKey !== undefined ? (
                      <Button
                        size="sm"
                        variant="secondary"
                        onClick={() => {
                          void navigate({
                            to: "/admin/sla/escalations/$escalationKey",
                            params: { escalationKey: policy.escalationKey ?? "" },
                          });
                        }}
                      >
                        {t("sla.policies.viewEscalation")}
                      </Button>
                    ) : (
                      <span {...stylex.props(adminStyles.muted)}>
                        {t("sla.policies.noEscalation")}
                      </span>
                    ),
                },
                {
                  key: "enabled",
                  label: t("sla.common.statusCol"),
                  render: (policy) => (
                    <Tag tone={policy.enabled ? "success" : "muted"} dot>
                      {t(policy.enabled ? "sla.common.enabled" : "sla.common.disabled")}
                    </Tag>
                  ),
                },
                {
                  key: "updateTime",
                  label: t("sla.policies.colUpdated"),
                  align: "right",
                  render: (policy) => (
                    <span {...stylex.props(adminStyles.muted)}>
                      {fmtDateTime(policy.updateTime)}
                    </span>
                  ),
                },
              ]}
              rowActions={(policy) => (
                <RowActions>
                  <Button size="sm" variant="secondary" onClick={() => setDialogTarget(policy)}>
                    {t("sla.common.edit")}
                  </Button>
                  <Button
                    size="sm"
                    variant="secondary"
                    disabled={update.isPending}
                    onClick={() => void toggleStatus(policy)}
                  >
                    {t(policy.enabled ? "sla.common.disable" : "sla.common.enable")}
                  </Button>
                  <Button size="sm" variant="secondary" onClick={() => setRemoveTarget(policy)}>
                    {t("sla.common.remove")}
                  </Button>
                </RowActions>
              )}
            />
          </AdminCard>
          {opError !== "" && (
            <div {...stylex.props(styles.error)} role="alert">
              {opError}
            </div>
          )}
        </div>
      </div>
      {createOpen && <PolicyFormDialog existing={null} onClose={() => setCreateOpen(false)} />}
      {dialogTarget !== null && (
        <PolicyFormDialog existing={dialogTarget} onClose={() => setDialogTarget(null)} />
      )}
      {removeTarget !== null && (
        <Dialog
          open
          onOpenChange={(open) => {
            if (!open) setRemoveTarget(null);
          }}
          title={t("sla.common.confirm")}
          width={440}
          footer={
            <div {...stylex.props(styles.footer)}>
              <Button variant="secondary" onClick={() => setRemoveTarget(null)}>
                {t("sla.common.cancel")}
              </Button>
              <Button
                variant="primary"
                disabled={remove.isPending}
                onClick={() => void confirmRemove()}
              >
                {t("sla.common.confirm")}
              </Button>
            </div>
          }
        >
          <div {...stylex.props(styles.empty)}>
            {t("sla.policies.deleteConfirm", { slaKey: removeTarget.slaKey })}
          </div>
        </Dialog>
      )}
    </div>
  );
}
