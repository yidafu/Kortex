import {
  Button,
  Empty,
  Input,
  PageHeader,
  Pagination,
  Table,
  TBody,
  Td,
  Th,
  THead,
  Tr,
  Tag,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, isNotImplemented, useEscalationExecutionsPage } from "./api";

// 档位执行记录查询页（/admin/sla/executions——契约先行，后端实现随 S4 升级链执行批）。
// 消费形态 = 按契约查询（businessKey/escalationKey 至少其一 + page/size 服务端分页）；
// 后端 50101 → Empty 降级态「实现随 S4」不判错死循环（retry: false 口径在 api 层 query 上
// 以 isNotImplemented 呈现降级，查询不自动重试 501）。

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
  filterbar: {
    alignItems: "flex-end",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 10,
  },
  fieldCol: { display: "flex", flexDirection: "column", gap: 4 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  tdTop: { verticalAlign: "top" },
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
  muted: { color: "var(--kx-fg-muted)" },
  error: { color: "var(--kx-danger)", fontSize: 12, marginTop: 8 },
});

export function EscalationExecutionsPage() {
  const { t } = useTranslation();
  const [businessKeyInput, setBusinessKeyInput] = useState("");
  const [escalationKeyInput, setEscalationKeyInput] = useState("");
  // applied 分离（C8 数据查询页先例——回车/按钮点击才发请求）
  const [applied, setApplied] = useState<{ businessKey: string; escalationKey: string } | null>(
    null,
  );
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const [guardHint, setGuardHint] = useState("");

  const enabled =
    applied !== null && (applied.businessKey.trim() !== "" || applied.escalationKey.trim() !== "");
  const query = useEscalationExecutionsPage({
    businessKey: applied?.businessKey ?? "",
    escalationKey: applied?.escalationKey ?? "",
    page,
    pageSize,
    enabled,
  });

  const rows = query.data?.items ?? [];
  const total = query.data?.total ?? 0;
  const notImplemented = query.isError && isNotImplemented(query.error);

  function applyQuery(): void {
    setGuardHint("");
    const businessKey = businessKeyInput.trim();
    const escalationKey = escalationKeyInput.trim();
    if (businessKey === "" && escalationKey === "") {
      setGuardHint(t("sla.executions.filterRequired"));
      return;
    }
    setPage(1);
    setApplied({ businessKey, escalationKey });
  }

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("nav.item.admin.sla.executions")}
        desc={t("sla.executions.filterHint")}
      />
      <div style={{ paddingTop: 12 }}>
        <div>
          <div {...stylex.props(styles.filterbar)}>
            <div {...stylex.props(styles.fieldCol)}>
              <span {...stylex.props(styles.fieldLabel)}>
                {t("sla.executions.filterBusinessKey")}
              </span>
              <Input
                value={businessKeyInput}
                onChange={setBusinessKeyInput}
                ariaLabel={t("sla.executions.filterBusinessKey")}
                mono
                size="sm"
                width={240}
                onKeyDown={(e) => {
                  if (e.key === "Enter") applyQuery();
                }}
              />
            </div>
            <div {...stylex.props(styles.fieldCol)}>
              <span {...stylex.props(styles.fieldLabel)}>
                {t("sla.executions.filterEscalationKey")}
              </span>
              <Input
                value={escalationKeyInput}
                onChange={setEscalationKeyInput}
                ariaLabel={t("sla.executions.filterEscalationKey")}
                mono
                size="sm"
                width={240}
                onKeyDown={(e) => {
                  if (e.key === "Enter") applyQuery();
                }}
              />
            </div>
            <Button size="sm" variant="primary" onClick={applyQuery}>
              {t("sla.common.query")}
            </Button>
            <span {...stylex.props(styles.muted, styles.fieldLabel)}>
              {t("sla.executions.filterHint")}
            </span>
          </div>
          <div {...stylex.props(styles.block)}>
            {notImplemented ? (
              <Empty text={t("sla.executions.notImplemented")} />
            ) : query.isError ? (
              <div {...stylex.props(styles.error)} role="alert">
                {t("sla.executions.queryFailed", { message: errText(query.error) })}
              </div>
            ) : applied === null || !enabled ? (
              <Empty text={t("sla.executions.initialEmpty")} />
            ) : query.isPending ? (
              <span {...stylex.props(styles.muted)}>{t("sla.common.loading")}</span>
            ) : rows.length === 0 ? (
              <Empty text={t("sla.executions.emptyResult")} />
            ) : (
              <Table>
                <THead>
                  <Tr>
                    <Th>{t("sla.executions.colId")}</Th>
                    <Th>{t("sla.executions.colEscalation")}</Th>
                    <Th>{t("sla.executions.colObject")}</Th>
                    <Th>{t("sla.executions.colTier")}</Th>
                    <Th>{t("sla.executions.colTrigger")}</Th>
                    <Th>{t("sla.executions.colAction")}</Th>
                    <Th>{t("sla.executions.colTargets")}</Th>
                    <Th>{t("sla.executions.colStatus")}</Th>
                    <Th>{t("sla.executions.colDetail")}</Th>
                    <Th>{t("sla.executions.colExecutedAt")}</Th>
                  </Tr>
                </THead>
                <TBody>
                  {rows.map((row) => (
                    <Tr key={row.id}>
                      <Td mono className={stylex.props(styles.tdTop).className}>
                        {row.id}
                      </Td>
                      <Td mono className={stylex.props(styles.tdTop).className}>
                        {row.escalationKey}
                      </Td>
                      <Td className={stylex.props(styles.tdTop).className}>
                        {row.objectType} {row.businessKey ?? row.objectKey}
                      </Td>
                      <Td className={stylex.props(styles.tdTop).className}>{row.tierIndex}</Td>
                      <Td mono className={stylex.props(styles.tdTop).className}>
                        {row.triggerType}
                      </Td>
                      <Td mono className={stylex.props(styles.tdTop).className}>
                        {row.action}
                      </Td>
                      <Td className={stylex.props(styles.tdTop, styles.muted).className}>
                        {(row.targets ?? []).join("、") || "—"}
                      </Td>
                      <Td className={stylex.props(styles.tdTop).className}>
                        <Tag
                          tone={
                            row.status === "SUCCESS"
                              ? "success"
                              : row.status === "FAILED"
                                ? "danger"
                                : "muted"
                          }
                        >
                          {t(`sla.executions.status${row.status}`)}
                        </Tag>
                      </Td>
                      <Td className={stylex.props(styles.tdTop, styles.muted).className}>
                        {row.detail ?? "—"}
                      </Td>
                      <Td className={stylex.props(styles.tdTop, styles.muted).className}>
                        {row.executedAt}
                      </Td>
                    </Tr>
                  ))}
                </TBody>
              </Table>
            )}
          </div>
          {guardHint !== "" && (
            <div {...stylex.props(styles.error)} role="alert">
              {guardHint}
            </div>
          )}
          {enabled && !query.isError && total > 0 && (
            <Pagination
              page={page}
              pageSize={pageSize}
              total={total}
              onChange={(nextPage, nextPageSize) => {
                setPage(nextPage);
                setPageSize(nextPageSize);
              }}
              ariaLabel={t("sla.executions.title")}
            />
          )}
        </div>
      </div>
    </div>
  );
}
