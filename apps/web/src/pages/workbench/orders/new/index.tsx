// 发起工单 · 第一步 选择类型（路由布局方案 §4.1 / §5.6 模板 F / §6.1——自原 launch/index.tsx
// 平移换挂载：类型栅格 L4 卡 + 搜索 + 最近使用 chips + 草稿箱入口改链接 /workbench/drafts；
// 「我发起的」速览弹框退役——由工单列表「我发起」谓词页签承接）。
// 反查 40422 / data null → 卡「未配置表单」禁用态（mutation 事件回调置位，勿 effect setState）；
// 树加载失败 = 错误态可重试；禁用卡置灰不可进第二步；发起成功 chips 写入由第二步会话收尾承担。
// E2E 依赖锚：类型搜索输入可访问名 = 「搜索类型名称 / 编码」（workbench.launch.searchPlaceholder
// 原链保留）；选卡后 URL = /workbench/orders/new/$formKey（search 带 typeCode/typeName）。
import type { components } from "@kortex/api-client";
import { createKortexClient } from "@kortex/api-client";
import { useMutation, useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { Button, Empty, Input, ListRow, PageHeader, Panel, Tag } from "@kortex/ui";
import { launchBlockReasonOf, projectCatalog } from "./catalog";
import { listDrafts } from "../../runtime-client";
import { readRecentLaunches } from "./use-launch-session";
import { ensureWorkbenchStrings } from "../../strings";

const client = createKortexClient("/api");

type WoTypeNode = components["schemas"]["WoTypeNode"];

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
  },
  toolbar: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  search: { width: 240 },
  chips: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  grid: { display: "flex", flexDirection: "column", gap: 16 },
  group: { display: "flex", flexDirection: "column", gap: 8 },
  groupTitle: { color: "var(--kx-fg-muted)", fontSize: 12.5, fontWeight: 600, margin: 0 },
  // L4 均分网格（§5：repeat(N, minmax(0,1fr))）——flex wrap 在卡少时整行空白（截图实证）
  cards: { display: "grid", gap: 8, gridTemplateColumns: "repeat(auto-fill, minmax(220px, 1fr))" },
  cardName: { fontSize: 13, fontWeight: 500 },
  cardCode: { color: "var(--kx-fg-muted)", fontSize: 12 },
  cardRow: { alignItems: "center", display: "flex", gap: 6 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

export function WorkbenchOrderNewPage() {
  ensureWorkbenchStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [keyword, setKeyword] = useState("");
  // 反查失败（40422 / data null）→ 卡「未配置表单」禁用态（事件回调置位——§2-5-1 失败路径）
  const [unconfigured, setUnconfigured] = useState<Record<string, true>>({});

  // §4-1 键族：["wo-types", "tree"]（scope=enabled——wotype 聚合面；长 staleTime 懒失效）
  const tree = useQuery({
    queryKey: ["wo-types", "tree"],
    queryFn: async () => {
      const { data } = await client.GET("/wo-types/tree", {
        params: { query: { scope: "enabled" } },
      });
      return data ?? [];
    },
    retry: false,
    staleTime: 60_000,
  });
  // §4-1 键族：["order-drafts", "count"] 角标（失败静默——查询错误不渲染徽标、不冒泡告警）
  const draftCount = useQuery({
    queryKey: ["order-drafts", "count"],
    queryFn: async () => {
      const page = await listDrafts({ page: 1, size: 1 });
      return page.total;
    },
    retry: false,
    staleTime: 15_000,
  });

  // 选定后单查反查（§4-1 键族名 ["wo-type-form", typeCode] 保留为 mutation 键——
  // 点击驱动的一次性动作语义，导航 / 置位均在事件回调收口）
  const resolveForm = useMutation({
    mutationKey: ["wo-type-form"],
    mutationFn: async (node: WoTypeNode) => {
      const { data, error } = await client.GET("/wo-types/{typeCode}/form", {
        params: { path: { typeCode: node.typeCode } },
      });
      if (error !== undefined) throw error;
      return { node, bound: data ?? null };
    },
    onSuccess: ({ node, bound }) => {
      if (bound === null) {
        setUnconfigured((prev) => ({ ...prev, [node.typeCode]: true }));
        return;
      }
      void navigate({
        to: "/workbench/orders/new/$formKey",
        params: { formKey: bound.formKey },
        search: { typeCode: node.typeCode, typeName: node.name },
      });
    },
    onError: (_err, node) => {
      setUnconfigured((prev) => ({ ...prev, [node.typeCode]: true }));
    },
  });

  const groups = projectCatalog(tree.data ?? [], keyword);
  const recents = readRecentLaunches();
  const resolvingCode = resolveForm.isPending ? (resolveForm.variables?.typeCode ?? null) : null;

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("workbench.launch.title")}
        desc={t("workbench.launch.stepSelect")}
        actions={
          <Button
            size="sm"
            variant="secondary"
            onClick={() => void navigate({ to: "/workbench/drafts" })}
          >
            {t("workbench.launch.drafts")}
            {draftCount.data !== undefined && draftCount.data > 0 ? ` (${draftCount.data})` : ""}
          </Button>
        }
      />
      <Panel
        title={t("workbench.launch.stepSelect")}
        hint={t("workbench.launch.selectHint")}
        actions={
          <div {...stylex.props(styles.toolbar)}>
            <div {...stylex.props(styles.search)}>
              <Input
                value={keyword}
                onChange={setKeyword}
                size="sm"
                placeholder={t("workbench.launch.searchPlaceholder")}
                ariaLabel={t("workbench.launch.searchPlaceholder")}
              />
            </div>
          </div>
        }
      >
        {recents.length > 0 ? (
          <div {...stylex.props(styles.chips)}>
            <span {...stylex.props(styles.hint)}>{t("workbench.launch.recent")}</span>
            {recents.map((recent) => (
              <ListRow
                key={recent.typeCode}
                variant="chip"
                onClick={() => {
                  void navigate({
                    to: "/workbench/orders/new/$formKey",
                    params: { formKey: recent.formKey },
                    search: { typeCode: recent.typeCode, typeName: recent.name },
                  });
                }}
              >
                {recent.name}
              </ListRow>
            ))}
          </div>
        ) : (
          <div {...stylex.props(styles.hint)}>{t("workbench.launch.recentEmpty")}</div>
        )}
        <div style={{ height: 8 }} />
        {tree.isError ? (
          <Empty
            text={t("workbench.launch.loadFailed")}
            action={
              <Button size="sm" onClick={() => void tree.refetch()}>
                {t("workbench.launch.retry")}
              </Button>
            }
          />
        ) : groups.length === 0 ? (
          <Empty
            text={keyword !== "" ? t("workbench.launch.searchEmpty") : t("workbench.launch.empty")}
          />
        ) : (
          <div {...stylex.props(styles.grid)}>
            {groups.map(({ group, items }) => (
              <div key={group.typeCode} {...stylex.props(styles.group)}>
                <h4 {...stylex.props(styles.groupTitle)}>{group.name}</h4>
                <div {...stylex.props(styles.cards)}>
                  {items.map((node) => {
                    const staticBlocked = launchBlockReasonOf(node) !== null;
                    const unconfiguredBlocked = unconfigured[node.typeCode] === true;
                    const resolving = resolvingCode === node.typeCode;
                    const busy = resolvingCode !== null && !resolving;
                    const blocked = staticBlocked || unconfiguredBlocked || busy;
                    return (
                      <ListRow
                        key={node.typeCode}
                        variant="card"
                        disabled={blocked}
                        style={{
                          alignItems: "flex-start",
                          flexDirection: "column",
                          gap: 4,
                          minWidth: 200,
                        }}
                        onClick={() => resolveForm.mutate(node)}
                      >
                        <span {...stylex.props(styles.cardName)}>
                          {resolving ? "…" : node.name}
                        </span>
                        <span {...stylex.props(styles.cardCode)}>{node.typeCode}</span>
                        <span {...stylex.props(styles.cardRow)}>
                          {staticBlocked ? (
                            <Tag tone="muted">{blockLabelOf(node, t)}</Tag>
                          ) : unconfiguredBlocked ? (
                            <Tag tone="muted">{t("workbench.launch.noForm")}</Tag>
                          ) : null}
                        </span>
                      </ListRow>
                    );
                  })}
                </div>
              </div>
            ))}
          </div>
        )}
      </Panel>
    </div>
  );
}

function blockLabelOf(node: WoTypeNode, t: (key: string) => string): string {
  const reason = launchBlockReasonOf(node);
  return reason === "typeDisabled"
    ? t("workbench.launch.typeDisabled")
    : t("workbench.launch.noForm");
}
