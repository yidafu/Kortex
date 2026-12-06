import { useNavigate } from "@tanstack/react-router";
import { Button, FieldHint, Input, PageHeader, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useWoTypeMutations, useWoTypeTree } from "./api";
import { levelOf, parentOf, prefixFormError } from "./wo-type-codes";
import { AdminCard, adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 新建工单类型页（/admin/wo-types/new——模板 C：原新建弹框升页，S=720）。
// 编码即路径：父类型由编码 AABBCC 推导（一级无父、二级 AA0000、三级 AABB00）；
// 二/三级前缀必填（固定 4 位、全局唯一、创建后不可改）。前端预校验同构后端
// （码形态 42234 / 前缀 42235·42236 先拦提示）；父节点存在性交后端。
// 创建成功 → 跳详情页（基本信息页签）。

const styles = stylex.create({
  card: { maxWidth: 720 },
  field: { display: "flex", flexDirection: "column", gap: 4, marginBottom: 12 },
  label: { fontSize: 13, fontWeight: 500 },
  error: { color: "var(--kx-danger)", fontSize: 12, marginTop: 8 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end", marginTop: 16 },
  preview: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    marginBottom: 12,
    padding: "6px 10px",
  },
});

export function WoTypeCreatePage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const create = useWoTypeMutations().create;
  const treeQuery = useWoTypeTree();
  const [typeCode, setTypeCode] = useState("");
  const [name, setName] = useState("");
  const [prefix, setPrefix] = useState("");
  const [sortNo, setSortNo] = useState("0");
  const [error, setError] = useState("");

  const code = typeCode.trim();
  const level = levelOf(code);
  const parentCode = level > 1 ? parentOf(code) : null;
  const parent =
    parentCode !== null
      ? ((treeQuery.data ?? []).find((n) => n.typeCode === parentCode) ?? null)
      : null;

  async function submit(): Promise<void> {
    setError("");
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
      toast(t("admin.woTypes.created"), "success");
      await navigate({ to: "/admin/wo-types/$typeCode", params: { typeCode: code } });
    } catch (e) {
      setError(errText(e));
    }
  }

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("page.admin.woTypeNew")}
        backLabel={t("admin.woTypes.backToList")}
        onBack={() => void navigate({ to: "/admin/wo-types" })}
      />
      <div {...stylex.props(adminStyles.content)}>
        <div {...stylex.props(styles.card)}>
          <AdminCard ariaLabel={t("page.admin.woTypeNew")}>
            <div {...stylex.props(styles.field)}>
              <span {...stylex.props(styles.label)}>{t("adminMeta.wotypes.typeCode")}</span>
              <Input value={typeCode} onChange={setTypeCode} placeholder="010200" mono />
              <FieldHint>{t("adminMeta.wotypes.typeCodeHint")}</FieldHint>
            </div>
            {level > 0 && (
              <div {...stylex.props(styles.preview)}>
                {t("adminMeta.wotypes.levelPreview", { level: String(level) })}
                {level > 1
                  ? ` · ${t("admin.woTypes.parentDerived")} ${parentOf(code)}${
                      parent !== null ? `（${parent.name}）` : ""
                    }`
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
                {level === 1
                  ? t("adminMeta.wotypes.level1None")
                  : t("adminMeta.wotypes.prefixRule")}
              </FieldHint>
            </div>
            <div {...stylex.props(styles.field)}>
              <span {...stylex.props(styles.label)}>{t("adminMeta.common.siblingSort")}</span>
              <Input value={sortNo} onChange={setSortNo} type="number" />
            </div>
            <div {...stylex.props(adminStyles.note)}>{t("adminMeta.wotypes.codeRuleNote")}</div>
            {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
            <div {...stylex.props(styles.footer)}>
              <Button variant="secondary" onClick={() => void navigate({ to: "/admin/wo-types" })}>
                {t("adminMeta.common.cancel")}
              </Button>
              <Button variant="primary" disabled={create.isPending} onClick={() => void submit()}>
                {t("adminMeta.common.create")}
              </Button>
            </div>
          </AdminCard>
        </div>
      </div>
    </div>
  );
}
