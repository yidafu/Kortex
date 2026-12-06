// 版本与快照页（P1 列表——路由布局方案 §4.2：抽屉升页；§2-5 键表 versions 列表 + 快照不可变
// staleTime 恒久语义 + diff（服务端结构化 diff——键集增删改 + 投影变更，失败 toast 不阻塞）。
// 版本表选中 → 右侧快照 JSON 只读；「对比上一版」按选中版本取 base = max(1, v-1)。
import { createKortexClient } from "@kortex/api-client";
import { Button, Empty, KeyCap, ListRow, PageHeader, Panel, Tag, toast } from "@kortex/ui";
import { useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useNavigate, useParams } from "@tanstack/react-router";
import { fmtDateTime } from "../../../../../lib/fmt";
import { ensureDesignStrings } from "../../../strings";

const client = createKortexClient("/api");

const styles = stylex.create({
  page: { display: "flex", flexDirection: "column", minHeight: 0 },
  grid: {
    alignItems: "start",
    display: "grid",
    gap: 12,
    gridTemplateColumns: "minmax(0, 7fr) minmax(0, 5fr)",
    "@media (max-width: 1279px)": {
      gridTemplateColumns: "minmax(0, 1fr)",
    },
  },
  listBody: { display: "flex", flexDirection: "column", gap: 12 },
  versionTime: { color: "var(--kx-fg-muted)", fontSize: 12 },
  detail: {
    backgroundColor: "var(--kx-surface-2)",
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    flex: "1 1 0%",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    maxHeight: 520,
    minWidth: 0,
    overflow: "auto",
    padding: 10,
    whiteSpace: "pre-wrap",
  },
  actions: { alignItems: "center", display: "flex", gap: 8 },
});

interface VersionSummary {
  version?: number;
  publishedAt?: string | null;
  publishedBy?: string | null;
}

export function FormVersionsPage() {
  ensureDesignStrings();
  const navigate = useNavigate();
  // 路由 C1 接线在途（PENDING_ROUTES 白名单）——strict:false 参数读取（跨路由 mount 安全形）
  const params = useParams({ strict: false }) as { formKey?: string };
  const formKey = params.formKey ?? "";
  const [selected, setSelected] = useState<number | null>(null);
  const [detail, setDetail] = useState("");
  const versions = useQuery({
    queryKey: ["form-versions", formKey],
    queryFn: async () => {
      const { data } = await client.GET("/forms/{formKey}/versions", {
        params: { path: { formKey } },
      });
      return (data ?? []) as VersionSummary[];
    },
  });

  const loadDetail = async (version: number): Promise<void> => {
    setSelected(version);
    try {
      const { data } = await client.GET("/forms/{formKey}/versions/{version}", {
        params: { path: { formKey, version: String(version) } },
      });
      setDetail(JSON.stringify(data ?? {}, null, 2));
    } catch {
      setDetail("快照装载失败");
    }
  };

  const loadDiff = async (): Promise<void> => {
    if (selected === null) return;
    try {
      const { data } = await client.GET("/forms/{formKey}/versions/diff", {
        params: {
          path: { formKey },
          query: { base: String(Math.max(1, selected - 1)), target: String(selected) },
        },
      });
      setDetail(JSON.stringify(data ?? {}, null, 2));
    } catch {
      toast("版本 diff 暂不可用", "danger");
    }
  };

  const rows = versions.data ?? [];

  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title="版本与快照"
        badge={formKey}
        backLabel="返回设计器"
        onBack={() => {
          void navigate({ to: "/design/forms/$formKey", params: { formKey } });
        }}
        actions={
          <div {...stylex.props(styles.actions)}>
            <Button size="sm" disabled={selected === null} onClick={() => void loadDiff()}>
              对比上一版
            </Button>
          </div>
        }
      />
      <div {...stylex.props(styles.grid)}>
        <Panel title="版本列表" hint="快照 / diff 只读">
          <div {...stylex.props(styles.listBody)}>
            {versions.isPending ? (
              <Empty text="…" />
            ) : rows.length === 0 ? (
              <Empty text="尚无发布版本" />
            ) : (
              rows.map((version) => {
                const active = version.version === selected;
                return (
                  <ListRow
                    key={version.version}
                    variant="card"
                    selected={active}
                    onClick={() => {
                      void loadDetail(version.version ?? 0);
                    }}
                  >
                    <KeyCap>v{version.version}</KeyCap>
                    {version.publishedAt !== null && version.publishedAt !== undefined && (
                      <span {...stylex.props(styles.versionTime)}>
                        {fmtDateTime(version.publishedAt)}
                      </span>
                    )}
                    {version.publishedBy !== null && version.publishedBy !== undefined && (
                      <Tag tone="muted">{version.publishedBy}</Tag>
                    )}
                  </ListRow>
                );
              })
            )}
          </div>
        </Panel>
        <Panel title="快照（选中版本）">
          {selected === null ? (
            <div {...stylex.props(styles.detail)}>
              选择版本查看快照（快照不可变——发布后内容恒定）
            </div>
          ) : (
            <div {...stylex.props(styles.detail)}>{detail}</div>
          )}
        </Panel>
      </div>
    </div>
  );
}
