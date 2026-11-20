import { Button, Dialog, FieldHint, Input, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, usePersonMutations } from "./api";
import type { Person } from "./api-types";

// 人员新建/编辑弹框：username 创建后不可改；编辑携带 version CAS；
// 工号唯一冲突 42201（不走 409——契约 §2.5.1 修正口径）。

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
    marginTop: 8,
    padding: "6px 8px",
  },
});

export function PersonFormDialog(props: { existing: Person | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { create, update } = usePersonMutations();
  const isEdit = props.existing !== null;
  const [username, setUsername] = useState(props.existing?.username ?? "");
  const [name, setName] = useState(props.existing?.name ?? "");
  const [employeeNo, setEmployeeNo] = useState(props.existing?.employeeNo ?? "");
  const [mobile, setMobile] = useState(props.existing?.mobile ?? "");
  const [email, setEmail] = useState(props.existing?.email ?? "");
  const [homeRegion, setHomeRegion] = useState(props.existing?.homeRegionKey ?? "");
  const [serviceRegions, setServiceRegions] = useState(
    (props.existing?.serviceRegionKeys ?? []).join(","),
  );
  const [error, setError] = useState("");

  async function submit(): Promise<void> {
    setError("");
    if (username.trim() === "") {
      setError(t("org.personForm.usernameRequired"));
      return;
    }
    if (name.trim() === "") {
      setError(t("org.personForm.nameRequired"));
      return;
    }
    const regionKeys = serviceRegions
      .split(",")
      .map((key) => key.trim())
      .filter((key) => key !== "");
    try {
      if (isEdit) {
        await update.mutateAsync({
          id: props.existing!.id,
          body: {
            username: props.existing!.username,
            name: name.trim(),
            employeeNo: employeeNo.trim() === "" ? null : employeeNo.trim(),
            mobile: mobile.trim() === "" ? null : mobile.trim(),
            email: email.trim() === "" ? null : email.trim(),
            homeRegionKey: homeRegion.trim() === "" ? null : homeRegion.trim(),
            serviceRegionKeys: regionKeys,
            version: props.existing!.versionNo,
          },
        });
        toast(t("org.personForm.saved"), "success");
      } else {
        await create.mutateAsync({
          username: username.trim(),
          name: name.trim(),
          employeeNo: employeeNo.trim() === "" ? null : employeeNo.trim(),
          mobile: mobile.trim() === "" ? null : mobile.trim(),
          email: email.trim() === "" ? null : email.trim(),
          homeRegionKey: homeRegion.trim() === "" ? null : homeRegion.trim(),
          serviceRegionKeys: regionKeys,
        });
        toast(t("org.personForm.created"), "success");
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
          ? t("org.personForm.editTitle", { name: props.existing!.name })
          : t("org.personForm.createTitle")
      }
      hint={props.existing?.username}
      width={520}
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
        <span {...stylex.props(styles.label)}>{t("org.personForm.username")}</span>
        <Input
          value={username}
          onChange={setUsername}
          disabled={isEdit}
          mono
          placeholder="wang-wei"
        />
        <FieldHint>{t("org.personForm.usernameHint")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.people.colName")}</span>
        <Input value={name} onChange={setName} ariaLabel={t("org.people.colName")} />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.personForm.employeeNo")}</span>
        <Input value={employeeNo} onChange={setEmployeeNo} mono />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.personForm.mobile")}</span>
        <Input value={mobile} onChange={setMobile} />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.personForm.email")}</span>
        <Input value={email} onChange={setEmail} />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.personForm.homeRegion")}</span>
        <Input value={homeRegion} onChange={setHomeRegion} mono />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.personForm.serviceRegions")}</span>
        <Input value={serviceRegions} onChange={setServiceRegions} mono />
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
      {!isEdit && <div {...stylex.props(styles.note)}>{t("org.personForm.note")}</div>}
    </Dialog>
  );
}
