// 工单详情壳（WB5 页签化——路由布局方案 §4.1 / §5.2 模板 B / §6.1：PageHeader（返回 / 标题 /
// 业务号 badge / 六态 Tag / 操作钮）+ RouteTabs（概览=当前路径，表单数据 / 流程轨迹 / 审批与闸 /
// 数据版本 = 子路由）+ DetailGrid rail（SLA 时钟摘要 + 人员 + 时间线）。pathname 精确等于
// /workbench/orders/$businessKey 时渲染概览（order + operations 摘要；deadline 摘要在 rail），
// 否则 <Outlet />。页签子路由（/form /flow /approvals /versions）由主会话接线（C1）。
// 一期口径 = 纯只读：operations 三键置灰 + tooltip「操作随批次启用」，行为与旧版一致；
// 「再发一单」次操作回填报页（search 带 typeCode）。
//
// 导出名注记：routes.tsx lazyRouteComponent 引用「WorkbenchOrderDetailPlaceholderPage」
// 且本批禁改 routes.tsx——新组件以别名导出保留旧符号（跳转链零断）。
import { useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { Outlet, useLocation, useNavigate, useParams } from "@tanstack/react-router";
import { Button, DetailGrid, Empty, PageHeader, Panel, RouteTabs, Tag } from "@kortex/ui";
import { fmtDateTime } from "../../../../lib/fmt";
import { getOrderDetail, isNotFound } from "../../runtime-client";
import type { DeadlineSegment, FormDataDetail } from "../../runtime-client";
import { ensureWorkbenchStrings } from "../../strings";
import { deadlineMarkOf, markToneOf, statusToneOf, statusWordOf, treeToData } from "./detail-model";
import { OrderActions } from "./order-actions";
import { OrderUpdateDialog } from "./order-update-dialog";

const styles = stylex.create({
  wrap: { display: "flex", flexDirection: "column", gap: 0, minHeight: 0 },
  stack: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  rail: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
  grid: { display: "flex", flexDirection: "column", gap: 6 },
  row: { alignItems: "baseline", display: "flex", gap: 12 },
  label: { color: "var(--kx-fg-muted)", flexShrink: 0, fontSize: 12, width: 96 },
  value: { color: "var(--kx-fg)", fontSize: 12.5, minWidth: 0, overflowWrap: "anywhere" },
  chips: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  ops: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  opHolder: { display: "inline-flex" },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

/** 词表 t 投影（原始码直查同名 i18n 键——BE 不内嵌中文纪律，缺键回落原码） */
function wordOf(t: (key: string) => string, prefix: string, code: string | undefined): string {
  if (code === undefined || code === "") return "";
  const word = t(`workbench.orders.${prefix}${code}`);
  return word.startsWith("workbench.orders.") ? code : word;
}

function errText(err: unknown): string {
  if (err instanceof Error) {
    const code = (err as { code?: number }).code;
    return code !== undefined ? `${err.message}（${code}）` : err.message;
  }
  return String(err);
}

/** 键值对行（值缺位整行不渲染——order 段「有则显」口径） */
function FieldRow(props: { label: string; children: ReactNode | undefined }) {
  if (props.children === undefined || props.children === null || props.children === false) {
    return null;
  }
  return (
    <div {...stylex.props(styles.row)}>
      <span {...stylex.props(styles.label)}>{props.label}</span>
      <span {...stylex.props(styles.value)}>{props.children}</span>
    </div>
  );
}

export function WorkbenchOrderDetailPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const { businessKey } = useParams({ from: "/workbench/orders/$businessKey" });

  /* ---------- 详情聚合（§4-1 键族 ["order-detail", businessKey]；页签组件共享缓存） ---------- */
  const detail = useQuery({
    queryKey: ["order-detail", businessKey],
    queryFn: () => getOrderDetail(businessKey),
    retry: false,
  });
  // 更新弹框开关（operations.update 面——处置上报等 PROCESSING 编辑时点；hook 先行于条件返回）
  const [updateOpen, setUpdateOpen] = useState(false);

  const data: FormDataDetail | undefined = detail.data;
  const onOverview = location.pathname === `/workbench/orders/${businessKey}`;

  const tabs = [
    {
      key: "overview",
      label: t("workbench.detailTabs.overview"),
      to: `/workbench/orders/${businessKey}`,
    },
    {
      key: "form",
      label: t("workbench.detailTabs.form"),
      to: `/workbench/orders/${businessKey}/form`,
    },
    {
      key: "flow",
      label: t("workbench.detailTabs.flow"),
      to: `/workbench/orders/${businessKey}/flow`,
    },
    {
      key: "approvals",
      label: t("workbench.detailTabs.approvals"),
      to: `/workbench/orders/${businessKey}/approvals`,
    },
    {
      key: "versions",
      label: t("workbench.detailTabs.versions"),
      to: `/workbench/orders/${businessKey}/versions`,
    },
  ];

  /* ---------- 页面级状态 ---------- */
  if (detail.isPending) {
    return (
      <div {...stylex.props(styles.wrap)}>
        <span {...stylex.props(styles.muted)}>…</span>
      </div>
    );
  }
  if (detail.isError || data === undefined) {
    const notFound = isNotFound(detail.error);
    const message = detail.error !== null ? errText(detail.error) : "-";
    return (
      <div {...stylex.props(styles.wrap)}>
        <PageHeader
          title={t("workbench.orders.title")}
          badge={businessKey}
          backLabel={t("workbench.detailTabs.backToList")}
          onBack={() => void navigate({ to: "/workbench/orders" })}
        />
        <Empty
          text={
            notFound
              ? t("workbench.orders.notFound", { businessKey })
              : t("workbench.orders.loadFailed", { message })
          }
          action={
            notFound ? (
              <Button size="sm" onClick={() => void navigate({ to: "/workbench/orders" })}>
                {t("workbench.detailTabs.backToList")}
              </Button>
            ) : (
              <Button size="sm" onClick={() => void detail.refetch()}>
                {t("workbench.orders.retry")}
              </Button>
            )
          }
        />
      </div>
    );
  }

  const order = data.order;
  const deadline: DeadlineSegment | undefined = data.deadline;
  const mark = deadlineMarkOf(deadline);
  const updateEnabled = data.operations?.update === true;

  // 「再发一单」：回填报页（typeCode 携带工单类型——填报页 search 契约 typeCode/typeName）
  const againSearch =
    order.woTypeCode !== undefined
      ? {
          typeCode: order.woTypeCode,
          ...(order.woTypeSubCode !== undefined ? { typeName: order.woTypeSubCode } : {}),
        }
      : undefined;

  return (
    <div {...stylex.props(styles.wrap)}>
      <PageHeader
        title={order.title !== undefined && order.title !== "" ? order.title : businessKey}
        badge={data.businessKey}
        status={{
          label: statusWordOf(t, order.docStatus),
          tone: statusToneOf(order.docStatus),
          dot: true,
        }}
        backLabel={t("workbench.detailTabs.backToList")}
        onBack={() => void navigate({ to: "/workbench/orders" })}
        actions={
          <>
            {/* 状态机动作矩阵（docStatus 候选呈现——权威 = 后端资格 guard / 闸位互斥） */}
            <OrderActions businessKey={businessKey} docStatus={order.docStatus} />
            <Button
              size="sm"
              variant="secondary"
              onClick={() =>
                void navigate({
                  to: "/workbench/orders/new/$formKey",
                  params: { formKey: data.formKey },
                  ...(againSearch !== undefined ? { search: againSearch } : {}),
                })
              }
            >
              {t("workbench.detailTabs.again")}
            </Button>
            {updateEnabled ? (
              <Button
                size="sm"
                variant="secondary"
                onClick={() => {
                  setUpdateOpen(true);
                }}
              >
                {t("workbench.orders.opUpdate")}
              </Button>
            ) : (
              <span title={t("workbench.orders.opDisabledHint")} {...stylex.props(styles.opHolder)}>
                <Button size="sm" disabled>
                  {t("workbench.orders.opUpdate")}
                </Button>
              </span>
            )}
            {(
              [
                ["extensionApply", t("workbench.orders.opExtensionApply")],
                ["extensionDecide", t("workbench.orders.opExtensionDecide")],
              ] as const
            ).map(([key, label]) => (
              <span
                key={key}
                title={t("workbench.orders.opDisabledHint")}
                {...stylex.props(styles.opHolder)}
              >
                <Button size="sm" disabled>
                  {label}
                </Button>
              </span>
            ))}
          </>
        }
      />
      <RouteTabs
        tabs={tabs}
        activeKey={onOverview ? "overview" : (location.pathname.split("/").pop() ?? "overview")}
        onNavigate={(to) => void navigate({ to })}
        ariaLabel={t("workbench.orders.title")}
      />
      <DetailGrid
        rail={
          <div {...stylex.props(styles.rail)}>
            {/* SLA 时钟摘要（rail——模板 B 右栏；deadline 段取材） */}
            <Panel title={t("workbench.orders.sectionDeadline")}>
              <div {...stylex.props(styles.chips)}>
                <Tag tone={markToneOf(mark)} dot>
                  {t(`workbench.orders.mark${mark}`)}
                </Tag>
                {deadline?.deadlineAt !== undefined ? (
                  <span {...stylex.props(styles.value)}>{fmtDateTime(deadline.deadlineAt)}</span>
                ) : (
                  <span {...stylex.props(styles.muted)}>{t("workbench.orders.noDeadline")}</span>
                )}
                {(deadline?.degraded === true || data.slaDegraded === true) && (
                  <Tag tone="warning">{t("workbench.orders.slaDegraded")}</Tag>
                )}
                {deadline?.sla?.escalated === true && (
                  <Tag tone="danger">{t("workbench.orders.slaEscalated")}</Tag>
                )}
              </div>
              {deadline?.sla?.conclusion !== undefined && (
                <div {...stylex.props(styles.row)}>
                  <span {...stylex.props(styles.label)}>{t("workbench.orders.slaConclusion")}</span>
                  <span {...stylex.props(styles.value)}>{deadline.sla.conclusion}</span>
                </div>
              )}
              {deadline?.pendingExtension != null && (
                <div {...stylex.props(styles.grid)}>
                  <div {...stylex.props(styles.row)}>
                    <span {...stylex.props(styles.label)}>
                      {t("workbench.orders.pendingExtension")}
                    </span>
                    <span {...stylex.props(styles.value)}>
                      {t("workbench.orders.pendingExtensionUntil", {
                        until: fmtDateTime(deadline.pendingExtension.proposedUntil),
                      })}
                    </span>
                  </div>
                  {deadline.pendingExtension.reason !== undefined && (
                    <div {...stylex.props(styles.row)}>
                      <span {...stylex.props(styles.label)} aria-hidden="true" />
                      <span {...stylex.props(styles.value)}>
                        {t("workbench.orders.pendingExtensionReason", {
                          reason: deadline.pendingExtension.reason,
                        })}
                      </span>
                    </div>
                  )}
                </div>
              )}
            </Panel>
            {/* 人员 + 时间线（order 段时间字段取材） */}
            <Panel title={t("workbench.detailTabs.sectionTimeline")}>
              <div {...stylex.props(styles.grid)}>
                <FieldRow label={t("workbench.orders.fieldStartedBy")}>
                  {order.startedByName ?? order.startedBy}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldHandler")}>{order.handlerActor}</FieldRow>
                <FieldRow label={t("workbench.orders.fieldStartedAt")}>
                  {fmtDateTime(order.startedAt)}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldAssignedAt")}>
                  {fmtDateTime(order.assignedAt)}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldProcessingStartedAt")}>
                  {fmtDateTime(order.processingStartedAt)}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldCompletedAt")}>
                  {fmtDateTime(order.completedAt)}
                </FieldRow>
              </div>
            </Panel>
          </div>
        }
      >
        {onOverview ? (
          <div {...stylex.props(styles.stack)}>
            {/* order 段（主表行全量展示列——有则显；时间线字段在 rail） */}
            <Panel title={t("workbench.orders.sectionOrder")}>
              <div {...stylex.props(styles.grid)}>
                <FieldRow label={t("workbench.orders.fieldBusinessKey")}>
                  {data.businessKey}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldTitle")}>{order.title}</FieldRow>
                <FieldRow label={t("workbench.orders.fieldType")}>
                  {order.woTypeCode !== undefined
                    ? `${order.woTypeCode}${order.woTypeSubCode !== undefined ? ` / ${order.woTypeSubCode}` : ""}`
                    : undefined}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldDept")}>
                  {order.deptName ?? order.deptCode}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldPool")}>{order.poolKey}</FieldRow>
                <FieldRow label={t("workbench.orders.fieldPriority")}>
                  {order.priority !== undefined ? (
                    <Tag tone="muted">{wordOf(t, "priority", order.priority)}</Tag>
                  ) : undefined}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldSource")}>
                  {order.sourceChannel !== undefined
                    ? `${wordOf(t, "channel", order.sourceChannel)}${
                        order.sourceSystem !== undefined ? ` · ${order.sourceSystem}` : ""
                      }`
                    : undefined}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldDocVersion")}>
                  {`v${data.docVersion}`}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldCloseReason")}>
                  {wordOf(t, "closeReason", order.closeReason)}
                </FieldRow>
                <FieldRow label={t("workbench.orders.fieldDescription")}>
                  {order.description}
                </FieldRow>
              </div>
            </Panel>
          </div>
        ) : (
          <Outlet />
        )}
      </DetailGrid>
      <OrderUpdateDialog
        businessKey={businessKey}
        formKey={data.formKey}
        main={treeToData(data.formData).main}
        open={updateOpen}
        onClose={() => {
          setUpdateOpen(false);
        }}
      />
    </div>
  );
}

/** routes.tsx lazyRouteComponent 导出名兼容（旧占位符号保留——本批禁改 routes.tsx） */
export { WorkbenchOrderDetailPage as WorkbenchOrderDetailPlaceholderPage };
