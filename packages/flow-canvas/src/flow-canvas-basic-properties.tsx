// 画布属性面板·基本属性卡（所有图元与流程根共用）：名称 / 文档 / 只读 ID。
// 名称是画布标签与节点大纲的显示源；文档是标准 BPMN documentation（编译器不读、引擎不执行）。
// 连线名的唯一写面在连线条件卡（同一属性两处写面必分叉），故 nameEditable=false 时只留文档与 ID。
import {
  readElementDocumentation,
  readElementId,
  readElementName,
  writeElementDocumentation,
  writeElementName,
  type BasicElementLike,
  type Modeler,
} from "@kortex/bpmn";
import { FieldHint, Input, Textarea } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";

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
  idValue: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11,
    overflowWrap: "anywhere",
  },
});

/** 属性卡拿到的图元最小面：shape / connection / process 根元素共用（businessObject 同构） */
export type BasicCardElement = BasicElementLike;

export function BasicPropertiesCard({
  modeler,
  element,
  nameEditable = true,
}: {
  modeler: Modeler;
  element: BasicCardElement;
  /** false = 名称由连线条件卡承载（连线本体；避免同一属性两个写面） */
  nameEditable?: boolean;
}) {
  const { t } = useTranslation();
  const businessObject = element.businessObject;
  const [name, setName] = useState(readElementName(businessObject));
  const [documentation, setDocumentation] = useState(readElementDocumentation(businessObject));

  const commitName = () => {
    if (name.trim() === readElementName(businessObject)) return;
    writeElementName(modeler, element, name);
  };

  const commitDocumentation = () => {
    if (documentation.trim() === readElementDocumentation(businessObject)) return;
    writeElementDocumentation(modeler, element, documentation);
  };

  return (
    <div {...stylex.props(styles.card)}>
      <span {...stylex.props(styles.cardTitle)}>{t("flowForms.panelBasic")}</span>
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelElementId")}</span>
        <span {...stylex.props(styles.idValue)}>{readElementId(businessObject)}</span>
      </div>
      {nameEditable && (
        <div {...stylex.props(styles.fieldCol)}>
          <span {...stylex.props(styles.label)}>{t("flowForms.panelName")}</span>
          <Input
            value={name}
            onChange={setName}
            ariaLabel={t("flowForms.panelName")}
            onBlur={commitName}
          />
        </div>
      )}
      <div {...stylex.props(styles.fieldCol)}>
        <span {...stylex.props(styles.label)}>{t("flowForms.panelDocumentation")}</span>
        <Textarea
          value={documentation}
          onChange={setDocumentation}
          rows={2}
          ariaLabel={t("flowForms.panelDocumentation")}
          onBlur={commitDocumentation}
        />
        <FieldHint>{t("flowForms.panelDocumentationHint")}</FieldHint>
      </div>
    </div>
  );
}
