// 会话流程画布页签（/design/modeling/$typeCode/flow——FlowCanvas lazy mount，packages/bpmn 批先例）。
// 载荷链与工作台同源：draftXml / draftVersionNo 取绑定表单的 flow-form 聚合投影（壳层解析入 context）；
// 无绑定表单 / 无流程定义给引导空态（深链各自管线页）。
import { useNavigate } from "@tanstack/react-router";
import { Empty, LinkButton } from "@kortex/ui";
import { Suspense, lazy } from "react";
import { useTranslation } from "react-i18next";
import { useModelingSession } from "../session-context";

// 画布惰性 chunk（bpmn-js 数百 KB 不进首包——React.lazy 边界 + rolldown 自动分包）
const FlowCanvas = lazy(() => import("@/components/flow-canvas"));

export function ModelingSessionFlowCanvas() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const session = useModelingSession();
  const { formKey } = session;

  if (formKey === null) {
    return (
      <Empty
        text={t("modeling.flowNoForm")}
        action={
          <LinkButton underline onClick={() => void navigate({ to: "/design/forms" })}>
            {t("modeling.wizardActionFormList")} →
          </LinkButton>
        }
      />
    );
  }
  if (session.flowFormLoading) {
    return <Empty text={t("flowForms.wbLoading")} />;
  }
  if (session.processDefKey === null) {
    return (
      <Empty
        text={t("modeling.flowNoProcess")}
        action={
          <LinkButton
            underline
            onClick={() =>
              void navigate({ to: "/design/flow-forms/$formKey", params: { formKey } })
            }
          >
            {t("modeling.flowActionWorkbench")}
          </LinkButton>
        }
      />
    );
  }
  return (
    <div
      style={{
        display: "flex",
        flex: "1 1 0%",
        flexDirection: "column",
        height: "100%",
        minHeight: 0,
      }}
    >
      <Suspense fallback={<Empty text={t("flowForms.s4CanvasLoading")} />}>
        <FlowCanvas
          key={`${formKey}:${session.processDefKey}`}
          formKey={formKey}
          defKey={session.processDefKey}
          draftXml={session.flowFormDraftXml}
          draftVersionNo={session.flowFormDraftVersionNo}
        />
      </Suspense>
    </div>
  );
}
