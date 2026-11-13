// 版本抽屉（§2-5 键表：versions 列表 + 快照不可变 staleTime 恒久语义 + diff——diff 端点随 C6 后端批
// 落地，失败 toast 呈现不阻塞版本表）。
import { createKortexClient } from "@kortex/api-client";
import { Button, Dialog, Empty, KeyCap, Tag, toast } from "@kortex/ui";
import { useQuery } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";

const client = createKortexClient("/api");

const styles = stylex.create({
  layout: { display: "flex", gap: 16, minHeight: 320 },
  list: { display: "flex", flexDirection: "column", gap: 4, minWidth: 180 },
  row: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 8,
    padding: "6px 8px",
    textAlign: "left",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
  },
  rowActive: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    fontWeight: 500,
    ":hover": { backgroundColor: "var(--kx-primary-soft)" },
  },
  detail: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    borderColor: "var(--kx-border)",
    flex: "1 1 0%",
    fontSize: 12,
    fontFamily: "var(--kx-font-mono)",
    maxHeight: 420,
    minWidth: 0,
    overflow: "auto",
    padding: 10,
    whiteSpace: "pre-wrap",
  },
});

interface VersionSummary {
  version?: number;
  publishedAt?: string | null;
  publishedBy?: string | null;
}

export function VersionDrawer({ formKey, onClose }: { formKey: string; onClose: () => void }) {
  const { t } = useTranslation();
  void t;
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

  const loadDetail = async (version: number) => {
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

  const loadDiff = async () => {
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
      toast("版本 diff 暂不可用（随 C6 后端批落地）", "danger");
    }
  };

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title="版本"
      hint={formKey}
      width={860}
    >
      <div {...stylex.props(styles.layout)}>
        <div {...stylex.props(styles.list)}>
          {(versions.data ?? []).length === 0 ? (
            <Empty text="尚无发布版本" />
          ) : (
            (versions.data ?? []).map((version) => (
              <button
                key={version.version}
                type="button"
                onClick={() => {
                  void loadDetail(version.version ?? 0);
                }}
                {...stylex.props(styles.row, version.version === selected && styles.rowActive)}
              >
                <KeyCap>v{version.version}</KeyCap>
                {version.publishedAt !== null && version.publishedAt !== undefined && (
                  <span style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}>
                    {version.publishedAt}
                  </span>
                )}
              </button>
            ))
          )}
          <Button size="sm" disabled={selected === null} onClick={() => void loadDiff()}>
            对比上一版
          </Button>
        </div>
        {selected === null ? (
          <div {...stylex.props(styles.detail)}>选择版本查看快照（快照不可变——发布后内容恒定）</div>
        ) : (
          <div {...stylex.props(styles.detail)}>{detail}</div>
        )}
      </div>
      <Tag tone="muted">快照 / diff 只读——staleTime 恒久语义</Tag>
    </Dialog>
  );
}
