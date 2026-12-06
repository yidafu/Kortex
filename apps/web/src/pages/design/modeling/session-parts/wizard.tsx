// 会话搭建向导页签（/design/modeling/$typeCode/wizard——WizardPanel mount，R14-j 硬锁运行形态；
// ⑤ 走完落回概览（自由模式）+ toast）。步骤条/硬锁判据 = session.ts 推导（壳层供给）。
import { useNavigate } from "@tanstack/react-router";
import { toast } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import { WizardPanel } from "../components/wizard-panel";
import { useModelingSession } from "../session-context";

export function ModelingSessionWizard() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const session = useModelingSession();
  return (
    <WizardPanel
      steps={session.steps.map((step) => ({ ...step, label: t(step.labelKey) }))}
      focusKey={session.wizardFocusKey}
      unlockedThrough={session.unlockedThrough}
      onOpenDesigner={session.openDesigner}
      onOpenTables={() => {
        void navigate({ to: "/design/tables" });
      }}
      onOpenFormList={() => {
        void navigate({ to: "/design/forms" });
      }}
      onFinish={() => {
        void navigate({ to: "/design/modeling/$typeCode", params: { typeCode: session.typeCode } });
        toast(t("modeling.wizardDone"), "success");
      }}
    />
  );
}
