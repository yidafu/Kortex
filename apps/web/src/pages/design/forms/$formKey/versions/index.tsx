// 版本与快照页（P1 列表——：抽屉升页；键表 versions 列表 + 快照不可变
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
  diffBody: { display: "flex", flexDirection: "column", gap: 10 },
  diffSummary: { display: "flex", flexWrap: "wrap", gap: 6 },
  diffEntry: {
    borderColor: "var(--kx-border)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: 8,
  },
  diffHead: { alignItems: "center", display: "flex", flexWrap: "wrap", gap: 6 },
  diffLabel: { fontSize: 12.5, fontWeight: 600 },
  diffMeta: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  diffChanges: {
    display: "flex",
    flexDirection: "column",
    gap: 2,
    margin: 0,
    paddingInlineStart: 18,
  },
  diffProp: { color: "var(--kx-fg-muted)", fontFamily: "var(--kx-font-mono)", fontSize: 11.5 },
});

interface VersionSummary {
  version?: number;
  publishedAt?: string | null;
  publishedBy?: string | null;
}

type FormDiffReport = import("@kortex/api-client").components["schemas"]["FormDiffReport"];
type FormDiffEntry = import("@kortex/api-client").components["schemas"]["FormDiffEntry"];

/** 变更类型 → Tag tone / 文案（结构化 diff 呈现） */
function changeTone(change: string): "success" | "danger" | "warning" {
  if (change === "ADDED") return "success";
  if (change === "REMOVED") return "danger";
  return "warning";
}

function changeLabel(change: string): string {
  if (change === "ADDED") return "新增";
  if (change === "REMOVED") return "移除";
  return "修改";
}

export function FormVersionsPage() {
  ensureDesignStrings();
  const navigate = useNavigate();
  // 路由 C1 接线在途（PENDING_ROUTES 白名单）——strict:false 参数读取（跨路由 mount 安全形）
  const params = useParams({ strict: false }) as { formKey?: string };
  const formKey = params.formKey ?? "";
  const [selected, setSelected] = useState<number | null>(null);
  const [detail, setDetail] = useState("");
  const [diffReport, setDiffReport] = useState<{
    base: number;
    target: number;
    report: FormDiffReport;
  } | null>(null);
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
    setDiffReport(null);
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
      const base = Math.max(1, selected - 1);
      const { data } = await client.GET("/forms/{formKey}/versions/diff", {
        params: {
          path: { formKey },
          query: { base: String(base), target: String(selected) },
        },
      });
      setDiffReport({ base, target: selected, report: data ?? { entries: [] } });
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
        <Panel
          title={
            diffReport === null
              ? "快照（选中版本）"
              : `版本对比 v${diffReport.base} → v${diffReport.target}`
          }
        >
          {diffReport !== null ? (
            <DiffView report={diffReport.report} />
          ) : selected === null ? (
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

/** 结构化 diff 呈现（按字段条目 + 属性级 before → after；不再回显整段 JSON） */
function DiffView({ report }: { report: FormDiffReport }) {
  const entries = (report.entries ?? []) as FormDiffEntry[];
  if (entries.length === 0) {
    return <Empty text="两版无字段差异" />;
  }
  const count = (change: string): number =>
    entries.filter((entry) => entry.change === change).length;
  return (
    <div {...stylex.props(styles.diffBody)}>
      <div {...stylex.props(styles.diffSummary)}>
        <Tag tone="success">{`新增 ${count("ADDED")}`}</Tag>
        <Tag tone="danger">{`移除 ${count("REMOVED")}`}</Tag>
        <Tag tone="warning">{`修改 ${count("MODIFIED")}`}</Tag>
      </div>
      {entries.map((entry) => (
        <div key={`${entry.change}:${entry.path}`} {...stylex.props(styles.diffEntry)}>
          <div {...stylex.props(styles.diffHead)}>
            <Tag tone={changeTone(entry.change)} dot>
              {changeLabel(entry.change)}
            </Tag>
            <span {...stylex.props(styles.diffLabel)}>{entry.label ?? entry.path}</span>
            <KeyCap>{entry.path}</KeyCap>
            {entry.parentFieldKey != null && entry.parentFieldKey !== "" && (
              <span {...stylex.props(styles.diffMeta)}>{`父：${entry.parentFieldKey}`}</span>
            )}
          </div>
          {(entry.changes ?? []).length > 0 && (
            <ul {...stylex.props(styles.diffChanges)}>
              {(entry.changes ?? []).map((change) => (
                <li key={change.property}>
                  <span {...stylex.props(styles.diffProp)}>{change.property}</span>
                  <span>{`：${change.before ?? "∅"} → ${change.after ?? "∅"}`}</span>
                </li>
              ))}
            </ul>
          )}
        </div>
      ))}
    </div>
  );
}
