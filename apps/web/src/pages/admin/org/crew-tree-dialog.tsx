import { Button, Dialog, FieldHint, Input, Textarea, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useCrewTreeMutations } from "./api";
import type { CrewTree } from "./api-types";

// 班组树新建/编辑弹框：tree_key kebab-case 前端预校验（^[a-z0-9]+(-[a-z0-9]+)*$，42201 同式）；
// tree_key 创建后不可改；编辑仅 name/description（version CAS）。

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
});

const TREE_KEY_PATTERN = /^[a-z0-9]+(-[a-z0-9]+)*$/;

export function CrewTreeDialog(props: { existing: CrewTree | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { create, update } = useCrewTreeMutations();
  const isEdit = props.existing !== null;
  const [treeKey, setTreeKey] = useState(props.existing?.treeKey ?? "");
  const [name, setName] = useState(props.existing?.name ?? "");
  const [description, setDescription] = useState(props.existing?.description ?? "");
  const [error, setError] = useState("");

  async function submit(): Promise<void> {
    setError("");
    if (!isEdit && !TREE_KEY_PATTERN.test(treeKey.trim())) {
      setError(t("org.crews.treeKeyInvalid"));
      return;
    }
    if (name.trim() === "") {
      setError(t("org.crews.nameRequired"));
      return;
    }
    try {
      if (isEdit) {
        await update.mutateAsync({
          treeKey: props.existing!.treeKey,
          body: {
            name: name.trim(),
            description: description.trim() === "" ? null : description.trim(),
            version: props.existing!.versionNo,
          },
        });
        toast(t("org.crews.saved"), "success");
      } else {
        await create.mutateAsync({
          treeKey: treeKey.trim(),
          name: name.trim(),
          description: description.trim() === "" ? null : description.trim(),
        });
        toast(t("org.crews.created"), "success");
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
          ? t("org.crews.editTitle", { name: props.existing!.name })
          : t("org.crews.createTitle")
      }
      hint={props.existing?.treeKey}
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
          <span {...stylex.props(styles.label)}>{t("org.crews.treeKey")}</span>
          <Input value={treeKey} onChange={setTreeKey} placeholder="grid-a" mono />
          <FieldHint>{t("org.crews.treeKeyHint")}</FieldHint>
        </div>
      )}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.common.nameLabel")}</span>
        <Input value={name} onChange={setName} ariaLabel={t("org.common.nameLabel")} />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.common.descCol")}</span>
        <Textarea value={description} onChange={setDescription} rows={3} />
        <FieldHint>{t("org.crewForm.descHint")}</FieldHint>
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
