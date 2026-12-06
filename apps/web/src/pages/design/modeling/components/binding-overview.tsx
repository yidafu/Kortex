// 绑定总览只读（R14-c 一等面一期最小壳：字段↔列绑定投影表 + 块×节点矩阵流程轴空态说明；
// 矩阵编辑语义单一落点深链流程画布——R14-d，流程域接入前节点轴为空）。
import { Empty, KeyCap, LinkButton, Panel, Table, TBody, Td, Th, THead, Tr, Tag } from "@kortex/ui";
import { useTranslation } from "react-i18next";
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  unbound: { color: "var(--kx-danger)" },
  note: { color: "var(--kx-fg-muted)", fontSize: 12.5, marginTop: 12 },
  headRow: { alignItems: "center", display: "flex", gap: 12, marginBottom: 12 },
});

export interface BindingOverviewProps {
  fields: readonly {
    fieldKey: string;
    label: string;
    widget: string;
    parentFieldKey?: string | null;
    deprecated?: boolean;
  }[];
  bindings: readonly { fieldKey: string; tableName: string; columnName: string }[];
  onOpenDesigner: () => void;
}

export function BindingOverview({ fields, bindings, onOpenDesigner }: BindingOverviewProps) {
  const { t } = useTranslation();
  const boundOf = new Map(bindings.map((binding) => [binding.fieldKey, binding]));
  const leaves = fields.filter((field) => field.widget !== "subtable" && field.deprecated !== true);
  const unbound = leaves.filter((field) => !boundOf.has(field.fieldKey));
  const subtableKeys = new Set(
    fields.filter((f) => f.widget === "subtable").map((f) => f.fieldKey),
  );
  return (
    <Panel
      title={t("modeling.bindingTitle")}
      actions={
        unbound.length === 0 ? (
          <Tag tone="success" dot>
            {t("modeling.bindingComplete")}
          </Tag>
        ) : (
          <Tag tone="warning" dot>
            {t("modeling.bindingUnboundCount")} {unbound.length}
          </Tag>
        )
      }
    >
      {fields.length === 0 ? (
        <Empty
          text={t("modeling.hintNoForm")}
          action={
            <LinkButton underline onClick={onOpenDesigner}>
              {t("modeling.wizardActionFormList")}
            </LinkButton>
          }
        />
      ) : (
        <>
          <Table ariaLabel={t("modeling.bindingTitle")}>
            <THead>
              <Tr>
                <Th>{t("modeling.bindingField")}</Th>
                <Th>{t("modeling.bindingTable")}</Th>
                <Th>{t("modeling.bindingColumn")}</Th>
              </Tr>
            </THead>
            <TBody>
              {leaves.map((field) => {
                const bound = boundOf.get(field.fieldKey);
                const owner =
                  field.parentFieldKey != null && subtableKeys.has(field.parentFieldKey);
                return (
                  <Tr key={`${field.parentFieldKey ?? "root"}/${field.fieldKey}`}>
                    <Td>
                      {owner && (
                        <span style={{ color: "var(--kx-fg-muted)" }}>
                          {field.parentFieldKey}.{" "}
                        </span>
                      )}
                      {field.label} <KeyCap>{field.fieldKey}</KeyCap>
                    </Td>
                    <Td
                      className={
                        bound === undefined ? stylex.props(styles.unbound).className : undefined
                      }
                    >
                      {bound?.tableName ?? t("modeling.bindingUnbound")}
                    </Td>
                    <Td
                      className={
                        bound === undefined ? stylex.props(styles.unbound).className : undefined
                      }
                    >
                      {bound?.columnName ?? "—"}
                    </Td>
                  </Tr>
                );
              })}
            </TBody>
          </Table>
          <div {...stylex.props(styles.note)}>{t("modeling.bindingFlowEmpty")}</div>
        </>
      )}
    </Panel>
  );
}
