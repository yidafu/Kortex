import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { Pagination } from "@kortex/ui";
import { PlanStatusChip } from "./status-chips";
import { usePlanMutations, useSchemaPlanDetail, useSchemaPlans } from "./api";

// 方案与审核页（/design/tables/$tableKey/plans——路由化拆分，服务端按表过滤方案清单）。
// L3 主从联动（7:5）：左 = 方案列表（planNo + 状态徽章，点击选中），右 = 审核单详情
// （批准 / 驳回〔意见必填 inline〕/ 执行 + 执行完成回显）。选中态本地持有，缺省取第一条。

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
  crumbLink: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    padding: 0,
    textDecoration: "underline",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbMono: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flex: 1,
    flexDirection: "column",
    marginInline: "auto",
    maxWidth: 1560,
    minWidth: 0,
    padding: "16px 24px 8px",
    width: "100%",
  },
  l3: {
    alignItems: "start",
    display: "grid",
    gap: 16,
    gridTemplateColumns: "minmax(0, 7fr) minmax(0, 5fr)",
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
  listItem: {
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    cursor: "pointer",
    marginBottom: 6,
    padding: "8px 10px",
  },
  listItemActive: {
    borderColor: "var(--kx-primary)",
  },
  listName: {
    display: "block",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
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
    lineHeight: 1.55,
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

export function TablePlansPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  // from = 本路由自身 id（平铺兄弟路由下，父段路由不在匹配树——from 指向 $tableKey 会抛错）
  const { tableKey } = useParams({ from: "/design/tables/$tableKey/plans" });
  // 服务端分页（GET /schema-plans 契约 page/size + tableName 过滤；tableName 随翻页保留）
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const plansQuery = useSchemaPlans(tableKey, page, pageSize);
  const plans = plansQuery.data?.items ?? [];
  const plansTotal = plansQuery.data?.total ?? 0;
  const { approve, reject, execute } = usePlanMutations();
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState("");
  const [msg, setMsg] = useState<string | null>(null);
  const selectedPlanId = selectedId ?? (plans.length > 0 ? (plans[0]?.planId ?? null) : null);
  const { data: detail } = useSchemaPlanDetail(selectedPlanId);

  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <button
          type="button"
          {...stylex.props(styles.crumbLink)}
          onClick={() => void navigate({ to: "/design/tables" })}
        >
          {t("tables.backToList")}
        </button>
        <span {...stylex.props(styles.crumb)}>/</span>
        <span {...stylex.props(styles.crumbMono)}>{tableKey}</span>
        <span {...stylex.props(styles.crumb)}>/</span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("tables.tabPlans")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.l3)}>
          <aside {...stylex.props(styles.block)}>
            <div {...stylex.props(styles.blockTitle)}>{t("tables.tabPlans")}</div>
            {plansQuery.isPending ? (
              <span {...stylex.props(styles.muted)}>加载中…</span>
            ) : plans.length === 0 ? (
              <span {...stylex.props(styles.muted)}>{t("tables.plansEmpty")}</span>
            ) : (
              plans.map((plan) => (
                <div
                  key={plan.planId}
                  {...stylex.props(
                    styles.listItem,
                    plan.planId === selectedPlanId && styles.listItemActive,
                  )}
                  onClick={() => {
                    setSelectedId(plan.planId);
                    setRejecting(false);
                    setReason("");
                  }}
                >
                  <span {...stylex.props(styles.listName)}>{plan.planNo}</span>
                  <PlanStatusChip status={plan.status} />
                </div>
              ))
            )}
            {plansTotal > 0 && (
              <Pagination
                page={page}
                pageSize={pageSize}
                total={plansTotal}
                onChange={(nextPage, nextPageSize) => {
                  setPage(nextPage);
                  setPageSize(nextPageSize);
                }}
                ariaLabel="方案清单分页"
              />
            )}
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
                <div {...stylex.props(styles.statusCell)} style={{ marginTop: 8 }}>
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
                      disabled={reason.trim() === ""}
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
                <div {...stylex.props(styles.note)}>
                  状态机：PENDING_REVIEW → APPROVED → EXECUTING → SUCCESS | FAILED；驳回留痕
                  REJECTED →（修改重提）→ PENDING_REVIEW。执行：CAS 执行锁（全局同时仅一个）→ DDL
                  逐条独立提交 → live 再比对 → 单事务登记三件套（注册行 + 结构版本 +
                  台账只增写）；checksum 不符拒执行（40963）。
                </div>
              </>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
