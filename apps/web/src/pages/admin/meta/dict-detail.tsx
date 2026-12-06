import { useParams } from "@tanstack/react-router";
import { Button, Input, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useDictTypeMutations, useDictTypes } from "./api";
import type { DictType } from "./api-types";
import { DictDetailScaffold } from "./dict-scaffold";
import { AdminCard, DescItem, adminStyles } from "../kit";
import { fmtDateTime } from "../../../lib/fmt";

// 字典类型详情·基本信息页签（/admin/dicts/$dictKey——模板 B 概览：改名 inline + 启停
// + 字段网格。字典项维护独立页签 .../items（dict-items.tsx）。
// 停用返回引用清单提示不阻断（F-M03-11-01）。

const styles = stylex.create({
  renameRow: { alignItems: "center", display: "flex", gap: 8 },
  renameInput: { maxWidth: 220 },
  desc: {
    color: "var(--kx-fg-muted)",
    fontSize: 12.5,
    marginBottom: 10,
    marginTop: 0,
  },
});

export function DictTypeDetailPage() {
  // 页签 = 兄弟叶子路由（$dictKey 与 $dictKey/items 不同 route id）——strict:false 读链上任一匹配
  const params = useParams({ strict: false }) as { dictKey?: string };
  const dictKey = params.dictKey ?? "";
  const { t } = useTranslation();
  const [renaming, setRenaming] = useState(false);
  const [renameText, setRenameText] = useState("");

  const typesQuery = useDictTypes();
  const current: DictType | null =
    (typesQuery.data ?? []).find((type) => type.dictKey === dictKey) ?? null;

  const { update: updateType, changeStatus: statusToggle } = useDictTypeMutations();

  /** 类型启停（停用响应含引用清单提示不阻断） */
  async function toggleTypeStatus(): Promise<void> {
    if (current === null) return;
    try {
      const result = await statusToggle.mutateAsync({
        dictKey: current.dictKey,
        body: {
          status: current.status === "ENABLED" ? "DISABLED" : "ENABLED",
          version: current.versionNo,
        },
      });
      if (result.dictType.status === "DISABLED" && result.references.length > 0) {
        toast(t("adminMeta.dicts.disableWithRefs", { count: result.references.length }), "info");
      } else {
        toast(
          result.dictType.status === "ENABLED"
            ? t("adminMeta.dicts.enabled")
            : t("adminMeta.dicts.disabled"),
          "success",
        );
      }
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

  async function renameType(): Promise<void> {
    if (current === null) return;
    try {
      await updateType.mutateAsync({
        dictKey: current.dictKey,
        body: { name: renameText.trim(), version: current.versionNo },
      });
      toast(t("adminMeta.dicts.renamed"), "success");
      setRenaming(false);
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

  return (
    <DictDetailScaffold
      dictKey={dictKey}
      activeKey="basic"
      actions={
        renaming ? (
          <span {...stylex.props(styles.renameRow)}>
            <Input
              value={renameText}
              onChange={setRenameText}
              size="sm"
              ariaLabel={t("adminMeta.common.newName")}
            />
            <Button size="sm" variant="primary" onClick={() => void renameType()}>
              {t("adminMeta.common.save")}
            </Button>
            <Button
              size="sm"
              variant="secondary"
              onClick={() => {
                setRenaming(false);
              }}
            >
              {t("adminMeta.common.cancel")}
            </Button>
          </span>
        ) : (
          <>
            <Button
              size="sm"
              variant="secondary"
              onClick={() => {
                setRenameText(current?.name ?? "");
                setRenaming(true);
              }}
            >
              {t("adminMeta.common.rename")}
            </Button>
            <Button size="sm" variant="secondary" onClick={() => void toggleTypeStatus()}>
              {t(
                current?.status === "ENABLED"
                  ? "adminMeta.common.disable"
                  : "adminMeta.common.enable",
              )}
            </Button>
          </>
        )
      }
    >
      {current !== null && (
        <AdminCard ariaLabel={t("admin.common.tabBasic")}>
          {current.description !== null && current.description !== undefined && (
            <p {...stylex.props(styles.desc)}>{current.description}</p>
          )}
          <div {...stylex.props(adminStyles.descGrid)}>
            <DescItem label="dict_key" mono>
              {current.dictKey}
            </DescItem>
            <DescItem label={t("adminMeta.dicts.structure")}>
              <Tag tone={current.structure === "TREE" ? "violet" : "primary"}>
                {t(
                  current.structure === "TREE"
                    ? "adminMeta.dicts.structureTree"
                    : "adminMeta.dicts.structureFlat",
                )}
              </Tag>
            </DescItem>
            <DescItem label={t("adminMeta.wotypes.statusLabel")}>
              <Tag tone={current.status === "ENABLED" ? "success" : "muted"} dot>
                {t(
                  current.status === "ENABLED"
                    ? "adminMeta.common.enabled"
                    : "adminMeta.common.disabled",
                )}
              </Tag>
            </DescItem>
            <DescItem label={t("admin.dicts.fieldVersion")}>{current.versionNo}</DescItem>
            <DescItem label={t("admin.dicts.fieldCreateTime")}>
              {fmtDateTime(current.createTime)}
            </DescItem>
            <DescItem label={t("admin.dicts.fieldUpdateTime")}>
              {fmtDateTime(current.updateTime)}
            </DescItem>
          </div>
          <div {...stylex.props(adminStyles.note)}>{t("adminMeta.dicts.keyImmutable")}</div>
        </AdminCard>
      )}
    </DictDetailScaffold>
  );
}
