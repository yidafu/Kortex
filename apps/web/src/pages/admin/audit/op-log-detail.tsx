// 操作日志详情页（/admin/audit/op-logs/$id——模板 B 双栏：主区 = 基本信息 + 字段级变更明细
// + 表单数据变更（row 级四态：插行/删行/列更新/主记录切换；掩码列显示「已脱敏」——审计域
// 掩码内建规则 fail-safe，before/after 均落掩码后值）；rail = 操作上下文（actor/耗时）+
// traceId 深链轨迹页。
import { i18next } from "@kortex/i18n";
import {
  DetailGrid,
  Empty,
  KeyCap,
  LinkButton,
  PageHeader,
  Panel,
  Table,
  TBody,
  Td,
  Th,
  THead,
  Tr,
  Tag,
} from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useNavigate, useParams } from "@tanstack/react-router";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { errText, useOpLogDetail } from "./api";
import type { FormDataChangeRow, OpDetailRow, OperationLog } from "./api-types";
import { ensureAuditStrings } from "./strings";

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", minWidth: 0 },
  stack: { display: "flex", flexDirection: "column", gap: 12 },
  kvGrid: {
    display: "grid",
    gap: "8px 24px",
    gridTemplateColumns: "repeat(2, minmax(0, 1fr))",
    "@media (max-width: 1279px)": { gridTemplateColumns: "minmax(0, 1fr)" },
  },
  kvItem: { display: "flex", flexDirection: "column", gap: 2, minWidth: 0 },
  kvLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  kvValue: { fontSize: 13, minWidth: 0, overflowWrap: "anywhere" },
  muted: { color: "var(--kx-fg-muted)" },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  maskedCell: { color: "var(--kx-fg-muted)", fontSize: 12, fontStyle: "italic" },
  railStack: { display: "flex", flexDirection: "column", gap: 12 },
  errorBlock: {
    backgroundColor: "color-mix(in srgb, var(--kx-danger) 8%, transparent)",
    borderRadius: 8,
    color: "var(--kx-danger)",
    fontSize: 12.5,
    marginTop: 12,
    padding: "8px 12px",
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 8,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 10px",
  },
  traceRow: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
});

export function OpLogDetailPage() {
  ensureAuditStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const id = useLogId();
  const detailQuery = useOpLogDetail(id);

  if (detailQuery.isPending) {
    return (
      <div {...stylex.props(styles.page)}>
        <span {...stylex.props(styles.muted)}>{t("audit.common.loading")}</span>
      </div>
    );
  }
  if (detailQuery.isError || detailQuery.data === undefined) {
    return (
      <div {...stylex.props(styles.page)}>
        <Empty text={t("audit.common.notFound")} />
        {detailQuery.isError && (
          <div role="alert" {...stylex.props(styles.errorBlock)}>
            {errText(detailQuery.error)}
          </div>
        )}
      </div>
    );
  }

  const log = detailQuery.data.log;
  const traceId = log.traceId ?? null;

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={log.opType}
        status={{
          label: t(`audit.opResult.${log.opResult}`),
          tone: log.opResult === "SUCCESS" ? "success" : "danger",
          dot: true,
        }}
        badge={log.businessKey ?? `#${log.id}`}
        backLabel={t("audit.detail.backToList")}
        onBack={() => {
          void navigate({ to: "/admin/audit/op-logs" });
        }}
        desc={
          <span {...stylex.props(styles.traceRow)}>
            {`${t(`audit.logType.${log.logType}`)} · ${fmt(log.createdAt)}`}
            {traceId !== null && (
              <>
                {" · "}
                <KeyCap tone="primary">{traceId}</KeyCap>
                <LinkButton
                  size="sm"
                  onClick={() => {
                    void navigate({ to: `/admin/audit/traces/${traceId}` });
                  }}
                  aria-label={t("audit.detail.openTrace")}
                >
                  {t("audit.detail.openTrace")}
                </LinkButton>
              </>
            )}
          </span>
        }
      />
      <DetailGrid
        rail={
          <div {...stylex.props(styles.railStack)}>
            <Panel title={t("audit.detail.contextTitle")}>
              <div {...stylex.props(styles.kvGrid)}>
                <ContextCell
                  label={t("audit.list.colActor")}
                  value={log.actorName}
                  sub={log.actorKey}
                />
                <ContextCell
                  label={t("audit.detail.colActorSource")}
                  value={t(`audit.actorSource.${log.actorSource}`)}
                />
                {log.sourceSystem !== null && log.sourceSystem !== undefined && (
                  <ContextCell label={t("audit.detail.colSourceSystem")} value={log.sourceSystem} />
                )}
                <ContextCell label={t("audit.detail.colCreatedAt")} value={fmt(log.createdAt)} />
                <ContextCell
                  label={t("audit.detail.colDuration")}
                  value={
                    log.durationMs !== null && log.durationMs !== undefined
                      ? `${log.durationMs} ms`
                      : "—"
                  }
                />
              </div>
            </Panel>
          </div>
        }
      >
        <div {...stylex.props(styles.stack)}>
          <BasicInfoPanel log={log} />
          <ChangesPanel rows={detailQuery.data.details} />
          <DataChangesPanel rows={detailQuery.data.dataChanges} />
        </div>
      </DetailGrid>
    </div>
  );
}

function useLogId(): number | null {
  const params = useParams({ strict: false }) as Record<string, string | undefined>;
  const id = Number(params.id);
  return Number.isFinite(id) && id > 0 ? id : null;
}

function ContextCell({ label, value, sub }: { label: string; value: string; sub?: string }) {
  return (
    <div {...stylex.props(styles.kvItem)}>
      <span {...stylex.props(styles.kvLabel)}>{label}</span>
      <span {...stylex.props(styles.kvValue)}>
        {value}
        {sub !== undefined && <span {...stylex.props(styles.muted, styles.mono)}> {sub}</span>}
      </span>
    </div>
  );
}

function BasicInfoPanel({ log }: { log: OperationLog }) {
  ensureAuditStrings();
  const { t } = useTranslation();
  const cells: { label: string; value: ReactNode }[] = [
    { label: t("audit.detail.colLogType"), value: t(`audit.logType.${log.logType}`) },
    { label: t("audit.detail.colOpType"), value: log.opType },
    {
      label: t("audit.detail.colOpResult"),
      value: (
        <Tag tone={log.opResult === "SUCCESS" ? "success" : "danger"} dot>
          {t(`audit.opResult.${log.opResult}`)}
        </Tag>
      ),
    },
    { label: t("audit.detail.colErrorCode"), value: log.errorCode ?? "—" },
    { label: t("audit.detail.colErrorMessage"), value: log.errorMessage ?? "—" },
    { label: t("audit.list.colTarget"), value: log.businessKey ?? "—" },
    { label: t("audit.detail.colBizType"), value: log.bizType ?? "—" },
    {
      label: t("audit.detail.colFormKey"),
      value:
        log.formKey !== null && log.formKey !== undefined
          ? `${log.formKey}${log.formVersion !== null && log.formVersion !== undefined ? ` · v${log.formVersion}` : ""}`
          : "—",
    },
    { label: t("audit.detail.colIp"), value: log.ip ?? "—" },
    { label: t("audit.detail.colUserAgent"), value: log.userAgent ?? "—" },
    { label: t("audit.detail.colSourceSystem"), value: log.sourceSystem ?? "—" },
    {
      label: t("audit.detail.colActorSource"),
      value: t(`audit.actorSource.${log.actorSource}`),
    },
  ];
  return (
    <Panel title={t("audit.detail.basicTitle")}>
      <div {...stylex.props(styles.kvGrid)}>
        {cells.map((cell) => (
          <div key={cell.label} {...stylex.props(styles.kvItem)}>
            <span {...stylex.props(styles.kvLabel)}>{cell.label}</span>
            <span {...stylex.props(styles.kvValue)}>{cell.value}</span>
          </div>
        ))}
      </div>
    </Panel>
  );
}

const changeTone: Record<OpDetailRow["changeType"], "success" | "primary" | "muted" | "warning"> = {
  ADD: "success",
  UPDATE: "primary",
  REMOVE: "muted",
  SWITCH: "warning",
};

function ChangesPanel({ rows }: { rows: OpDetailRow[] }) {
  ensureAuditStrings();
  const { t } = useTranslation();
  if (rows.length === 0) {
    return (
      <Panel title={t("audit.detail.changesTitle")}>
        <Empty text={t("audit.detail.emptyChanges")} />
      </Panel>
    );
  }
  return (
    <Panel title={t("audit.detail.changesTitle")}>
      <Table>
        <THead>
          <Tr>
            <Th>{t("audit.detail.colField")}</Th>
            <Th>{t("audit.detail.colChangeType")}</Th>
            <Th>{t("audit.detail.colBefore")}</Th>
            <Th>{t("audit.detail.colAfter")}</Th>
          </Tr>
        </THead>
        <TBody>
          {rows.map((row, index) => (
            <Tr key={row.id ?? `${row.fieldPath}-${index}`}>
              <Td mono>
                {row.fieldPath}
                {row.fieldLabel !== null && row.fieldLabel !== undefined && (
                  <span {...stylex.props(styles.muted)}> {row.fieldLabel}</span>
                )}
              </Td>
              <Td>
                <Tag tone={changeTone[row.changeType]} dot>
                  {t(`audit.detail.change${row.changeType}`)}
                </Tag>
              </Td>
              <Td mono>{valueCell(row.beforeValue, row.masked)}</Td>
              <Td mono>{valueCell(row.afterValue, row.masked)}</Td>
            </Tr>
          ))}
        </TBody>
      </Table>
      <div {...stylex.props(styles.note)}>{i18next.t("audit.detail.maskNote")}</div>
    </Panel>
  );
}

const dataChangeTone: Record<
  FormDataChangeRow["changeType"],
  "success" | "danger" | "primary" | "warning"
> = {
  ROW_INSERT: "success",
  ROW_DELETE: "danger",
  COLUMN_UPDATE: "primary",
  MAIN_ROW_SWITCH: "warning",
};

function DataChangesPanel({ rows }: { rows: FormDataChangeRow[] }) {
  ensureAuditStrings();
  const { t } = useTranslation();
  if (rows.length === 0) {
    return (
      <Panel title={t("audit.detail.dataChangesTitle")}>
        <Empty text={t("audit.detail.emptyDataChanges")} />
      </Panel>
    );
  }
  return (
    <Panel title={t("audit.detail.dataChangesTitle")}>
      <Table>
        <THead>
          <Tr>
            <Th>{t("audit.detail.colTable")}</Th>
            <Th>{t("audit.detail.colRow")}</Th>
            <Th>{t("audit.detail.colColumn")}</Th>
            <Th>{t("audit.detail.colChangeType")}</Th>
            <Th>{t("audit.detail.colBefore")}</Th>
            <Th>{t("audit.detail.colAfter")}</Th>
          </Tr>
        </THead>
        <TBody>
          {rows.map((row, index) => (
            <Tr key={row.id ?? `${row.tableName}-${row.rowKey}-${row.columnName}-${index}`}>
              <Td mono>{row.tableName}</Td>
              <Td mono>{row.rowKey}</Td>
              <Td mono>
                {row.columnName}
                {row.fieldLabel !== null && row.fieldLabel !== undefined && (
                  <span {...stylex.props(styles.muted)}> {row.fieldLabel}</span>
                )}
              </Td>
              <Td>
                <Tag tone={dataChangeTone[row.changeType]} dot>
                  {t(`audit.detail.dataChange${row.changeType}`)}
                </Tag>
              </Td>
              <Td mono>{valueCell(row.beforeValue, row.masked)}</Td>
              <Td mono>{valueCell(row.afterValue, row.masked)}</Td>
            </Tr>
          ))}
        </TBody>
      </Table>
      <div {...stylex.props(styles.note)}>{i18next.t("audit.detail.maskNote")}</div>
    </Panel>
  );
}

/** 值单元格：掩码行显示「已脱敏」（审计域掩码内建规则——before/after 均脱敏后值），空值「—」 */
function valueCell(value: string | null | undefined, masked?: boolean): ReactNode {
  if (masked === true) {
    return <span {...stylex.props(styles.maskedCell)}>{i18next.t("audit.detail.masked")}</span>;
  }
  if (value === null || value === undefined || value === "") return "—";
  return value;
}

function fmt(value: string | null | undefined): string {
  if (value === null || value === undefined || value === "") return "—";
  return value.slice(0, 16).replace("T", " ");
}
