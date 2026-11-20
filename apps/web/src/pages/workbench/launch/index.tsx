// 发起向导第一步（§2-5-1：TypeGrid 类型栅格 + RecentChips + 草稿箱 / 我发起的速览弹框；
// 原仓 launch/index.tsx R10 换轨承接）。反查 40422 / data null → 卡「未配置表单」禁用态
// （mutation 事件回调置位，勿 effect setState）；树加载失败 = 错误态可重试；禁用卡置灰
// 不可进第二步；发起成功 chips 写入由第二步会话收尾承担。
import type { components } from "@kortex/api-client";
import { createKortexClient } from "@kortex/api-client";
import { useMutation, useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { Button, Empty, Input, Panel, Tag } from "@kortex/ui";
import { launchBlockReasonOf, projectCatalog } from "./catalog";
import { LaunchDraftsDialog } from "./launch-drafts-dialog";
import { InitiatedDialog } from "./initiated-dialog";
import { listDrafts } from "../runtime-client";
import { readRecentLaunches } from "./use-launch-session";

const client = createKortexClient("/api");

type WoTypeNode = components["schemas"]["WoTypeNode"];

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    minHeight: 0,
    overflowY: "auto",
    padding: "16px 24px",
  },
  toolbar: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 8 },
  search: { width: 240 },
  spacer: { flex: 1 },
  chips: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  chip: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 999,
    borderWidth: 1,
    color: "var(--kx-fg)",
    cursor: "pointer",
    fontSize: 12,
    padding: "3px 10px",
  },
  grid: { display: "flex", flexDirection: "column", gap: 16 },
  group: { display: "flex", flexDirection: "column", gap: 8 },
  groupTitle: { color: "var(--kx-fg-muted)", fontSize: 12.5, fontWeight: 600, margin: 0 },
  cards: { display: "flex", flexWrap: "wrap", gap: 8 },
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    cursor: "pointer",
    display: "flex",
    flexDirection: "column",
    gap: 4,
    minWidth: 200,
    padding: "10px 12px",
    textAlign: "left",
    ":hover": { borderColor: "var(--kx-primary)" },
  },
  cardDisabled: {
    backgroundColor: "var(--kx-surface-2)",
    color: "var(--kx-fg-muted)",
    cursor: "default",
    ":hover": { borderColor: "var(--kx-border)" },
  },
  cardName: { fontSize: 13, fontWeight: 500 },
  cardCode: { color: "var(--kx-fg-muted)", fontSize: 12 },
  cardRow: { alignItems: "center", display: "flex", gap: 6 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

export function WorkbenchLaunchPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [keyword, setKeyword] = useState("");
  const [draftsOpen, setDraftsOpen] = useState(false);
  const [initiatedOpen, setInitiatedOpen] = useState(false);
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
  // §4-1 键族：["order-drafts", "count"] 角标（失败静默——原仓 launch/index.tsx 同态：
  // 查询错误不渲染徽标、不冒泡告警）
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
        to: "/workbench/launch/$formKey",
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
      <Panel
        title={t("workbench.launch.title")}
        hint={t("workbench.launch.stepSelect")}
        actions={
          <div {...stylex.props(styles.toolbar)}>
            <Button size="sm" onClick={() => setInitiatedOpen(true)}>
              {t("workbench.launch.initiated")}
            </Button>
            <Button size="sm" onClick={() => setDraftsOpen(true)}>
              {t("workbench.launch.drafts")}
              {draftCount.data !== undefined && draftCount.data > 0 ? ` (${draftCount.data})` : ""}
            </Button>
            <div {...stylex.props(styles.spacer)} />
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
              <button
                key={recent.typeCode}
                type="button"
                {...stylex.props(styles.chip)}
                onClick={() => {
                  void navigate({
                    to: "/workbench/launch/$formKey",
                    params: { formKey: recent.formKey },
                    search: { typeCode: recent.typeCode, typeName: recent.name },
                  });
                }}
              >
                {recent.name}
              </button>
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
                    return (
                      <button
                        key={node.typeCode}
                        type="button"
                        disabled={staticBlocked || unconfiguredBlocked || busy}
                        {...stylex.props(
                          styles.card,
                          (staticBlocked || unconfiguredBlocked || busy) && styles.cardDisabled,
                        )}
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
                      </button>
                    );
                  })}
                </div>
              </div>
            ))}
          </div>
        )}
        <div {...stylex.props(styles.hint)} style={{ marginTop: 12 }}>
          {t("workbench.launch.selectHint")}
        </div>
      </Panel>
      <LaunchDraftsDialog open={draftsOpen} onOpenChange={setDraftsOpen} />
      <InitiatedDialog open={initiatedOpen} onOpenChange={setInitiatedOpen} />
    </div>
  );
}

function blockLabelOf(node: WoTypeNode, t: (key: string) => string): string {
  const reason = launchBlockReasonOf(node);
  return reason === "typeDisabled"
    ? t("workbench.launch.typeDisabled")
    : t("workbench.launch.noForm");
}
