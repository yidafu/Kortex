import { useParams } from "@tanstack/react-router";
import { Button, Input, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useWoTypeMutations, useWoTypeTree } from "./api";
import type { WoType } from "./api-types";
import { WoTypeDetailScaffold } from "./wotype-scaffold";
import { AdminCard, DescItem, adminStyles } from "../kit";

// 工单类型详情·基本信息页签（/admin/wo-types/$typeCode——模板 B 概览）：
// 改名/排序 CAS 保存 + 启停 + 八字段网格。归属表单只读迁 .../form 页签（wotype-form-tab.tsx）。

export function WoTypeDetailPage() {
  const params = useParams({ strict: false }) as { typeCode?: string };
  const typeCode = params.typeCode ?? "";
  const { t } = useTranslation();
  const treeQuery = useWoTypeTree();
  const current: WoType | null =
    (treeQuery.data ?? []).find((node) => node.typeCode === typeCode) ?? null;
  const { changeStatus } = useWoTypeMutations();

  async function toggleStatus(type: WoType): Promise<void> {
    const nextStatus = type.status === "ENABLED" ? "DISABLED" : "ENABLED";
    try {
      await changeStatus.mutateAsync({
        typeCode: type.typeCode,
        body: { status: nextStatus, version: type.versionNo },
      });
      toast(
        nextStatus === "ENABLED"
          ? t("adminMeta.wotypes.typeEnabled")
          : t("adminMeta.wotypes.typeDisabled"),
        "success",
      );
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

  return (
    <WoTypeDetailScaffold
      typeCode={typeCode}
      activeKey="basic"
      actions={
        <Button
          size="sm"
          variant="secondary"
          disabled={current === null || changeStatus.isPending}
          onClick={() => current !== null && void toggleStatus(current)}
        >
          {t(
            current?.status === "ENABLED" ? "adminMeta.common.disable" : "adminMeta.common.enable",
          )}
        </Button>
      }
    >
      {current !== null && <DetailPanel key={current.typeCode} type={current} />}
    </WoTypeDetailScaffold>
  );
}

/** 类型基本信息面板：改名/排序（乐观锁 CAS）+ 八字段网格（key={typeCode} 重挂换态） */
function DetailPanel(props: { type: WoType }) {
  const { t } = useTranslation();
  const { type } = props;
  const [name, setName] = useState(type.name);
  const [sortNo, setSortNo] = useState(String(type.sortNo));
  const update = useWoTypeMutations().update;

  async function save(): Promise<void> {
    try {
      await update.mutateAsync({
        typeCode: type.typeCode,
        body: { name: name.trim(), sortNo: Number(sortNo) || 0, version: type.versionNo },
      });
      toast(t("adminMeta.wotypes.typeSaved"), "success");
    } catch (e) {
      toast(errText(e), "danger");
    }
  }

  return (
    <AdminCard ariaLabel={t("admin.common.tabBasic")}>
      <div {...stylex.props(adminStyles.descGrid)}>
        <DescItem label={t("adminMeta.wotypes.codeLabel")} mono>
          {type.typeCode}
        </DescItem>
        <DescItem label={t("adminMeta.wotypes.level")}>
          {t(`adminMeta.wotypes.level${type.level as 1 | 2 | 3}`)}
        </DescItem>
        <div>
          <div {...stylex.props(adminStyles.descLabel)}>
            {t("adminMeta.wotypes.nameUniqueSibling")}
          </div>
          <div style={{ marginTop: 2 }}>
            <Input value={name} onChange={setName} />
          </div>
        </div>
        <DescItem label={t("adminMeta.wotypes.parent")} mono>
          {type.parentCode === "" ? t("adminMeta.wotypes.root") : type.parentCode}
        </DescItem>
        <DescItem label={t("adminMeta.wotypes.prefixLabel")} mono>
          {type.prefix !== null && type.prefix !== undefined ? type.prefix : "—"}
        </DescItem>
        <div>
          <div {...stylex.props(adminStyles.descLabel)}>{t("adminMeta.common.siblingSort")}</div>
          <div style={{ marginTop: 2 }}>
            <Input value={sortNo} onChange={setSortNo} type="number" />
          </div>
        </div>
        <DescItem label={t("adminMeta.wotypes.sourceLabel")}>
          {t(
            (type.source ?? "CUSTOM") === "BUILTIN"
              ? "adminMeta.wotypes.sourceBuiltin"
              : "adminMeta.wotypes.sourceCustom",
          )}
        </DescItem>
        <DescItem label={t("adminMeta.wotypes.statusLabel")}>
          <Tag tone={type.status === "ENABLED" ? "success" : "muted"} dot>
            {t(
              type.status === "ENABLED" ? "adminMeta.common.enabled" : "adminMeta.common.disabled",
            )}
          </Tag>
        </DescItem>
        <DescItem label={t("admin.woTypes.fieldVersion")}>{type.versionNo}</DescItem>
      </div>
      <div {...stylex.props(adminStyles.note)}>{t("adminMeta.wotypes.codePrefixImmutable")}</div>
      <div style={{ display: "flex", justifyContent: "flex-end", marginTop: 12 }}>
        <Button size="sm" variant="primary" disabled={update.isPending} onClick={() => void save()}>
          {t("adminMeta.common.save")}
        </Button>
      </div>
    </AdminCard>
  );
}
