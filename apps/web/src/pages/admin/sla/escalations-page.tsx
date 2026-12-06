import { Button, Dialog, PageHeader, Table, TBody, Td, Th, THead, Tr, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate } from "@tanstack/react-router";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { escalationUpsertOf, errText, useEscalationMutations, useEscalations } from "./api";
import { EscalationFormDialog } from "./escalation-form-dialog";
import type { EscalationPolicy } from "./api-types";
import { fmtDateTime } from "../../../lib/fmt";

// 升级链清单页（/admin/sla/escalations——S1 链 CRUD 已就绪；档位编辑 = $escalationKey 编辑器深链）。
// 清单 = 契约「资产数小全量返回」无分页参数。行操作 = 编辑档位（编辑器深链）/ 启停（PUT 整行回填
// + version，40955 冲突页内回显）/ 删除（version CAS——引用退化为不执行升级链）。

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
  tdTop: { verticalAlign: "top" },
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
      <PageHeader
        title={t("nav.item.admin.sla.escalations")}
        desc={t("sla.common.totalRows", { total: rows.length })}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
            {t("sla.escalations.createEscalation")}
          </Button>
        }
      />
      <div>
        <div>
          <div {...stylex.props(styles.block)}>
            {escalationsQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("sla.common.loading")}</span>
            ) : rows.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("sla.escalations.empty")}</span>
            ) : (
              <Table>
                <THead>
                  <Tr>
                    <Th>{t("sla.escalations.colKey")}</Th>
                    <Th>{t("sla.escalations.colName")}</Th>
                    <Th>{t("sla.escalations.colTiers")}</Th>
                    <Th>{t("sla.common.statusCol")}</Th>
                    <Th>{t("sla.escalations.colUpdated")}</Th>
                    <Th>{t("sla.common.opCol")}</Th>
                  </Tr>
                </THead>
                <TBody>
                  {rows.map((policy: EscalationPolicy) => (
                    <Tr key={policy.escalationKey}>
                      <Td mono className={stylex.props(styles.tdTop).className}>
                        {policy.escalationKey}
                      </Td>
                      <Td className={stylex.props(styles.tdTop, styles.nameCell).className}>
                        {policy.name}
                      </Td>
                      <Td className={stylex.props(styles.tdTop).className}>
                        {policy.tiers.length}
                      </Td>
                      <Td className={stylex.props(styles.tdTop).className}>
                        <Tag tone={policy.enabled ? "success" : "muted"} dot>
                          {t(policy.enabled ? "sla.common.enabled" : "sla.common.disabled")}
                        </Tag>
                      </Td>
                      <Td className={stylex.props(styles.tdTop, styles.muted).className}>
                        {fmtDateTime(policy.updateTime)}
                      </Td>
                      <Td className={stylex.props(styles.tdTop).className}>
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
                      </Td>
                    </Tr>
                  ))}
                </TBody>
              </Table>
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
