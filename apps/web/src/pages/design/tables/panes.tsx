import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import {
  useDdlLogs,
  useSchemaPlanDetail,
  useSchemaPlans,
  useTable,
  useTableMutations,
  useTables,
  usePlanMutations,
} from "./api";
import type { SchemaPlanStatus, TableStatus } from "./wire-types";

// 四页签面板（第 15 稿蓝本：表清单 P1 / 建模画布 P3 三栏 / 方案与审核 P3 / DDL 台账 P1）。

const styles = stylex.create({
  p1: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 1560,
    margin: "0 auto",
    width: "100%",
  },
  p3: {
    alignItems: "start",
    display: "grid",
    gap: 16,
    gridTemplateColumns: "216px minmax(0, 1fr) 330px",
  },
  filter: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
    marginBottom: 12,
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    marginBottom: 10,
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
  blockTitle: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    display: "flex",
    fontSize: 14,
    fontWeight: 600,
    gap: 7,
    marginBottom: 10,
    paddingBottom: 8,
  },
  sideL: {
    minWidth: 0,
  },
  sideR: {
    minWidth: 0,
  },
  tlistItem: {
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    cursor: "pointer",
    marginBottom: 6,
    padding: "8px 10px",
  },
  tlistItemActive: {
    borderColor: "var(--kx-primary)",
  },
  tlistName: {
    display: "block",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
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
    fontFamily: "var(--kx-font-mono)",
    fontVariantNumeric: "tabular-nums",
    padding: "6px 8px",
    verticalAlign: "top",
  },
  mono: {
    fontFamily: "var(--kx-font-mono)",
    fontVariantNumeric: "tabular-nums",
  },
  chip: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 999,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg-muted)",
    display: "inline-flex",
    fontSize: 12,
    padding: "2px 8px",
    whiteSpace: "nowrap",
  },
  chipSuccess: {
    backgroundColor: "var(--kx-success-soft)",
    borderColor: "color-mix(in srgb, var(--kx-success) 30%, transparent)",
    color: "var(--kx-success)",
  },
  chipDanger: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    color: "var(--kx-danger)",
  },
  chipWarning: {
    backgroundColor: "var(--kx-warning-soft)",
    borderColor: "color-mix(in srgb, var(--kx-warning) 30%, transparent)",
    color: "var(--kx-warning)",
  },
  chipPrimary: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    color: "var(--kx-primary)",
  },
  chipViolet: {
    backgroundColor: "var(--kx-violet-soft)",
    borderColor: "color-mix(in srgb, var(--kx-violet) 30%, transparent)",
    color: "var(--kx-violet)",
  },
  btn: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border-2)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    gap: 5,
    minHeight: 28,
    padding: "3px 10px",
  },
  btnPrimary: {
    backgroundColor: "var(--kx-primary)",
    borderColor: "var(--kx-primary)",
    color: "var(--kx-primary-fg)",
  },
  btnDanger: {
    backgroundColor: "var(--kx-danger)",
    borderColor: "var(--kx-danger)",
    color: "var(--kx-primary-fg)",
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
  ddl: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    lineHeight: 1.7,
    marginTop: 8,
    overflowWrap: "anywhere",
    padding: "10px 12px",
    whiteSpace: "pre-wrap",
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  statusCell: {
    display: "flex",
    gap: 4,
    flexWrap: "wrap",
  },
});

function StatusChip({ status }: { status: TableStatus }) {
  const { t } = useTranslation();
  const label =
    status === "DRAFT"
      ? t("tables.statusDraft")
      : status === "ACTIVE"
        ? t("tables.statusActive")
        : t("tables.statusArchived");
  const tone =
    status === "ACTIVE"
      ? styles.chipSuccess
      : status === "DRAFT"
        ? styles.chipWarning
        : styles.chip;
  return <span {...stylex.props(styles.chip, tone)}>{label}</span>;
}

function PlanStatusChip({ status }: { status: SchemaPlanStatus }) {
  const { t } = useTranslation();
  const label =
    status === "PENDING_REVIEW"
      ? t("tables.planPending")
      : status === "APPROVED"
        ? t("tables.planApproved")
        : status === "EXECUTING"
          ? t("tables.planExecuting")
          : status === "SUCCESS"
            ? t("tables.planSuccess")
            : status === "FAILED"
              ? t("tables.planFailed")
              : status === "REJECTED"
                ? t("tables.planRejected")
                : t("tables.planNoChange");
  const tone =
    status === "SUCCESS"
      ? styles.chipSuccess
      : status === "FAILED"
        ? styles.chipDanger
        : status === "PENDING_REVIEW" || status === "EXECUTING"
          ? styles.chipWarning
          : status === "APPROVED"
            ? styles.chipPrimary
            : styles.chip;
  return <span {...stylex.props(styles.chip, tone)}>{label}</span>;
}

/** ① 表清单（P1 列表——注册中心投影） */
export function ListPane({
  onModeling,
  onCreate,
}: {
  onModeling: (tableName: string) => void;
  onCreate: () => void;
}) {
  const { t } = useTranslation();
  const { data: tables = [], isPending } = useTables();
  const { remove, driftCheck } = useTableMutations();
  const [driftMsg, setDriftMsg] = useState<string | null>(null);
  return (
    <div {...stylex.props(styles.p1)}>
      <div {...stylex.props(styles.toolrow)}>
        <button type="button" {...stylex.props(styles.btn, styles.btnPrimary)} onClick={onCreate}>
          {t("tables.btnCreate")}
        </button>
        {driftMsg !== null && <span {...stylex.props(styles.note)}>{driftMsg}</span>}
      </div>
      <div {...stylex.props(styles.block)}>
        {isPending ? (
          <span {...stylex.props(styles.muted)}>加载中…</span>
        ) : (
          <table {...stylex.props(styles.cols)}>
            <thead>
              <tr>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colTable")}</th>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colDisplay")}</th>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colRole")}</th>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colStatus")}</th>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colVersion")}</th>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colOwner")}</th>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colDrift")}</th>
                <th {...stylex.props(styles.colsTh)}>{t("tables.colOperation")}</th>
              </tr>
            </thead>
            <tbody>
              {tables.map((row) => (
                <tr key={row.tableName}>
                  <td {...stylex.props(styles.colsTd)}>{row.tableName}</td>
                  <td {...stylex.props(styles.muted)}>{row.displayName ?? "—"}</td>
                  <td>
                    <span {...stylex.props(styles.chip, styles.chipPrimary)}>{row.role}</span>
                  </td>
                  <td>
                    <div {...stylex.props(styles.statusCell)}>
                      <StatusChip status={row.status} />
                      {row.pendingPlanNo !== undefined && row.pendingPlanNo !== null && (
                        <span {...stylex.props(styles.chip, styles.chipWarning)}>
                          {row.pendingPlanNo} 在审
                        </span>
                      )}
                    </div>
                  </td>
                  <td {...stylex.props(styles.colsTd)}>v{row.currentStructureVersion}</td>
                  <td {...stylex.props(styles.colsTd)}>{row.ownerFormKey ?? "—"}</td>
                  <td>
                    <span
                      {...stylex.props(
                        styles.chip,
                        row.driftStatus === "CONSISTENT" ? styles.chipSuccess : styles.chip,
                      )}
                    >
                      {row.driftStatus}
                    </span>
                  </td>
                  <td>
                    <div {...stylex.props(styles.statusCell)}>
                      <button
                        type="button"
                        {...stylex.props(styles.btn)}
                        onClick={() => onModeling(row.tableName)}
                      >
                        {t("tables.btnModel")}
                      </button>
                      {row.status === "DRAFT" && (
                        <button
                          type="button"
                          {...stylex.props(styles.btn, styles.btnDanger)}
                          onClick={() => {
                            void remove.mutateAsync(row.tableName).catch((e: unknown) => {
                              setDriftMsg(e instanceof Error ? e.message : String(e));
                            });
                          }}
                        >
                          {t("tables.btnDelete")}
                        </button>
                      )}
                      {row.status === "ACTIVE" && row.platform !== true && (
                        <button
                          type="button"
                          {...stylex.props(styles.btn)}
                          onClick={() => {
                            void driftCheck
                              .mutateAsync(row.tableName)
                              .then((report) => {
                                const diffs = report.differences ?? [];
                                setDriftMsg(
                                  diffs.length === 0
                                    ? `${row.tableName}: CONSISTENT`
                                    : `${row.tableName}: ${diffs.join("; ")}`,
                                );
                              })
                              .catch((e: unknown) => {
                                setDriftMsg(e instanceof Error ? e.message : String(e));
                              });
                          }}
                        >
                          {t("tables.btnDrift")}
                        </button>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
      <div {...stylex.props(styles.note)}>
        双通道并存：平台自有表走 Exposed
        Migrations；业务动态表（wo_*）走本页审核执行通道——owner_form_key 首绑锁定，跨 form_key 共表
        = 绑定与发布校验双重拦截（422）。
      </div>
    </div>
  );
}

/** ② 建模画布（P3 三栏：表列表 / 列定义 / 类型相容检视） */
export function ModelingPane({
  tableName,
  onSelect,
  onGenerate,
}: {
  tableName: string;
  onSelect: (tableName: string) => void;
  onGenerate: (tableName: string) => void;
}) {
  const { t } = useTranslation();
  const { data: tables = [] } = useTables();
  const { data: def } = useTable(tableName);
  const { generate } = usePlanMutations();
  const [msg, setMsg] = useState<string | null>(null);
  return (
    <div {...stylex.props(styles.p3)}>
      <aside {...stylex.props(styles.block, styles.sideL)}>
        <div {...stylex.props(styles.blockTitle)}>{t("tables.colTable")}</div>
        {tables.map((row) => (
          <div
            key={row.tableName}
            {...stylex.props(
              styles.tlistItem,
              row.tableName === tableName && styles.tlistItemActive,
            )}
            onClick={() => onSelect(row.tableName)}
          >
            <span {...stylex.props(styles.tlistName)}>{row.tableName}</span>
            <StatusChip status={row.status} />
          </div>
        ))}
      </aside>
      <div>
        <div {...stylex.props(styles.block)}>
          <div {...stylex.props(styles.blockTitle)}>
            列定义 · {tableName}（v{def?.currentStructureVersion ?? 0}）
          </div>
          {def === undefined || def === null ? (
            <span {...stylex.props(styles.muted)}>加载中…</span>
          ) : (
            <table {...stylex.props(styles.cols)}>
              <thead>
                <tr>
                  <th {...stylex.props(styles.colsTh)}>列名</th>
                  <th {...stylex.props(styles.colsTh)}>类型</th>
                  <th {...stylex.props(styles.colsTh)}>可空</th>
                  <th {...stylex.props(styles.colsTh)}>注释</th>
                </tr>
              </thead>
              <tbody>
                {def.columns.map((col) => (
                  <tr key={col.columnName}>
                    <td {...stylex.props(styles.colsTd)}>{col.columnName}</td>
                    <td>
                      {col.columnType}
                      {col.length !== undefined && col.length !== null ? `(${col.length})` : ""}
                      {col.columnType === "decimal"
                        ? `(${col.precision ?? ""},${col.scale ?? ""})`
                        : ""}
                    </td>
                    <td>{col.nullable ? "是" : "否"}</td>
                    <td {...stylex.props(styles.muted)}>{col.comment ?? "—"}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <div {...stylex.props(styles.note)}>{t("tables.hintWhitelist")}</div>
          <div>
            <div {...stylex.props(styles.blockTitle)}>索引定义</div>
            {(def?.indexes ?? []).length === 0 ? (
              <span {...stylex.props(styles.muted)}>—</span>
            ) : (
              (def?.indexes ?? []).map((idx) => (
                <div key={idx.indexName} {...stylex.props(styles.muted)}>
                  {idx.indexName} · {idx.unique ? "UNIQUE" : "BTREE"} · {idx.columns.join(", ")}
                </div>
              ))
            )}
          </div>
        </div>
        <div {...stylex.props(styles.toolrow)} style={{ marginTop: 12 }}>
          <button
            type="button"
            {...stylex.props(styles.btn, styles.btnPrimary)}
            disabled={generate.isPending}
            onClick={() => {
              void generate
                .mutateAsync(tableName)
                .then((plan) => {
                  setMsg(`方案 ${plan.planNo} 已生成（${plan.status}）`);
                  onGenerate(tableName);
                })
                .catch((e: unknown) => {
                  setMsg(e instanceof Error ? e.message : String(e));
                });
            }}
          >
            {t("tables.btnGenerate")}
          </button>
          {msg !== null && <span {...stylex.props(styles.note)}>{msg}</span>}
        </div>
      </div>
      <div {...stylex.props(styles.block, styles.sideR)}>
        <div {...stylex.props(styles.blockTitle)}>表组拓扑</div>
        <div {...stylex.props(styles.muted)}>ORDER 根 = kx_work_order（平台资产，不可绑定）</div>
        <div {...stylex.props(styles.muted)}>本表角色 = {def?.role ?? "—"}</div>
        <div {...stylex.props(styles.note)}>
          类型相容矩阵（compatMatrix）唯一出处 =
          modeling.table——绑定编辑器与发布校验同源消费（绑定面随表单子域批次启用）。
        </div>
      </div>
    </div>
  );
}

/** ③ 方案与审核（P3 三栏：方案列表 / 审核单 / 状态机信息） */
export function PlansPane({
  activePlan,
  onSelect,
}: {
  activePlan: number | null;
  onSelect: (planId: number) => void;
}) {
  const { t } = useTranslation();
  const { data: plans = [] } = useSchemaPlans();
  const { data: detail } = useSchemaPlanDetail(activePlan);
  const { approve, reject, execute } = usePlanMutations();
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState("");
  const [msg, setMsg] = useState<string | null>(null);
  const current = activePlan ?? (plans.length > 0 ? (plans[0]?.planId ?? null) : null);
  return (
    <div {...stylex.props(styles.p3)}>
      <aside {...stylex.props(styles.block, styles.sideL)}>
        <div {...stylex.props(styles.blockTitle)}>{t("tables.tabPlans")}</div>
        {plans.map((plan) => (
          <div
            key={plan.planId}
            {...stylex.props(styles.tlistItem, plan.planId === current && styles.tlistItemActive)}
            onClick={() => onSelect(plan.planId)}
          >
            <span {...stylex.props(styles.tlistName)}>{plan.planNo}</span>
            <PlanStatusChip status={plan.status} />
          </div>
        ))}
      </aside>
      <div {...stylex.props(styles.block)}>
        {detail === undefined || detail === null ? (
          <span {...stylex.props(styles.muted)}>选择左侧方案查看审核单</span>
        ) : (
          <>
            <div {...stylex.props(styles.blockTitle)}>
              审核单 {detail.plan.planNo} · {detail.plan.tableName}
            </div>
            <div {...stylex.props(styles.statusCell)}>
              <PlanStatusChip status={detail.plan.status} />
              <span {...stylex.props(styles.chip, styles.chipViolet)}>
                变更 {detail.changes.length} 条
              </span>
              <span {...stylex.props(styles.chip)}>
                checksum {detail.plan.checksum.slice(0, 8)}…
              </span>
            </div>
            <div style={{ marginTop: 8 }}>
              {detail.changes.map((change, index) => (
                <div key={index} {...stylex.props(styles.muted)}>
                  #{index + 1} · {change.changeType}
                </div>
              ))}
            </div>
            <div {...stylex.props(styles.ddl)}>{detail.ddlTexts.join(";\n")}</div>
            <div {...stylex.props(styles.note)}>
              影响面：
              {detail.impact.referencedBy.length === 0
                ? "无引用绑定"
                : detail.impact.referencedBy
                    .map((r) => `${r.formKey}(${r.fieldCount})`)
                    .join(" · ")}
              {detail.impact.note !== undefined && detail.impact.note !== null
                ? ` —— ${detail.impact.note}`
                : ""}
            </div>
            {detail.plan.rejectReason !== undefined && detail.plan.rejectReason !== null && (
              <div {...stylex.props(styles.note)}>驳回留痕：{detail.plan.rejectReason}</div>
            )}
            {rejecting ? (
              <div {...stylex.props(styles.statusCell)} style={{ marginTop: 10 }}>
                <input
                  {...stylex.props(styles.btn)}
                  style={{ flex: 1, minHeight: 28 }}
                  value={reason}
                  onChange={(e) => {
                    setReason(e.target.value);
                  }}
                  placeholder="驳回意见（必填，留痕）"
                />
                <button
                  type="button"
                  {...stylex.props(styles.btn, styles.btnDanger)}
                  onClick={() => {
                    void reject
                      .mutateAsync({ planId: detail.plan.planId, reason })
                      .then(() => {
                        setRejecting(false);
                        setReason("");
                      })
                      .catch((e: unknown) => {
                        setMsg(e instanceof Error ? e.message : String(e));
                      });
                  }}
                >
                  确认驳回
                </button>
              </div>
            ) : (
              <div {...stylex.props(styles.statusCell)} style={{ marginTop: 10 }}>
                {detail.plan.status === "PENDING_REVIEW" && (
                  <>
                    <button
                      type="button"
                      {...stylex.props(styles.btn, styles.btnPrimary)}
                      onClick={() => {
                        void approve.mutateAsync(detail.plan.planId).catch((e: unknown) => {
                          setMsg(e instanceof Error ? e.message : String(e));
                        });
                      }}
                    >
                      {t("tables.btnApprove")}
                    </button>
                    <button
                      type="button"
                      {...stylex.props(styles.btn, styles.btnDanger)}
                      onClick={() => {
                        setRejecting(true);
                      }}
                    >
                      {t("tables.btnReject")}
                    </button>
                  </>
                )}
                {detail.plan.status === "APPROVED" && (
                  <button
                    type="button"
                    {...stylex.props(styles.btn, styles.btnPrimary)}
                    disabled={execute.isPending}
                    onClick={() => {
                      void execute
                        .mutateAsync(detail.plan.planId)
                        .then((plan) => {
                          setMsg(`执行完成：${plan.status}`);
                        })
                        .catch((e: unknown) => {
                          setMsg(e instanceof Error ? e.message : String(e));
                        });
                    }}
                  >
                    {t("tables.btnExecute")}
                  </button>
                )}
                {msg !== null && <span {...stylex.props(styles.note)}>{msg}</span>}
              </div>
            )}
          </>
        )}
      </div>
      <div {...stylex.props(styles.block, styles.sideR)}>
        <div {...stylex.props(styles.blockTitle)}>状态机</div>
        <div {...stylex.props(styles.muted)}>
          PENDING_REVIEW → APPROVED → EXECUTING → SUCCESS | FAILED
        </div>
        <div {...stylex.props(styles.muted)}>驳回留痕 REJECTED →（修改重提）→ PENDING_REVIEW</div>
        <div {...stylex.props(styles.note)}>
          执行：CAS 执行锁（全局同时仅一个）→ DDL 逐条独立提交 → live 再比对 →
          单事务登记三件套（注册行 + 结构版本 + 台账只增写）；checksum 不符拒执行（40963）。
        </div>
      </div>
    </div>
  );
}

/** ④ DDL 台账（P1 只读流水） */
export function LogsPane() {
  const { data: logs = [], isPending } = useDdlLogs();
  return (
    <div {...stylex.props(styles.p1)}>
      <div {...stylex.props(styles.block)}>
        {isPending ? (
          <span {...stylex.props(styles.muted)}>加载中…</span>
        ) : (
          <table {...stylex.props(styles.cols)}>
            <thead>
              <tr>
                <th {...stylex.props(styles.colsTh)}>时间</th>
                <th {...stylex.props(styles.colsTh)}>方案</th>
                <th {...stylex.props(styles.colsTh)}>表</th>
                <th {...stylex.props(styles.colsTh)}>操作</th>
                <th {...stylex.props(styles.colsTh)}>DDL</th>
                <th {...stylex.props(styles.colsTh)}>操作人</th>
                <th {...stylex.props(styles.colsTh)}>结果</th>
              </tr>
            </thead>
            <tbody>
              {logs.map((log) => (
                <tr key={log.logId}>
                  <td {...stylex.props(styles.colsTd)}>{log.createTime}</td>
                  <td {...stylex.props(styles.colsTd)}>{log.planNo ?? "—"}</td>
                  <td {...stylex.props(styles.colsTd)}>{log.tableName}</td>
                  <td>{log.operation}</td>
                  <td {...stylex.props(styles.muted)}>{log.ddlText.slice(0, 80)}</td>
                  <td>{log.operator}</td>
                  <td>
                    <span
                      {...stylex.props(
                        styles.chip,
                        log.result === "SUCCESS" ? styles.chipSuccess : styles.chipDanger,
                      )}
                    >
                      {log.result}
                    </span>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
      <div {...stylex.props(styles.note)}>
        kx_ddl_change_log 只追加——应用层仅 INSERT，成功失败均落行（含
        operator/checksum/duration_ms）。
      </div>
    </div>
  );
}
