// 未保存离开确认框：宿主承接路由 blocker（站内导航弹确认、关 / 刷新走 beforeunload），
// 组件只负责确认框本身——建表表单因此不感知路由。
import { Button, Dialog } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { ensureTableDesignerStrings } from "./strings";

const I18N = "tableDesigner.";

export interface LeaveConfirmDialogProps {
  open: boolean;
  onStay: () => void;
  onLeave: () => void;
}

export function LeaveConfirmDialog({ open, onStay, onLeave }: LeaveConfirmDialogProps) {
  ensureTableDesignerStrings();
  const { t } = useTranslation();
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onStay();
      }}
      title={t(`${I18N}leaveTitle`)}
      footer={
        <>
          <Button variant="secondary" onClick={onStay}>
            {t(`${I18N}leaveStay`)}
          </Button>
          <Button variant="danger" onClick={onLeave}>
            {t(`${I18N}leaveConfirm`)}
          </Button>
        </>
      }
    >
      {t(`${I18N}leaveBody`)}
    </Dialog>
  );
}
