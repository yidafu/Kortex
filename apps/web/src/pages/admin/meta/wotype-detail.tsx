import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Empty, Input, Panel, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useState } from "react";
import { errText, useWoTypeBoundForm, useWoTypeMutations, useWoTypeTree } from "./api";
import type { WoType } from "./api-types";

// 工单类型详情页（/admin/wo-types/$typeCode——原 WoTypesPane 右侧 DetailPanel 整段迁移）：
// 改名/排序 CAS 保存 + 启停 + 八字段网格 + 归属表单只读（绑定唯一入口在表单侧）。
// key={typeCode} 重挂换态（换类型进详情 = 换节点）；树导航回列表页。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
  },
  crumbbar: {
    alignItems: "center",
    display: "flex",
    gap: 10,
    padding: "8px 24px 0",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbLink: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    fontSize: 12,
    padding: 0,
    ":hover": { color: "var(--kx-primary)" },
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minHeight: 0,
    padding: "16px 24px 8px",
  },
  p1: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 980,
    margin: "0 auto",
    width: "100%",
  },
  detailGrid: {
    display: "grid",
    gap: "10px 16px",
    gridTemplateColumns: "minmax(0, 1fr) minmax(0, 1fr)",
  },
  cellLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
  cellValue: {
    fontSize: 13,
    marginTop: 2,
    fontFamily: "var(--kx-font-mono)",
  },
  boundForm: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    fontSize: 12.5,
    lineHeight: 1.55,
    marginTop: 14,
    padding: "8px 10px",
  },
  boundTitle: { color: "var(--kx-fg-muted)", fontSize: 12 },
  link: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12.5,
    padding: 0,
    textDecoration: "underline",
  },
  empty: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
});

export function WoTypeDetailPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { typeCode } = useParams({ from: "/admin/wo-types/$typeCode" });

  const treeQuery = useWoTypeTree();
  const nodes = treeQuery.data ?? [];
  const current: WoType | null = nodes.find((node) => node.typeCode === typeCode) ?? null;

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
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <span {...stylex.props(styles.crumb)}>管理 / </span>
        <button
          type="button"
          {...stylex.props(styles.crumbLink)}
          onClick={() => void navigate({ to: "/admin/wo-types" })}
        >
          {t("nav.admin.woTypes")}
        </button>
        <span {...stylex.props(styles.crumb)}> / </span>
        <span {...stylex.props(styles.crumbCurrent)}>{current?.name ?? typeCode}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.p1)}>
          {treeQuery.isLoading ? (
            <Panel>
              <span {...stylex.props(styles.empty)}>{t("adminMeta.common.loading")}</span>
            </Panel>
          ) : current === null ? (
            <Panel>
              <Empty
                text={t("adminMeta.wotypes.notFound")}
                action={
                  <Button
                    size="sm"
                    variant="secondary"
                    onClick={() => void navigate({ to: "/admin/wo-types" })}
                  >
                    {t("nav.admin.woTypes")}
                  </Button>
                }
              />
            </Panel>
          ) : (
            <DetailPanel
              key={current.typeCode}
              type={current}
              onToggle={() => void toggleStatus(current)}
              togglePending={changeStatus.isPending}
            />
          )}
        </div>
      </div>
    </div>
  );
}

/** 类型节点详情面板：改名/排序（乐观锁 CAS）+ 归属表单只读（key={typeCode} 重挂换态） */
function DetailPanel(props: { type: WoType; onToggle: () => void; togglePending: boolean }) {
  const { t } = useTranslation();
  const { type } = props;
  const [name, setName] = useState(type.name);
  const [sortNo, setSortNo] = useState(String(type.sortNo));

  const boundForm = useWoTypeBoundForm(type.typeCode);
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

  const bound = boundForm.data ?? null;

  return (
    <Panel
      title={type.name}
      hint={`${type.typeCode} · v${type.versionNo}`}
      actions={
        <>
          <Button
            size="sm"
            variant="secondary"
            disabled={props.togglePending}
            onClick={props.onToggle}
          >
            {t(type.status === "ENABLED" ? "adminMeta.common.disable" : "adminMeta.common.enable")}
          </Button>
          <Button
            size="sm"
            variant="primary"
            disabled={update.isPending}
            onClick={() => void save()}
          >
            {t("adminMeta.common.save")}
          </Button>
        </>
      }
    >
      <div {...stylex.props(styles.detailGrid)}>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.wotypes.codeLabel")}</div>
          <div {...stylex.props(styles.cellValue)}>{type.typeCode}</div>
        </div>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.wotypes.level")}</div>
          <div {...stylex.props(styles.cellValue)}>
            {t(`adminMeta.wotypes.level${type.level as 1 | 2 | 3}`)}
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.wotypes.nameUniqueSibling")}</div>
          <div style={{ marginTop: 2 }}>
            <Input value={name} onChange={setName} />
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.wotypes.parent")}</div>
          <div {...stylex.props(styles.cellValue)}>
            {type.parentCode === "" ? t("adminMeta.wotypes.root") : type.parentCode}
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.wotypes.prefixLabel")}</div>
          <div {...stylex.props(styles.cellValue)}>
            {type.prefix !== null && type.prefix !== undefined ? type.prefix : "—"}
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.common.siblingSort")}</div>
          <div style={{ marginTop: 2 }}>
            <Input value={sortNo} onChange={setSortNo} type="number" />
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.wotypes.sourceLabel")}</div>
          <div {...stylex.props(styles.cellValue)}>
            {t(
              (type.source ?? "CUSTOM") === "BUILTIN"
                ? "adminMeta.wotypes.sourceBuiltin"
                : "adminMeta.wotypes.sourceCustom",
            )}
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.cellLabel)}>{t("adminMeta.wotypes.statusLabel")}</div>
          <div style={{ marginTop: 2 }}>
            <Tag tone={type.status === "ENABLED" ? "success" : "muted"} dot>
              {t(
                type.status === "ENABLED"
                  ? "adminMeta.common.enabled"
                  : "adminMeta.common.disabled",
              )}
            </Tag>
          </div>
        </div>
      </div>
      <div {...stylex.props(styles.boundForm)}>
        <div {...stylex.props(styles.boundTitle)}>{t("adminMeta.wotypes.boundFormTitle")}</div>
        {bound !== null ? (
          <>
            {t("adminMeta.wotypes.boundFormOf")}{" "}
            <a {...stylex.props(styles.link)} href={`/design/forms/${bound.formKey}`}>
              {bound.formKey}
            </a>
            {bound.name !== "" ? `（${bound.name}）` : ""}
          </>
        ) : (
          <span {...stylex.props(styles.boundTitle)}>{t("adminMeta.wotypes.unboundForm")}</span>
        )}
        <div {...stylex.props(styles.boundTitle)} style={{ marginTop: 4 }}>
          {t("adminMeta.wotypes.boundFormNote")}
        </div>
      </div>
    </Panel>
  );
}
