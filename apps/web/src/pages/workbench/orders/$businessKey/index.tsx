// 工单详情占位页（WB5 挂账——详情聚合页随 WB5 批落地；发起成功跳转目标位，
// 占位只承业务号回显，避免向导成功链断链）。
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Empty, Panel } from "@kortex/ui";

export function WorkbenchOrderDetailPlaceholderPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { businessKey } = useParams({ from: "/workbench/orders/$businessKey" });
  return (
    <div style={{ display: "flex", justifyContent: "center", padding: 32 }}>
      <Panel title={t("workbench.orders.placeholderTitle")}>
        <Empty
          text={t("workbench.orders.placeholderText", { businessKey })}
          action={
            <Button size="sm" onClick={() => void navigate({ to: "/workbench/launch" })}>
              {t("workbench.orders.backToLaunch")}
            </Button>
          }
        />
      </Panel>
    </div>
  );
}
