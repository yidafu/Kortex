import { Button, Dialog, FieldHint, Input, Select, Textarea, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, proxyOverlaps, useProxyMutations } from "./api";
import type { Person, ProxyConfig, ProxyUpsert } from "./api-types";

// 代理配置新建/编辑弹框（区间互斥双保险的前端半边）：
// ① 起止倒序前端拦截（42201 同式）；② 代理人 = 本人拦截；③ 区间重叠 listOverlapping 前置
// （与既有配置集比对——proxyOverlaps 同式判定，编辑态排除自身）；④ 后端 42201 同码兜底回显。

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

/** datetime-local 值 → ISO（无时区后缀由 Date 解析本地时区——契约 date-time 载体） */
function toIso(value: string): string | null {
  if (value.trim() === "") return null;
  const parsed = new Date(value);
  return Number.isNaN(parsed.getTime()) ? null : parsed.toISOString();
}

export function ProxyFormDialog(props: {
  /** 被代理人（编辑态 = 已选定人员，代理人选择面为本弹框主体） */
  person: Person;
  /** 编辑态既有配置 */
  existing: ProxyConfig | null;
  /** 同被代理人的既有配置集（重叠预检源） */
  existingList: ProxyConfig[];
  /** 人员候选（代理人下拉——排除本人） */
  candidates: Person[];
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { create, update } = useProxyMutations();
  const isEdit = props.existing !== null;
  const [proxyId, setProxyId] = useState(
    props.existing !== null ? String(props.existing.proxyPersonId) : "",
  );
  const [startAt, setStartAt] = useState(
    props.existing !== null ? props.existing.startAt.slice(0, 16) : "",
  );
  const [endAt, setEndAt] = useState(
    props.existing?.endAt != null ? props.existing.endAt.slice(0, 16) : "",
  );
  const [reason, setReason] = useState(props.existing?.reason ?? "");
  const [error, setError] = useState("");

  const proxyOptions = props.candidates
    .filter((candidate) => candidate.id !== props.person.id)
    .map((candidate) => ({
      value: String(candidate.id),
      label: `${candidate.name}（${candidate.username}）`,
    }));

  async function submit(): Promise<void> {
    setError("");
    if (proxyId === "") {
      setError(t("org.proxies.proxyPersonRequired"));
      return;
    }
    const startIso = toIso(startAt);
    if (startIso === null) {
      setError(t("org.proxies.startRequired"));
      return;
    }
    const endIso = toIso(endAt);
    if (endIso !== null && endIso <= startIso) {
      setError(t("org.proxies.endBeforeStart"));
      return;
    }
    const proxyPersonId = Number(proxyId);
    if (proxyPersonId === props.person.id) {
      setError(t("org.proxies.selfProxy"));
      return;
    }
    const body: ProxyUpsert = {
      proxyPersonId,
      startAt: startIso,
      endAt: endIso,
      reason: reason.trim() === "" ? null : reason.trim(),
    };
    // 前端预检（listOverlapping 同式——编辑排除自身）；命中即拒，不发请求
    if (proxyOverlaps(props.existingList, body, isEdit ? props.existing!.id : undefined)) {
      const hit = props.existingList.find(
        (other) =>
          (isEdit ? other.id !== props.existing!.id : true) && proxyOverlaps([other], body),
      );
      setError(
        t("org.proxies.overlapBlocked", {
          conflict:
            hit !== undefined
              ? `${hit.startAt} ~ ${hit.endAt ?? t("org.proxies.colEndOpen")}`
              : "—",
        }),
      );
      return;
    }
    try {
      if (isEdit) {
        await update.mutateAsync({ id: props.existing!.id, body });
        toast(t("org.proxies.saved"), "success");
      } else {
        await create.mutateAsync({ personId: props.person.id, body });
        toast(t("org.proxies.created"), "success");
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
      title={isEdit ? t("org.proxies.editTitle") : t("org.proxies.createTitle")}
      hint={`${props.person.name}（${props.person.username}）`}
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
        <span {...stylex.props(styles.label)}>{t("org.proxies.proxyPerson")}</span>
        <Select
          value={proxyId}
          onChange={setProxyId}
          options={proxyOptions}
          disabled={isEdit}
          placeholder={proxyOptions.length === 0 ? t("org.proxies.noPersons") : undefined}
          ariaLabel={t("org.proxies.proxyPerson")}
        />
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.proxies.startAt")}</span>
        <Input
          value={startAt}
          onChange={setStartAt}
          type="datetime-local"
          ariaLabel={t("org.proxies.startAt")}
        />
        <FieldHint tone="danger">{t("org.proxies.precheckNote")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.proxies.endAt")}</span>
        <Input
          value={endAt}
          onChange={setEndAt}
          type="datetime-local"
          ariaLabel={t("org.proxies.endAt")}
        />
        <FieldHint>{t("org.proxies.endAtHint")}</FieldHint>
      </div>
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.proxies.reason")}</span>
        <Textarea value={reason} onChange={setReason} rows={2} />
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
      <div {...stylex.props(styles.note)}>{t("org.proxies.pickPersonHint")}</div>
    </Dialog>
  );
}
