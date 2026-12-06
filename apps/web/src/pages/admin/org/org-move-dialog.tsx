import { Button, Dialog, FieldHint, Select, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { errText, useOrgLayer, useOrgMutations } from "./api";
import type { OrgUnit } from "./api-types";

// 组织子树移动弹框：目标守卫前端预检（target=self → 42210「不可移动到自身」；
// target.path.startsWith(self.path) → 42210「不可移动到自身子孙节点下」——与后端
// OrgService move 五步守卫同式）；候选 = 懒加载树已加载层（缓存只读合并，不触发取数）。

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
});

/** 懒加载树已加载层合并（queryKey 前缀 ["workforce","org-tree"]——按 id 去重） */
function collectLoadedNodes(qc: ReturnType<typeof useQueryClient>): OrgUnit[] {
  const byId = new Map<number, OrgUnit>();
  for (const query of qc.getQueryCache().findAll({ queryKey: ["workforce", "org-tree"] })) {
    const layer = query.state.data;
    if (!Array.isArray(layer)) continue;
    for (const unit of layer as OrgUnit[]) {
      if (!byId.has(unit.id)) byId.set(unit.id, unit);
    }
  }
  return [...byId.values()];
}

export function OrgMoveDialog(props: { unit: OrgUnit; onClose: () => void }) {
  const { t } = useTranslation();
  const qc = useQueryClient();
  const move = useOrgMutations().move;
  // 弹框条件挂载：候选快照取打开时现态（懒加载树缓存合并）
  const [targetId, setTargetId] = useState<string>("");
  const [error, setError] = useState("");

  // 深链详情页树缓存为空——根层兜底取数（经树进入时命中缓存零请求）
  const rootLayer = useOrgLayer(null);
  const byId = new Map<number, OrgUnit>();
  for (const unit of [...collectLoadedNodes(qc), ...(rootLayer.data ?? [])]) {
    byId.set(unit.id, unit);
  }
  const loaded = [...byId.values()];
  const options = loaded
    .filter((candidate) => candidate.id !== props.unit.id)
    .filter((candidate) => !candidate.path.startsWith(props.unit.path))
    .filter((candidate) => candidate.status === "ENABLED" || candidate.id === props.unit.parentId)
    .sort((a, b) => a.path.localeCompare(b.path))
    .map((candidate) => ({
      value: String(candidate.id),
      label: `${candidate.name}（${candidate.orgKey}）`,
    }));

  async function submit(): Promise<void> {
    setError("");
    const target = targetId === "" ? null : loaded.find((unit) => String(unit.id) === targetId);
    if (target !== null && target !== undefined && target.id === props.unit.id) {
      setError(t("org.moveDialog.selfBlocked"));
      return;
    }
    if (target !== null && target !== undefined && target.path.startsWith(props.unit.path)) {
      setError(t("org.moveDialog.descendantBlocked"));
      return;
    }
    const currentParentId = props.unit.parentId ?? null;
    const nextParentId = target?.id ?? null;
    if (currentParentId === nextParentId) {
      setError(t("org.moveDialog.unchanged"));
      return;
    }
    try {
      await move.mutateAsync({
        id: props.unit.id,
        body: { version: props.unit.versionNo, targetParentId: nextParentId },
      });
      toast(t("org.moveDialog.moved"), "success");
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
      title={t("org.moveDialog.title", { name: props.unit.name })}
      hint={props.unit.orgKey}
      width={480}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("org.common.cancel")}
          </Button>
          <Button variant="primary" disabled={move.isPending} onClick={() => void submit()}>
            {t("org.home.move")}
          </Button>
        </div>
      }
    >
      <div {...stylex.props(styles.field)}>
        <span {...stylex.props(styles.label)}>{t("org.moveDialog.target")}</span>
        <Select
          value={targetId}
          onChange={setTargetId}
          options={options}
          placeholder={t("org.moveDialog.moveToRoot")}
          ariaLabel={t("org.moveDialog.target")}
        />
        <FieldHint>{t("org.moveDialog.hint")}</FieldHint>
        <FieldHint>{t("org.moveDialog.candidatesNote")}</FieldHint>
      </div>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
