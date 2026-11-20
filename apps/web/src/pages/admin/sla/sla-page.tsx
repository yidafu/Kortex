import { Button, Dialog, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, slaUpsertOf, useSlaPolicies, useSlaPolicyMutations } from "./api";
import { PolicyFormDialog } from "./policy-form-dialog";
import type { SlaClockConfig, SlaPolicy } from "./api-types";

// SLA 策略清单页（/admin/sla——管理区 landing，todo-list 任务 8a；后端 S1 策略 CRUD 已就绪）。
// 清单 = 契约「资产数小全量返回」无分页参数——不接前端切片降级（口径：契约无 page/size，直接全量渲染）。
// 行操作 = 编辑（CAS 40994 弹框回显）/ 启停（PUT 整行回填 + version）/ 升级链深链 / 删除（version CAS）。

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", flex: 1, minWidth: 0 },
  crumbbar: { alignItems: "center", display: "flex", gap: 10, padding: "8px 24px 0" },
  crumb: { color: "var(--kx-fg-muted)", fontSize: 12 },
  crumbCurrent: { color: "var(--kx-fg)", fontWeight: 500 },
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
  const { t } = useTranslation();
  const navigate = useNavigate();
  const policiesQuery = useSlaPolicies();
  const { update, remove } = useSlaPolicyMutations();
  const [dialogTarget, setDialogTarget] = useState<SlaPolicy | null>(null);
  const [createOpen, setCreateOpen] = useState(false);
  const [removeTarget, setRemoveTarget] = useState<SlaPolicy | null>(null);
  const [opError, setOpError] = useState("");

  const rows = policiesQuery.data ?? [];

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
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.sla")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("sla.policies.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <div {...stylex.props(styles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
              {t("sla.policies.createPolicy")}
            </Button>
            <Button
              size="sm"
              variant="secondary"
              onClick={() => {
                void navigate({ to: "/admin/sla/escalations" });
              }}
            >
              {t("sla.escalations.title")}
            </Button>
            <Button
              size="sm"
              variant="secondary"
              onClick={() => {
                void navigate({ to: "/admin/sla/executions" });
              }}
            >
              {t("sla.executions.title")}
            </Button>
            <Button
              size="sm"
              variant="secondary"
              onClick={() => {
                void navigate({ to: "/admin/sla/deadlines" });
              }}
            >
              {t("sla.deadlines.title")}
            </Button>
          </div>
          <div {...stylex.props(styles.block)}>
            {policiesQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("sla.common.loading")}</span>
            ) : rows.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("sla.policies.empty")}</span>
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.policies.colKey")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.policies.colName")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.policies.colTto")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.policies.colTtr")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.policies.colBreach")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.policies.colEscalation")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.common.statusCol")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.policies.colUpdated")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((policy: SlaPolicy) => (
                    <tr key={policy.slaKey}>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{policy.slaKey}</td>
                      <td {...stylex.props(styles.colsTd, styles.nameCell)}>{policy.name}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{clockText(policy.tto)}</td>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{clockText(policy.ttr)}</td>
                      <td {...stylex.props(styles.colsTd)}>
                        {t(`sla.policies.breach${policy.ttoBreachAction}`)}
                      </td>
                      <td {...stylex.props(styles.colsTd)}>
                        {policy.escalationKey !== null && policy.escalationKey !== undefined ? (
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
                          <span {...stylex.props(styles.muted)}>
                            {t("sla.policies.noEscalation")}
                          </span>
                        )}
                      </td>
                      <td>
                        <Tag tone={policy.enabled ? "success" : "muted"} dot>
                          {t(policy.enabled ? "sla.common.enabled" : "sla.common.disabled")}
                        </Tag>
                      </td>
                      <td {...stylex.props(styles.colsTd, styles.muted)}>
                        {policy.updateTime ?? "—"}
                      </td>
                      <td>
                        <div {...stylex.props(styles.opsRow)}>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => setDialogTarget(policy)}
                          >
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
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => setRemoveTarget(policy)}
                          >
                            {t("sla.common.remove")}
                          </Button>
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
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
