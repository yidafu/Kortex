import { Button, Dialog, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { escalationUpsertOf, errText, useEscalationMutations, useEscalations } from "./api";
import { EscalationFormDialog } from "./escalation-form-dialog";
import type { EscalationPolicy } from "./api-types";

// 升级链清单页（/admin/sla/escalations——S1 链 CRUD 已就绪；档位编辑 = $escalationKey 编辑器深链）。
// 清单 = 契约「资产数小全量返回」无分页参数。行操作 = 编辑档位（编辑器深链）/ 启停（PUT 整行回填
// + version，40955 冲突页内回显）/ 删除（version CAS——引用退化为不执行升级链）。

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

export function EscalationsListPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const escalationsQuery = useEscalations();
  const { update, remove } = useEscalationMutations();
  const [createOpen, setCreateOpen] = useState(false);
  const [removeTarget, setRemoveTarget] = useState<EscalationPolicy | null>(null);
  const [opError, setOpError] = useState("");

  const rows = escalationsQuery.data ?? [];

  async function toggleStatus(policy: EscalationPolicy): Promise<void> {
    setOpError("");
    try {
      await update.mutateAsync({
        escalationKey: policy.escalationKey,
        body: escalationUpsertOf(policy, { enabled: !policy.enabled }),
      });
    } catch (e) {
      setOpError(errText(e));
    }
  }

  async function confirmRemove(): Promise<void> {
    if (removeTarget === null) return;
    setOpError("");
    try {
      await remove.mutateAsync({
        escalationKey: removeTarget.escalationKey,
        version: removeTarget.versionNo,
      });
      setRemoveTarget(null);
    } catch (e) {
      setOpError(errText(e));
    }
  }

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.sla")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("sla.escalations.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
          <div {...stylex.props(styles.toolrow)}>
            <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
              {t("sla.escalations.createEscalation")}
            </Button>
          </div>
          <div {...stylex.props(styles.block)}>
            {escalationsQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("sla.common.loading")}</span>
            ) : rows.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("sla.escalations.empty")}</span>
            ) : (
              <table {...stylex.props(styles.cols)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.escalations.colKey")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.escalations.colName")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.escalations.colTiers")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.common.statusCol")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.escalations.colUpdated")}</th>
                    <th {...stylex.props(styles.colsTh)}>{t("sla.common.opCol")}</th>
                  </tr>
                </thead>
                <tbody>
                  {rows.map((policy: EscalationPolicy) => (
                    <tr key={policy.escalationKey}>
                      <td {...stylex.props(styles.colsTd, styles.mono)}>{policy.escalationKey}</td>
                      <td {...stylex.props(styles.colsTd, styles.nameCell)}>{policy.name}</td>
                      <td {...stylex.props(styles.colsTd)}>{policy.tiers.length}</td>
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
                            onClick={() => {
                              void navigate({
                                to: "/admin/sla/escalations/$escalationKey",
                                params: { escalationKey: policy.escalationKey },
                              });
                            }}
                          >
                            {t("sla.escalations.editTiers")}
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
      {createOpen && <EscalationFormDialog onClose={() => setCreateOpen(false)} />}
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
            {t("sla.escalations.deleteConfirm", { escalationKey: removeTarget.escalationKey })}
          </div>
        </Dialog>
      )}
    </div>
  );
}
