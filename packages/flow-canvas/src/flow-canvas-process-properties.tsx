// 画布属性面板·流程配置卡（process 级 kortex:flowConfig —— 撤回开关 / 转办后原处理人待办可见性）。
// 卡片在「无选中」时挂到 process 根元素（画布空白态）；缺省态（recall=true + ALL）不落 XML，
// 与编译器 toFlowConfig 的缺省值一致——避免把缺省值写成显式属性。
import {
  readKortexExtension,
  removeKortexExtension,
  writeKortexExtension,
  type BasicBusinessObject,
  type BasicElementLike,
  type Modeler,
} from "@kortex/bpmn";
import { FieldHint, Segmented, Switch } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { attrOf } from "./flow-canvas-panel-utils";

const styles = stylex.create({
  card: {
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    flexDirection: "column",
    gap: 6,
    padding: "10px 0",
  },
  cardTitle: { fontSize: 12, fontWeight: 600 },
  fieldCol: { display: "flex", flexDirection: "column", gap: 4 },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
  switchRow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
    justifyContent: "space-between",
  },
});

type Visibility = "ALL" | "CURRENT";

export function FlowConfigCard({
  modeler,
  element,
}: {
  modeler: Modeler;
  element: BasicElementLike & { businessObject: BasicBusinessObject };
}) {
  const { t } = useTranslation();
  const businessObject = element.businessObject;
  const ext = readKortexExtension(businessObject, "kortex:FlowConfig");
  const [recall, setRecall] = useState(attrOf(ext, "recallEnabled") !== "false");
  const [visibility, setVisibility] = useState<Visibility>(() =>
    attrOf(ext, "transferredHandlerVisibility") === "CURRENT" ? "CURRENT" : "ALL",
  );

  const commit = (next: { recall: boolean; visibility: Visibility }) => {
    if (next.recall && next.visibility === "ALL") {
      if (readKortexExtension(businessObject, "kortex:FlowConfig") !== undefined) {
        removeKortexExtension(modeler, element, "kortex:FlowConfig");
      }
      return;
    }
    writeKortexExtension(modeler, element, "kortex:FlowConfig", {
      recallEnabled: next.recall,
      transferredHandlerVisibility: next.visibility,
    });
  };

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelFlowConfig")}</span>
      <div {...stylex.props(styles.switchRow)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelRecallEnabled")}</span>
        <Switch
          checked={recall}
          ariaLabel={t("flowForms.panelRecallEnabled")}
          onChange={(next) => {
            setRecall(next);
            commit({ recall: next, visibility });
          }}
        />
      </div>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelTransferredVisibility")}</span>
        <Segmented<Visibility>
          size="sm"
          value={visibility}
          ariaLabel={t("flowForms.panelTransferredVisibility")}
          onChange={(next) => {
            setVisibility(next);
            commit({ recall, visibility: next });
          }}
          options={[
            { value: "ALL", label: t("flowForms.panelVisibilityAll") },
            { value: "CURRENT", label: t("flowForms.panelVisibilityCurrent") },
          ]}
        />
      </div>
      <FieldHint>{t("flowForms.panelFlowConfigHint")}</FieldHint>
    </div>
  );
}
