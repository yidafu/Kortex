// 草稿箱弹框（§2-5-1 第一步入口——原仓 launch-drafts-dialog 同名形态承接；
// 角标查询失败静默由第一步页承担，弹框内失败显式可重试）。
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Button, Dialog, Empty, Tag } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { listDrafts, deleteDraft } from "../runtime-client";

export function LaunchDraftsDialog({
  open,
  onOpenChange,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const drafts = useQuery({
    queryKey: ["order-drafts", "list"],
    enabled: open,
    queryFn: () => listDrafts({ page: 1, size: 20 }),
    retry: false,
  });
  const remove = useMutation({
    mutationFn: (draftId: string) => deleteDraft(draftId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: ["order-drafts"] });
    },
  });
  const items = drafts.data?.items ?? [];
  return (
    <Dialog open={open} onOpenChange={onOpenChange} title={t("workbench.launch.draftDialogTitle")}>
      {drafts.isError ? (
        <Empty text={t("workbench.launch.listLoadFailed")} />
      ) : items.length === 0 ? (
        <Empty text={t("workbench.launch.emptyDrafts")} />
      ) : (
        <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
          {items.map((draft) => (
            <div
              key={draft.draftId}
              style={{
                alignItems: "center",
                display: "flex",
                gap: 8,
                justifyContent: "space-between",
              }}
            >
              <div style={{ display: "flex", flexDirection: "column", minWidth: 0 }}>
                <span style={{ fontWeight: 500 }}>{draft.title ?? draft.formKey}</span>
                <span style={{ color: "var(--kx-fg-muted)", fontSize: 12 }}>
                  {draft.formKey}
                  {draft.updatedAt !== undefined
                    ? ` · ${draft.updatedAt.slice(0, 16).replace("T", " ")}`
                    : ""}
                </span>
              </div>
              <div style={{ display: "flex", gap: 6 }}>
                <Button
                  size="sm"
                  variant="primary"
                  onClick={() => {
                    onOpenChange(false);
                    void navigate({
                      to: "/workbench/launch/$formKey",
                      params: { formKey: draft.formKey },
                    });
                  }}
                >
                  {t("workbench.launch.draftResume")}
                </Button>
                <Button
                  size="sm"
                  variant="ghost"
                  disabled={remove.isPending}
                  onClick={() => remove.mutate(draft.draftId)}
                >
                  {t("workbench.launch.draftDelete")}
                </Button>
              </div>
            </div>
          ))}
        </div>
      )}
      {remove.isError ? (
        <div style={{ marginTop: 8 }}>
          <Tag tone="danger">{t("workbench.launch.listLoadFailed")}</Tag>
        </div>
      ) : null}
    </Dialog>
  );
}
