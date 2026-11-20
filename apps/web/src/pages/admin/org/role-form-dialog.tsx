import { Button, Dialog, FieldHint, Input, Select, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useRoleMutations } from "./api";
import type { Role, RoleUpsert } from "./api-types";

// 角色新建/编辑弹框：role_key 自由注册（≤64）创建后不可改（编辑态禁输）；
// create 忽略 status 入参（服务端固定）；update 有值才变更 status（停用⇄启用可逆）；
// role_key 重复 42201 回显。

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
});

export function RoleFormDialog(props: { existing: Role | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { create, update } = useRoleMutations();
  const isEdit = props.existing !== null;
  const [roleKey, setRoleKey] = useState(props.existing?.roleKey ?? "");
  const [name, setName] = useState(props.existing?.name ?? "");
  const [description, setDescription] = useState(props.existing?.description ?? "");
  const [status, setStatus] = useState<"unchanged" | "ENABLED" | "DISABLED">("unchanged");
  const [error, setError] = useState("");

  async function submit(): Promise<void> {
    setError("");
    if (roleKey.trim() === "") {
      setError(t("org.roles.roleKeyRequired"));
      return;
    }
    if (name.trim() === "") {
      setError(t("org.roles.nameRequired"));
      return;
    }
    const body: RoleUpsert = {
      roleKey: roleKey.trim(),
      name: name.trim(),
      description: description.trim() === "" ? null : description.trim(),
    };
    if (isEdit && status !== "unchanged") {
      body.status = status;
    }
    try {
      if (isEdit) {
        await update.mutateAsync({ id: props.existing!.id, body });
        toast(t("org.roles.saved"), "success");
      } else {
        await create.mutateAsync(body);
        toast(t("org.roles.created"), "success");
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
          ? t("org.roles.editTitle", { roleKey: props.existing!.roleKey })
          : t("org.roles.createTitle")
      }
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
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.roles.roleKey")}</span>
        <Input
          value={roleKey}
          onChange={setRoleKey}
          disabled={isEdit}
          mono
          placeholder="dispatcher"
          ariaLabel={t("org.roles.roleKey")}
        />
        <FieldHint tone={isEdit ? "danger" : "muted"}>
          {isEdit ? t("org.roles.roleKeyImmutable") : t("org.roles.roleKeyHint")}
        </FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.common.nameLabel")}</span>
        <Input value={name} onChange={setName} ariaLabel={t("org.common.nameLabel")} />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.common.descCol")}</span>
        <Input value={description} onChange={setDescription} />
      </div>
      {isEdit && (
        <div {...stylex.props(styles.field)}>
          <span {...stylex.props(styles.label)}>{t("org.roles.statusField")}</span>
          <Select
            value={status}
            onChange={(value) => setStatus(value as typeof status)}
            options={[
              { value: "unchanged", label: "—" },
              { value: "ENABLED", label: t("org.common.enabled") },
              { value: "DISABLED", label: t("org.common.disabled") },
            ]}
            ariaLabel={t("org.roles.statusField")}
          />
        </div>
      )}
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
