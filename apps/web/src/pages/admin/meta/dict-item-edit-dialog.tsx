import { Button, Dialog, FieldHint, Input, Select, Textarea, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useMemo, useState } from "react";
import { errText, useDictItemMutations } from "./api";
import type { DictItem, DictType } from "./api-types";
import { fullPathLabel } from "./dict-shared";

// 字典项编辑弹框：新增（item_code 创建后不可改）与编辑（label/排序/ext_json/启停）。
// FLAT 无父项选择；TREE 可挂父级（层级上限与父项合法性由后端校验 42231/42233）。
// 由父组件条件挂载（editing 状态存在即渲染），挂载即打开。

const KEY_PATTERN = /^[a-z][a-z0-9]*(-[a-z0-9]+)*$/;

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
});

export function DictItemEditDialog(props: {
  dictType: DictType;
  items: DictItem[];
  /** null = 新增 */
  editing: DictItem | null;
  defaultParentCode: string;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { create, update } = useDictItemMutations();
  const { dictType, items, editing } = props;
  const [itemCode, setItemCode] = useState(editing?.itemCode ?? "");
  const [label, setLabel] = useState(editing?.label ?? "");
  const [parentCode, setParentCode] = useState(editing?.parentCode ?? props.defaultParentCode);
  const [sortNo, setSortNo] = useState(String(editing?.sortNo ?? 0));
  const [extJson, setExtJson] = useState(
    editing?.extJson ? JSON.stringify(editing.extJson, null, 2) : "",
  );
  const [error, setError] = useState("");
  const isTree = dictType.structure === "TREE";

  /** 可挂父候选 = 启用项且排除自身（父项存在性/层级上限后端兜底） */
  const parentOptions = useMemo(
    () =>
      items
        .filter((item) => item.status === "ENABLED" && item.itemCode !== editing?.itemCode)
        .map((item) => ({ value: item.itemCode, label: fullPathLabel(items, item.itemCode) })),
    [items, editing],
  );

  async function submit(): Promise<void> {
    setError("");
    if (!label.trim()) {
      setError(t("adminMeta.dicts.labelRequired"));
      return;
    }
    let ext: Record<string, unknown> | null = null;
    if (extJson.trim() !== "") {
      try {
        ext = JSON.parse(extJson) as Record<string, unknown>;
      } catch {
        setError(t("adminMeta.dicts.invalidJson"));
        return;
      }
    }
    try {
      if (editing !== null) {
        await update.mutateAsync({
          dictKey: dictType.dictKey,
          itemCode: editing.itemCode,
          body: {
            label: label.trim(),
            sortNo: Number(sortNo) || 0,
            extJson: ext,
            version: editing.versionNo,
          },
        });
        toast(t("adminMeta.dicts.itemUpdated"), "success");
      } else {
        const code = itemCode.trim();
        if (!KEY_PATTERN.test(code) || code.length < 2) {
          setError(t("adminMeta.dicts.itemCodeRule"));
          return;
        }
        await create.mutateAsync({
          dictKey: dictType.dictKey,
          body: {
            itemCode: code,
            label: label.trim(),
            parentCode: isTree ? parentCode || null : null,
            sortNo: Number(sortNo) || 0,
            extJson: ext,
          },
        });
        toast(t("adminMeta.dicts.itemCreated"), "success");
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
        editing !== null
          ? t("adminMeta.dicts.editItem", { name: editing.label })
          : t("adminMeta.dicts.addItemTitle")
      }
      hint={editing !== null ? editing.itemCode : t("adminMeta.dicts.itemCodeNote")}
      width={500}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("adminMeta.common.cancel")}
          </Button>
          <Button
            variant="primary"
            disabled={create.isPending || update.isPending}
            onClick={() => void submit()}
          >
            {t("adminMeta.common.save")}
          </Button>
        </div>
      }
    >
      {editing === null && (
        <div {...stylex.props(styles.field)}>
          <span {...stylex.props(styles.label)}>{t("adminMeta.dicts.itemCodeLabel")}</span>
          <Input value={itemCode} onChange={setItemCode} placeholder="eq-cnc" mono />
          <FieldHint>{t("adminMeta.dicts.keyKebabHint")}</FieldHint>
        </div>
      )}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.dicts.displayLabel")}</span>
        <Input value={label} onChange={setLabel} />
      </div>
      {isTree && (
        <div {...stylex.props(styles.field)}>
          <span {...stylex.props(styles.label)}>{t("adminMeta.dicts.parent")}</span>
          <Select
            value={parentCode}
            onChange={setParentCode}
            options={parentOptions}
            placeholder={t("adminMeta.dicts.topLevel")}
            ariaLabel={t("adminMeta.dicts.parent")}
          />
          <FieldHint>{t("adminMeta.dicts.parentHint")}</FieldHint>
        </div>
      )}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.common.siblingSort")}</span>
        <Input value={sortNo} onChange={setSortNo} type="number" />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>ext_json</span>
        <Textarea value={extJson} onChange={setExtJson} rows={3} mono />
        <FieldHint>{t("adminMeta.dicts.extJsonHint")}</FieldHint>
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
