import { Button, DataTable, PageHeader, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { EMPTY_PERSON_FILTERS, usePersonsPage, useProxyConfigs } from "./api";
import type { Person, ProxyConfig } from "./api-types";
import { ProxyFormDialog } from "./proxy-form-dialog";
import { AdminCard, adminStyles, showE2eFromUrl } from "../kit";
import { ensureAdminStrings } from "../strings";
import { isE2eName } from "../../../lib/fmt";

// 代理配置页（/admin/org/proxies——代理关系按人员配置：选人 → 清单 → 新建/编辑）。
// 契约 /proxy-configs 以 personId 为锚（query 必填）；人员候选 = 人员清单首页（size 50，
// 姓名序）——运行规模假设下选人走搜索过滤档，分页翻选随画像选择器批收编。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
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
    maxWidth: 1160,
    margin: "0 auto",
    width: "100%",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 10,
  },
  hint: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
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
  empty: {
    color: "var(--kx-fg-muted)",
    fontSize: 12.5,
  },
  badgeRow: {
    alignItems: "center",
    display: "flex",
    gap: 4,
  },
});

export function ProxiesPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const [personId, setPersonId] = useState("");
  const [dialogTarget, setDialogTarget] = useState<ProxyConfig | null>(null);
  const [createOpen, setCreateOpen] = useState(false);

  // 人员候选：首页 50 条（姓名排序靠契约 sort 白名单 name,asc）
  const personsQuery = usePersonsPage({
    page: 1,
    pageSize: 50,
    filters: { ...EMPTY_PERSON_FILTERS },
  });
  const persons: Person[] = (personsQuery.data?.items ?? []).filter(
    (person) => showE2eFromUrl() || !isE2eName(person.name, person.username),
  );
  const selected = persons.find((person) => String(person.id) === personId) ?? null;

  const proxiesQuery = useProxyConfigs(personId === "" ? null : Number(personId));
  const proxies: ProxyConfig[] = proxiesQuery.data ?? [];

  const proxyNameOf = (id: number): string => {
    const person = persons.find((entry) => entry.id === id);
    return person !== undefined ? `${person.name}（${person.username}）` : String(id);
  };

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader title={t("nav.item.admin.org.proxies")} desc={t("org.proxies.pickPersonHint")} />
      <div {...stylex.props(adminStyles.content)}>
        <div>
          <div {...stylex.props(styles.toolrow)}>
            <Select
              value={personId}
              onChange={(value) => {
                setPersonId(value);
                setDialogTarget(null);
              }}
              options={persons.map((person) => ({
                value: String(person.id),
                label: `${person.name}（${person.username}）`,
              }))}
              placeholder={t("org.proxies.pickPerson")}
              ariaLabel={t("org.proxies.pickPerson")}
              size="sm"
              width={280}
            />
            {selected !== null && (
              <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
                {t("org.proxies.addProxy")}
              </Button>
            )}
            <span {...stylex.props(styles.hint)}>{t("org.proxies.pickPersonHint")}</span>
          </div>
          {selected === null ? (
            personsQuery.isPending ? (
              <span {...stylex.props(styles.empty)}>{t("org.common.loading")}</span>
            ) : persons.length === 0 ? (
              <span {...stylex.props(styles.empty)}>{t("org.proxies.noPersons")}</span>
            ) : null
          ) : (
            <AdminCard ariaLabel={t("nav.item.admin.org.proxies")}>
              <DataTable<ProxyConfig>
                ariaLabel={t("nav.item.admin.org.proxies")}
                loading={proxiesQuery.isPending}
                rows={proxies}
                rowKey={(proxy) => String(proxy.id)}
                empty={t("org.proxies.empty")}
                columns={[
                  {
                    key: "proxyPersonId",
                    label: t("org.proxies.colProxy"),
                    render: (proxy) => <Tag tone="primary">{proxyNameOf(proxy.proxyPersonId)}</Tag>,
                  },
                  { key: "startAt", label: t("org.proxies.colStart"), mono: true },
                  {
                    key: "endAt",
                    label: t("org.proxies.colEnd"),
                    render: (proxy) =>
                      proxy.endAt === null || proxy.endAt === undefined ? (
                        <Tag tone="violet">{t("org.proxies.colEndOpen")}</Tag>
                      ) : (
                        <span {...stylex.props(adminStyles.mono)}>{proxy.endAt}</span>
                      ),
                  },
                  {
                    key: "reason",
                    label: t("org.proxies.reason"),
                    render: (proxy) => (
                      <span {...stylex.props(adminStyles.muted)}>{proxy.reason ?? "—"}</span>
                    ),
                  },
                ]}
                rowActions={(proxy) => (
                  <Button size="sm" variant="secondary" onClick={() => setDialogTarget(proxy)}>
                    {t("org.common.edit")}
                  </Button>
                )}
              />
            </AdminCard>
          )}
        </div>
      </div>
      {selected !== null && createOpen && (
        <ProxyFormDialog
          person={selected}
          existing={null}
          existingList={proxies}
          candidates={persons}
          onClose={() => setCreateOpen(false)}
        />
      )}
      {selected !== null && dialogTarget !== null && (
        <ProxyFormDialog
          person={selected}
          existing={dialogTarget}
          existingList={proxies}
          candidates={persons}
          onClose={() => setDialogTarget(null)}
        />
      )}
    </div>
  );
}
