// 我发起的速览弹框（§2-5-1——复用列表端点 startedBy=mine page=1 size=5，不建独立聚合）。
import { useQuery } from "@tanstack/react-query";
import { Dialog, Empty } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { listOrders } from "../runtime-client";

export function InitiatedDialog({
  open,
  onOpenChange,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const { t } = useTranslation();
  const preview = useQuery({
    // §4-1 键族：["order-list", minePreview] 变体（速览固定 5 条，不随列表页参数）
    queryKey: ["order-list", "mine-preview"],
    enabled: open,
    queryFn: () => listOrders({ startedBy: "mine", page: 1, size: 5 }),
    retry: false,
  });
  const items = preview.data?.items ?? [];
  return (
    <Dialog
      open={open}
      onOpenChange={onOpenChange}
      title={t("workbench.launch.initiatedDialogTitle")}
    >
      {preview.isError ? (
        <Empty text={t("workbench.launch.listLoadFailed")} />
      ) : items.length === 0 ? (
        <Empty text={t("workbench.launch.emptyInitiated")} />
      ) : (
        <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
          {items.map((entry) => (
            <div key={entry.businessKey} style={{ alignItems: "center", display: "flex", gap: 8 }}>
              <span
                style={{
                  flex: 1,
                  minWidth: 0,
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                  whiteSpace: "nowrap",
                }}
              >
                {entry.title ?? entry.businessKey}
              </span>
              <span style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}>{entry.status}</span>
              <span style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}>
                {entry.startedAt !== undefined
                  ? entry.startedAt.slice(0, 16).replace("T", " ")
                  : ""}
              </span>
            </div>
          ))}
        </div>
      )}
    </Dialog>
  );
}
