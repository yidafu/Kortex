import { Button, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { EMPTY_PERSON_FILTERS, usePersonsPage, useProxyConfigs } from "./api";
import type { Person, ProxyConfig } from "./api-types";
import { ProxyFormDialog } from "./proxy-form-dialog";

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
  const persons: Person[] = personsQuery.data?.items ?? [];
  const selected = persons.find((person) => String(person.id) === personId) ?? null;

  const proxiesQuery = useProxyConfigs(personId === "" ? null : Number(personId));
  const proxies: ProxyConfig[] = proxiesQuery.data ?? [];

  const proxyNameOf = (id: number): string => {
    const person = persons.find((entry) => entry.id === id);
    return person !== undefined ? `${person.name}（${person.username}）` : String(id);
  };

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / {t("nav.admin.org")} / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("org.proxies.title")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.inner)}>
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
            <div {...stylex.props(styles.block)}>
              {proxiesQuery.isPending ? (
                <span {...stylex.props(styles.empty)}>{t("org.common.loading")}</span>
              ) : proxies.length === 0 ? (
                <span {...stylex.props(styles.empty)}>{t("org.proxies.empty")}</span>
              ) : (
                <table {...stylex.props(styles.cols)}>
                  <thead>
                    <tr>
                      <th {...stylex.props(styles.colsTh)}>{t("org.proxies.colProxy")}</th>
                      <th {...stylex.props(styles.colsTh)}>{t("org.proxies.colStart")}</th>
                      <th {...stylex.props(styles.colsTh)}>{t("org.proxies.colEnd")}</th>
                      <th {...stylex.props(styles.colsTh)}>{t("org.proxies.reason")}</th>
                      <th {...stylex.props(styles.colsTh)}>{t("org.common.opCol")}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {proxies.map((proxy) => (
                      <tr key={proxy.id}>
                        <td {...stylex.props(styles.colsTd)}>
                          <span {...stylex.props(styles.badgeRow)}>
                            <Tag tone="primary">{proxyNameOf(proxy.proxyPersonId)}</Tag>
                          </span>
                        </td>
                        <td {...stylex.props(styles.colsTd, styles.mono)}>{proxy.startAt}</td>
                        <td {...stylex.props(styles.colsTd, styles.mono)}>
                          {proxy.endAt ?? <Tag tone="violet">{t("org.proxies.colEndOpen")}</Tag>}
                        </td>
                        <td {...stylex.props(styles.colsTd, styles.muted)}>
                          {proxy.reason ?? "—"}
                        </td>
                        <td>
                          <Button
                            size="sm"
                            variant="secondary"
                            onClick={() => setDialogTarget(proxy)}
                          >
                            {t("org.common.edit")}
                          </Button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </div>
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
