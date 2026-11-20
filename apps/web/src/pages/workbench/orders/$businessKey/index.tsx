// 工单详情页（WB5——GET /form-data/{businessKey} 详情聚合六段纯读呈现；§4-1 键族
// ["order-detail", businessKey]。一期口径 = 纯只读：operations 三键按钮置灰 + tooltip
// 「操作随批次启用」，操作写链（POST /form-data/{businessKey}/actions、extensions 族）
// 不实装，挂账随 WB5 后续批。DynamicForm 恒以 HISTORY 视角渲染（showSubmit 缺省隐藏）
// ——renderPackage.form 结构段在场走 coerceRenderPackage 直消费；未下发（旧链路缺省态）
// 回落快照三读（design /forms 族 + /form-meta，assembleStartPackage 同手法）。
//
// 导出名注记：routes.tsx lazyRouteComponent 引用「WorkbenchOrderDetailPlaceholderPage」
// 且本批禁改 routes.tsx——新组件以别名导出保留旧符号（占位页退役，跳转链零断）。
import { createKortexClient } from "@kortex/api-client";
import {
  coerceRenderPackage,
  createBatchDictLoader,
  createHttpDictLoader,
  defaultWidgetMapOf,
  DynamicForm,
} from "@kortex/form-runtime";
import type { RenderPackage } from "@kortex/form-runtime";
import * as stylex from "@stylexjs/stylex";
import { useQuery } from "@tanstack/react-query";
import { useNavigate, useParams } from "@tanstack/react-router";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import type { ReactNode } from "react";
import { Button, Empty, Panel, Tag } from "@kortex/ui";
import {
  getOrderDetail,
  isNotFound,
  type DeadlineSegment,
  type FormDataDetail,
} from "../../runtime-client";
import {
  assembleHistoryPackage,
  deadlineMarkOf,
  flowPresentable,
  fmtTime,
  kvRowsOf,
  markToneOf,
  statusToneOf,
  treeToData,
} from "./detail-model";

// 字典加载器模块单例（launch/preview 同款口径——渲染器内部消费 /dicts 聚合面）
const dictLoader = createHttpDictLoader({ baseUrl: "/api" });
const dictBatchLoader = createBatchDictLoader({ baseUrl: "/api" });

// design 域直连客户端（回落快照三读：/forms/{formKey} + /fields + /layout + /form-meta）
const designClient = createKortexClient("/api");

const styles = stylex.create({
  wrap: { display: "flex", justifyContent: "center", minHeight: 0, overflowY: "auto", padding: 24 },
  card: { display: "flex", flexDirection: "column", gap: 12, maxWidth: 860, width: "100%" },
  grid: { display: "flex", flexDirection: "column", gap: 6 },
  row: { alignItems: "baseline", display: "flex", gap: 12 },
  label: { color: "var(--kx-fg-muted)", flexShrink: 0, fontSize: 12, width: 96 },
  value: { color: "var(--kx-fg)", fontSize: 12.5, minWidth: 0, overflowWrap: "anywhere" },
  chips: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  ops: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  opHolder: { display: "inline-flex" },
  table: { borderCollapse: "collapse", fontSize: 12.5, width: "100%" },
  th: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    borderTop: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontWeight: 400,
    padding: "6px 10px",
    textAlign: "left",
    whiteSpace: "nowrap",
  },
  td: { borderBottom: "1px solid var(--kx-border)", color: "var(--kx-fg)", padding: "6px 10px" },
  collapse: {
    display: "inline-block",
    fontFamily: "var(--kx-font-mono)",
    maxWidth: 420,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
    verticalAlign: "bottom",
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

/** 词表 t 投影（原始码直查同名 i18n 键——BE 不内嵌中文纪律，缺键回落原码） */
function wordOf(t: (key: string) => string, prefix: string, code: string | undefined): string {
  if (code === undefined || code === "") return "";
  const word = t(`workbench.orders.${prefix}${code}`);
  return word.startsWith("workbench.") ? code : word;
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
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { businessKey } = useParams({ from: "/workbench/orders/$businessKey" });

  /* ---------- 详情聚合（§4-1 键族 ["order-detail", businessKey]） ---------- */
  const detail = useQuery({
    queryKey: ["order-detail", businessKey],
    queryFn: () => getOrderDetail(businessKey),
    retry: false,
  });

  const data: FormDataDetail | undefined = detail.data;
  const rawPkg = data?.renderPackage ?? null;
  const hasStructure = rawPkg != null && typeof rawPkg.form === "object" && rawPkg.form !== null;

  /* ---------- /form-meta（dataType 默认组件真相；launch 同键族共享缓存） ---------- */
  const formMeta = useQuery({
    queryKey: ["form-meta"],
    enabled: detail.isSuccess,
    queryFn: async () => {
      const { data: meta } = await designClient.GET("/form-meta");
      return meta;
    },
    retry: false,
  });
  const defaultWidgets =
    formMeta.data !== undefined ? defaultWidgetMapOf(formMeta.data) : undefined;

  /* ---------- 回落快照三读（结构段未下发时启用——§2-5 联裁口径） ---------- */
  const formKey = data?.formKey ?? "";
  const formDef = useQuery({
    queryKey: ["order-render-form", formKey],
    enabled: detail.isSuccess && !hasStructure && formKey !== "",
    queryFn: async () => {
      const { data: def } = await designClient.GET("/forms/{formKey}", {
        params: { path: { formKey } },
      });
      return def ?? null;
    },
    retry: false,
  });
  const fields = useQuery({
    queryKey: ["order-render-fields", formKey],
    enabled: detail.isSuccess && !hasStructure && formKey !== "",
    queryFn: async () => {
      const { data: rows } = await designClient.GET("/forms/{formKey}/fields", {
        params: { path: { formKey } },
      });
      return rows ?? [];
    },
    retry: false,
  });
  const layout = useQuery({
    queryKey: ["order-render-layout", formKey],
    enabled: detail.isSuccess && !hasStructure && formKey !== "",
    queryFn: async () => {
      const { data: raw } = await designClient.GET("/forms/{formKey}/layout", {
        params: { path: { formKey } },
      });
      return raw;
    },
    retry: false,
  });

  /* ---------- 渲染包（结构段直消费 优先；未下发走回落装配） ---------- */
  const structurePkg = useMemo<RenderPackage | null>(() => {
    if (!hasStructure || rawPkg === null) return null;
    return coerceRenderPackage(rawPkg, "HISTORY", { defaultWidgets });
  }, [hasStructure, rawPkg, defaultWidgets]);

  const fallbackPkg = useMemo<RenderPackage | null>(() => {
    if (hasStructure || structurePkg !== null) return null;
    if (formDef.data == null || fields.data === undefined || layout.data === undefined) return null;
    const main = rawPkg?.data?.main;
    const fromPkg =
      typeof main === "object" && main !== null
        ? { main: main as Record<string, unknown>, subtables: [] }
        : treeToData(data?.formData);
    return assembleHistoryPackage({
      formDef: { formKey: formDef.data.formKey, currentVersion: formDef.data.currentVersion },
      rows: fields.data,
      layout: layout.data,
      main: fromPkg.main,
      subtables: fromPkg.subtables,
    });
  }, [hasStructure, structurePkg, formDef.data, fields.data, layout.data, rawPkg, data]);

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
        <div {...stylex.props(styles.card)}>
          <Panel title={t("workbench.orders.title")}>
            <Empty
              text={
                notFound
                  ? t("workbench.orders.notFound", { businessKey })
                  : t("workbench.orders.loadFailed", { message })
              }
              action={
                notFound ? (
                  <Button size="sm" onClick={() => void navigate({ to: "/workbench/launch" })}>
                    {t("workbench.orders.backToLaunch")}
                  </Button>
                ) : (
                  <Button size="sm" onClick={() => void detail.refetch()}>
                    {t("workbench.orders.retry")}
                  </Button>
                )
              }
            />
          </Panel>
        </div>
      </div>
    );
  }

  const order = data.order;
  const deadline: DeadlineSegment | undefined = data.deadline;
  const mark = deadlineMarkOf(deadline);
  const pkg = structurePkg ?? fallbackPkg;
  const kvRows = kvRowsOf(data.formData);
  const flowOk = flowPresentable(data.flow);

  return (
    <div {...stylex.props(styles.wrap)}>
      <div {...stylex.props(styles.card)}>
        {/* order 段（主表行全量展示列——有则显） */}
        <Panel
          title={t("workbench.orders.sectionOrder")}
          hint={order.title !== undefined && order.title !== "" ? order.title : businessKey}
          actions={
            <Tag tone={statusToneOf(order.docStatus)} dot>
              {wordOf(t, "status", order.docStatus)}
            </Tag>
          }
        >
          <div {...stylex.props(styles.grid)}>
            <FieldRow label={t("workbench.orders.fieldBusinessKey")}>{data.businessKey}</FieldRow>
            <FieldRow label={t("workbench.orders.fieldTitle")}>{order.title}</FieldRow>
            <FieldRow label={t("workbench.orders.fieldType")}>
              {order.woTypeCode !== undefined
                ? `${order.woTypeCode}${order.woTypeSubCode !== undefined ? ` / ${order.woTypeSubCode}` : ""}`
                : undefined}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldDept")}>
              {order.deptName ?? order.deptCode}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldStartedBy")}>
              {order.startedByName ?? order.startedBy}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldHandler")}>{order.handlerActor}</FieldRow>
            <FieldRow label={t("workbench.orders.fieldPool")}>{order.poolKey}</FieldRow>
            <FieldRow label={t("workbench.orders.fieldPriority")}>
              {order.priority !== undefined ? (
                <Tag tone="muted">{wordOf(t, "priority", order.priority)}</Tag>
              ) : undefined}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldStartedAt")}>
              {fmtTime(order.startedAt)}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldAssignedAt")}>
              {fmtTime(order.assignedAt)}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldProcessingStartedAt")}>
              {fmtTime(order.processingStartedAt)}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldCompletedAt")}>
              {fmtTime(order.completedAt)}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldSource")}>
              {order.sourceChannel !== undefined
                ? `${wordOf(t, "channel", order.sourceChannel)}${order.sourceSystem !== undefined ? ` · ${order.sourceSystem}` : ""}`
                : undefined}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldDocVersion")}>
              {`v${data.docVersion}`}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldCloseReason")}>
              {wordOf(t, "closeReason", order.closeReason)}
            </FieldRow>
            <FieldRow label={t("workbench.orders.fieldDescription")}>{order.description}</FieldRow>
          </div>
        </Panel>

        {/* formData 段（E3 数据树键值表——跳过空值；复合值 JSON.stringify 折叠） */}
        <Panel title={t("workbench.orders.sectionFormData")} flush>
          {kvRows.length === 0 ? (
            <div style={{ padding: 16 }}>
              <Empty text={t("workbench.orders.formDataEmpty")} />
            </div>
          ) : (
            <table {...stylex.props(styles.table)}>
              <thead>
                <tr>
                  <th {...stylex.props(styles.th)}>{t("workbench.orders.formDataColField")}</th>
                  <th {...stylex.props(styles.th)}>{t("workbench.orders.formDataColValue")}</th>
                </tr>
              </thead>
              <tbody>
                {kvRows.map((row) => (
                  <tr key={row.key}>
                    <td {...stylex.props(styles.td)}>{row.key}</td>
                    <td {...stylex.props(styles.td)}>
                      <span
                        title={row.value}
                        {...stylex.props(row.collapsed ? styles.collapse : undefined)}
                      >
                        {row.value}
                      </span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </Panel>

        {/* renderPackage 段（HISTORY 只读 DynamicForm；缺渲染包走空态——formData 键值表仍在） */}
        <Panel
          title={t("workbench.orders.sectionRender")}
          hint={<span {...stylex.props(styles.muted)}>HISTORY</span>}
        >
          {pkg === null ? (
            <Empty text={t("workbench.orders.renderMissing")} />
          ) : (
            <DynamicForm
              key={businessKey}
              pkg={pkg}
              defaultWidgets={defaultWidgets}
              dictLoader={dictLoader}
              dictBatchLoader={dictBatchLoader}
              showSubmit={false}
            />
          )}
        </Panel>

        {/* deadline 段（mark 四态合成徽章 + SLA 投影摘要 + 降级标注） */}
        <Panel title={t("workbench.orders.sectionDeadline")}>
          <div {...stylex.props(styles.chips)}>
            <Tag tone={markToneOf(mark)} dot>
              {t(`workbench.orders.mark${mark}`)}
            </Tag>
            {deadline?.deadlineAt !== undefined ? (
              <span {...stylex.props(styles.value)}>{fmtTime(deadline.deadlineAt)}</span>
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
                    until: fmtTime(deadline.pendingExtension.proposedUntil) ?? "-",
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

        {/* operations 段（一期纯只读——三键置灰 + tooltip；写链挂账随 WB5 后续批） */}
        <Panel title={t("workbench.orders.sectionOperations")}>
          <div {...stylex.props(styles.ops)}>
            {(
              [
                ["update", t("workbench.orders.opUpdate")],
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
            <span {...stylex.props(styles.muted)}>
              {`${data.operations.update ? "✓" : "×"} update · ${data.operations.extensionApply ? "✓" : "×"} extensionApply · ${data.operations.extensionDecide ? "✓" : "×"} extensionDecide`}
            </span>
          </div>
        </Panel>

        {/* flow 段（null / hasFlow=false → 空态卡；在场 → 实例摘要 + 活动简表） */}
        <Panel
          title={t("workbench.orders.sectionFlow")}
          hint={
            flowOk && data.flow?.degraded === true ? (
              <Tag tone="warning">{t("workbench.orders.flowDegraded")}</Tag>
            ) : undefined
          }
        >
          {!flowOk ? (
            <Empty text={t("workbench.orders.flowUnavailable")} />
          ) : (
            <div {...stylex.props(styles.grid)}>
              <div {...stylex.props(styles.row)}>
                <span {...stylex.props(styles.label)}>
                  {t("workbench.orders.flowInstanceState")}
                </span>
                <span {...stylex.props(styles.value)}>
                  {`${data.flow?.instanceState ?? "-"}${data.flow?.defName !== undefined ? ` · ${data.flow.defName}` : ""}`}
                </span>
              </div>
              <table {...stylex.props(styles.table)}>
                <thead>
                  <tr>
                    <th {...stylex.props(styles.th)}>{t("workbench.orders.flowColNode")}</th>
                    <th {...stylex.props(styles.th)}>{t("workbench.orders.flowColState")}</th>
                    <th {...stylex.props(styles.th)}>{t("workbench.orders.flowColAssignee")}</th>
                  </tr>
                </thead>
                <tbody>
                  {(data.flow?.activities ?? []).map((activity, index) => (
                    <tr key={`${activity.nodeName ?? ""}-${index}`}>
                      <td {...stylex.props(styles.td)}>{activity.nodeName ?? "-"}</td>
                      <td {...stylex.props(styles.td)}>{activity.state ?? "-"}</td>
                      <td {...stylex.props(styles.td)}>{activity.assignee ?? "-"}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </Panel>
      </div>
    </div>
  );
}

/** routes.tsx lazyRouteComponent 导出名兼容（旧占位符号保留——本批禁改 routes.tsx） */
export { WorkbenchOrderDetailPage as WorkbenchOrderDetailPlaceholderPage };
