import { Button, Dialog, FieldHint, Input, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useWoTypeMutations } from "./api";
import { levelOf, parentOf, prefixFormError } from "./wo-type-codes";

// 工单类型新建弹框：AABBCC 编码 + 二/三级前缀必填（固定 4 位、全局唯一、创建后不可改）。
// 前端预校验同构后端（码形态 42234 / 前缀 42235·42236 先拦提示）；父节点存在性交后端。

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
  preview: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    padding: "6px 10px",
  },
});

export function WoTypeCreateDialog(props: { onClose: () => void }) {
  const { t } = useTranslation();
  const create = useWoTypeMutations().create;
  const [typeCode, setTypeCode] = useState("");
  const [name, setName] = useState("");
  const [prefix, setPrefix] = useState("");
  const [sortNo, setSortNo] = useState("0");
  const [error, setError] = useState("");

  const level = levelOf(typeCode.trim());

  async function submit(): Promise<void> {
    setError("");
    const code = typeCode.trim();
    if (level === 0) {
      setError(t("adminMeta.wotypes.codeInvalid"));
      return;
    }
    if (!name.trim()) {
      setError(t("adminMeta.common.nameRequired"));
      return;
    }
    const prefixErr = prefixFormError(prefix.trim().toUpperCase(), level);
    if (prefixErr !== null) {
      setError(t(`adminMeta.wotypes.${prefixErr}`));
      return;
    }
    try {
      await create.mutateAsync({
        typeCode: code,
        name: name.trim(),
        parentCode: level > 1 ? parentOf(code) : null,
        prefix: level > 1 ? prefix.trim().toUpperCase() : null,
        sortNo: Number(sortNo) || 0,
      });
      toast(t("adminMeta.wotypes.typeCreated"), "success");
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
      title={t("adminMeta.wotypes.addType")}
      hint={t("adminMeta.wotypes.codeExplain")}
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
        <span {...stylex.props(styles.label)}>{t("adminMeta.wotypes.typeCode")}</span>
        <Input value={typeCode} onChange={setTypeCode} placeholder="010200" mono />
        <FieldHint>{t("adminMeta.wotypes.typeCodeHint")}</FieldHint>
      </div>
      {level > 0 && (
        <div {...stylex.props(styles.preview)}>
          {t("adminMeta.wotypes.levelPreview", { level: String(level) })}
          {level > 1
            ? ` · ${t("adminMeta.wotypes.parentPreview")} ${parentOf(typeCode.trim())}`
            : ""}
        </div>
      )}
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.common.nameLabel")}</span>
        <Input value={name} onChange={setName} ariaLabel={t("adminMeta.common.nameLabel")} />
        <FieldHint>{t("adminMeta.wotypes.uniqueSibling")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>
          {t("adminMeta.wotypes.prefix")}
          {level > 1 ? " *" : ""}
        </span>
        <Input
          value={prefix}
          onChange={(next) => setPrefix(next.toUpperCase())}
          placeholder="SBWX"
          mono
        />
        <FieldHint>
          {level === 1 ? t("adminMeta.wotypes.level1None") : t("adminMeta.wotypes.prefixRule")}
        </FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("adminMeta.common.siblingSort")}</span>
        <Input value={sortNo} onChange={setSortNo} type="number" />
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
