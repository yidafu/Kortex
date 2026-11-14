import { Button, Dialog, FieldHint, Input, Select, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useDictTypeMutations } from "./api";

// 字典类型新建弹框：dict_key 与结构形态创建后不可改（改形态 = 新建字典 + 字段换绑）。
// K2 无 FormDialog 基线件——Dialog + 显式 footer 按钮组合（错误行内 12px danger 呈现）。

const KEY_PATTERN = /^[a-z][a-z0-9]*(-[a-z0-9]+)*$/;

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
});

/** dict_key 代理键预填（可改，创建后不可改语义不变） */
function autoKey(): string {
  return `dict-${Math.random().toString(36).slice(2, 8)}`;
}

export function DictTypeCreateDialog(props: { onClose: () => void }) {
  const { t } = useTranslation();
  const create = useDictTypeMutations().create;
  const [dictKey, setDictKey] = useState(autoKey);
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [structure, setStructure] = useState<"FLAT" | "TREE">("FLAT");
  const [error, setError] = useState("");

  async function submit(): Promise<void> {
    setError("");
    const key = dictKey.trim();
    if (!KEY_PATTERN.test(key) || key.length < 2) {
      setError(t("adminMeta.dicts.dictKeyRule"));
      return;
    }
    if (!name.trim()) {
      setError(t("adminMeta.common.nameRequired"));
      return;
    }
    try {
      await create.mutateAsync({
        dictKey: key,
        name: name.trim(),
        description: description.trim() || null,
        structure,
      });
      toast(t("adminMeta.dicts.typeCreated"), "success");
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
      title={t("adminMeta.dicts.createTypeTitle")}
      hint={t("adminMeta.dicts.structureExplain")}
      width={480}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("adminMeta.common.cancel")}
          </Button>
          <Button variant="primary" disabled={create.isPending} onClick={() => void submit()}>
            {t("adminMeta.common.create")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.dicts.dictKeyLabel")}</span>
        <Input value={dictKey} onChange={setDictKey} placeholder="fault-category" mono />
        <FieldHint>{t("adminMeta.dicts.keyKebabHint")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.common.nameLabel")}</span>
        <Input
          value={name}
          onChange={setName}
          placeholder={t("adminMeta.dicts.exampleName")}
          ariaLabel={t("adminMeta.common.nameLabel")}
        />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.common.description")}</span>
        <Input value={description} onChange={setDescription} />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.dicts.structure")}</span>
        <Select
          value={structure}
          onChange={(next) => setStructure(next === "TREE" ? "TREE" : "FLAT")}
          options={[
            { value: "FLAT", label: t("adminMeta.dicts.structureFlat") },
            { value: "TREE", label: t("adminMeta.dicts.structureTree") },
          ]}
          ariaLabel={t("adminMeta.dicts.structure")}
        />
        <FieldHint>{t("adminMeta.dicts.structureImmutableHint")}</FieldHint>
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
