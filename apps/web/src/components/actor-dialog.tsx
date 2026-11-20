import { Button, Dialog, Input, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { DEFAULT_DEV_ACTOR, currentActorId, setDevActorId } from "../lib/actor";

const styles = stylex.create({
  field: {
    display: "flex",
    flexDirection: "column",
    gap: 6,
  },
  label: {
    fontSize: 13,
    fontWeight: 500,
  },
  note: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.55,
    marginTop: 8,
  },
});

/**
 * 操作人身份设置弹框（AppShell 头像点击进入——auth 面落码前的开发档身份载体；
 * 保存即写 localStorage，后续请求以 X-Actor-Id 头携带）。
 * 挂载期开关：open 态由父级条件挂载（key 重挂——oxlint set-state-in-effect 硬错规避），
 * 故 useState 初值即打开时实时身份，无 effect 兜底。
 */
export function ActorDialog({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation();
  const [value, setValue] = useState(() => currentActorId());
  const save = () => {
    setDevActorId(value.trim());
    // 留空 = 恢复缺省（setDevActorId 空串语义），提示以生效值为准
    toast(t("shell.actor.saved", { id: currentActorId() }), "success");
    onClose();
  };
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title={t("shell.actor.title")}
      hint="X-Actor-Id"
      width={420}
      footer={
        <>
          <Button variant="secondary" onClick={onClose}>
            {t("shell.actor.cancel")}
          </Button>
          <Button variant="primary" onClick={save}>
            {t("shell.actor.save")}
          </Button>
        </>
      }
    >
      <div {...stylex.props(styles.field)}>
        <label {...stylex.props(styles.label)} htmlFor="actor-id-input">
          {t("shell.actor.label")}
        </label>
        <Input
          id="actor-id-input"
          value={value}
          onChange={setValue}
          placeholder={DEFAULT_DEV_ACTOR}
        />
        <p {...stylex.props(styles.note)}>{t("shell.actor.note")}</p>
      </div>
    </Dialog>
  );
}
