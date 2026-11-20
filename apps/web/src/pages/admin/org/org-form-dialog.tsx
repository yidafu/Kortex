import { Button, Dialog, FieldHint, Input, Select, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { allowedChildTypes, errText, useOrgMutations } from "./api";
import type { OrgType, OrgUnit } from "./api-types";

// 组织新建/编辑弹框：层级矩阵前端预演（allowedChildTypes——后端 42210/42211 兜底同源镜像）；
// org_key 创建后不可改；编辑仅 name/sortOrder（orgType/parentId 结构面走移动子树 + 后端矩阵校验）。

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    padding: "6px 8px",
  },
});

const ORG_TYPE_OPTIONS: readonly { value: OrgType; label: string }[] = [
  { value: "GROUP", label: "集团" },
  { value: "COMPANY", label: "公司" },
  { value: "DEPT", label: "部门" },
  { value: "CREW", label: "班组" },
  { value: "POSITION", label: "岗位" },
];

export function OrgFormDialog(props: {
  /** null = 根层新建 */
  parent: OrgUnit | null;
  /** 非空 = 编辑态 */
  existing: OrgUnit | null;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { create, update } = useOrgMutations();
  const isEdit = props.existing !== null;
  const allowedTypes = isEdit
    ? [props.existing!.orgType]
    : allowedChildTypes(props.parent?.orgType ?? null);
  const [orgKey, setOrgKey] = useState(props.existing?.orgKey ?? "");
  const [name, setName] = useState(props.existing?.name ?? "");
  const [orgType, setOrgType] = useState<OrgType>(props.existing?.orgType ?? allowedTypes[0]!);
  const [sortNo, setSortNo] = useState(String(props.existing?.sortOrder ?? 0));
  const [error, setError] = useState("");

  const typeOptions = ORG_TYPE_OPTIONS.filter((option) => allowedTypes.includes(option.value));
  const allowedLabel = allowedTypes
    .map((value) => ORG_TYPE_OPTIONS.find((option) => option.value === value)?.label ?? value)
    .join(" / ");

  async function submit(): Promise<void> {
    setError("");
    if (orgKey.trim() === "") {
      setError(t("org.orgForm.orgKeyRequired"));
      return;
    }
    if (name.trim() === "") {
      setError(t("org.orgForm.nameRequired"));
      return;
    }
    try {
      if (isEdit) {
        await update.mutateAsync({
          id: props.existing!.id,
          body: {
            orgKey: props.existing!.orgKey,
            name: name.trim(),
            orgType: props.existing!.orgType,
            parentId: props.existing!.parentId ?? null,
            sortOrder: Number(sortNo) || 0,
            departureHandoverPolicy: props.existing!.departureHandoverPolicy,
            crewGroupRosterEnabled: props.existing!.crewGroupRosterEnabled,
            version: props.existing!.versionNo,
          },
        });
        toast(t("org.orgForm.saved"), "success");
      } else {
        await create.mutateAsync({
          body: {
            orgKey: orgKey.trim(),
            name: name.trim(),
            orgType,
            parentId: props.parent?.id ?? null,
            sortOrder: Number(sortNo) || 0,
            departureHandoverPolicy: "PROMPT_MANUAL",
            crewGroupRosterEnabled: true,
          },
        });
        toast(t("org.orgForm.created"), "success");
      }
      props.onClose();
    } catch (e) {
      setError(errText(e));
    }
  }

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={
        isEdit
          ? t("org.orgForm.editTitle", { name: props.existing!.name })
          : props.parent !== null
            ? t("org.orgForm.createChildTitle", { parent: props.parent.name })
            : t("org.orgForm.createRootTitle")
      }
      hint={props.existing?.orgKey}
      width={480}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("org.common.cancel")}
          </Button>
          <Button
            variant="primary"
            disabled={create.isPending || update.isPending}
            onClick={() => void submit()}
          >
            {isEdit ? t("org.common.save") : t("org.common.create")}
          </Button>
        </div>
      }
    >
      {!isEdit && (
        <div {...stylex.props(styles.field)}>
          <span {...stylex.props(styles.label)}>{t("org.orgForm.orgKey")}</span>
          <Input value={orgKey} onChange={setOrgKey} placeholder="hq-rd-center" mono />
          <FieldHint>{t("org.orgForm.orgKeyHint")}</FieldHint>
        </div>
      )}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.common.nameLabel")}</span>
        <Input value={name} onChange={setName} ariaLabel={t("org.common.nameLabel")} />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.orgForm.orgType")}</span>
        <Select
          value={orgType}
          onChange={(value) => setOrgType(value as OrgType)}
          options={typeOptions}
          disabled={isEdit}
          ariaLabel={t("org.orgForm.orgType")}
        />
        <FieldHint>
          {isEdit
            ? t("org.orgForm.hierarchyNote")
            : t("org.orgForm.orgTypeHint", { allowed: allowedLabel })}
        </FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.orgForm.sortNo")}</span>
        <Input value={sortNo} onChange={setSortNo} type="number" />
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
      {!isEdit && <div {...stylex.props(styles.note)}>{t("org.orgForm.hierarchyNote")}</div>}
    </Dialog>
  );
}
