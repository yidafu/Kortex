// 工单详情 · 表单数据页签（路由布局方案 §4.1——formData 段键值表 + renderPackage 段 HISTORY
// 只读渲染；渲染包回落三读（结构段未下发 → design /forms 族快照 + /form-meta，同旧详情页
// assembleHistoryPackage 手法）。子路由组件由主会话接线（C1）：/workbench/orders/$businessKey/form。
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
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { ensureWorkbenchStrings } from "../../strings";
import { Empty, Panel, Table, TBody, Td, Th, THead, Tr } from "@kortex/ui";
import { getOrderDetail } from "../../runtime-client";
import type { FormDataDetail } from "../../runtime-client";
import { assembleHistoryPackage, kvRowsOf, treeToData } from "./detail-model";

// 字典加载器模块单例（launch/preview 同款口径——渲染器内部消费 /dicts 聚合面）
const dictLoader = createHttpDictLoader({ baseUrl: "/api" });
const dictBatchLoader = createBatchDictLoader({ baseUrl: "/api" });

// design 域直连客户端（回落快照三读：/forms/{formKey} + /fields + /layout + /form-meta）
const designClient = createKortexClient("/api");

const styles = stylex.create({
  stack: { display: "flex", flexDirection: "column", gap: 12, minWidth: 0 },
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
  emptyHolder: { padding: 16 },
});

/** 渲染输入共享查询键族（detail 壳与页签共用缓存——§4-1 键族 ["order-detail", businessKey]） */
export function useOrderDetail(businessKey: string) {
  return useQuery({
    queryKey: ["order-detail", businessKey],
    queryFn: () => getOrderDetail(businessKey),
    retry: false,
  });
}

export function OrderFormTab({ businessKey }: { businessKey: string }) {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const detail = useOrderDetail(businessKey);
  const data: FormDataDetail | undefined = detail.data;
  const rawPkg = data?.renderPackage ?? null;
  const hasStructure = rawPkg != null && typeof rawPkg.form === "object" && rawPkg.form !== null;

  // /form-meta（dataType 默认组件真相；launch 同键族共享缓存）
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

  // 回落快照三读（结构段未下发时启用——§2-5 联裁口径）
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

  // 渲染包（结构段直消费 优先；未下发走回落装配）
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

  const kvRows = kvRowsOf(data?.formData);
  const pkg = structurePkg ?? fallbackPkg;

  return (
    <div {...stylex.props(styles.stack)}>
      <Panel title={t("workbench.orders.sectionFormData")} flush>
        {kvRows.length === 0 ? (
          <div {...stylex.props(styles.emptyHolder)}>
            <Empty text={t("workbench.orders.formDataEmpty")} />
          </div>
        ) : (
          <Table>
            <THead>
              <Tr>
                <Th>{t("workbench.orders.formDataColField")}</Th>
                <Th>{t("workbench.orders.formDataColValue")}</Th>
              </Tr>
            </THead>
            <TBody>
              {kvRows.map((row) => (
                <Tr key={row.key}>
                  <Td>{row.key}</Td>
                  <Td>
                    <span
                      title={row.value}
                      {...stylex.props(row.collapsed ? styles.collapse : undefined)}
                    >
                      {row.value}
                    </span>
                  </Td>
                </Tr>
              ))}
            </TBody>
          </Table>
        )}
      </Panel>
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
    </div>
  );
}
