import { Button, Input, Panel, Segmented, Split, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useMemo, useState } from "react";
import type { ReactNode } from "react";
import { errText, useWoTypeBoundForm, useWoTypeMutations, useWoTypeTree } from "./api";
import type { WoType } from "./api-types";
import { WoTypeCreateDialog } from "./wotype-create-dialog";

// 工单类型管理页签（原仓设计稿 26 形态迁移）：Split 主从——左三级树（编码即路径，
// 行内启停 + source 筛选）+ 右详情面板（改名/排序 CAS + 归属表单只读——绑定唯一入口
// 在表单侧，本页不提供绑定编辑）。停用语义 = 节点及子树不可新发起（历史按码解析）。

type SourceFilter = "" | "BUILTIN" | "CUSTOM";

const styles = stylex.create({
  pane: { display: "flex", flexDirection: "column", flex: 1, minHeight: 0 },
  filter: { marginBottom: 10 },
  tree: { display: "flex", flexDirection: "column", gap: 2 },
  node: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    borderRadius: 6,
    boxSizing: "border-box",
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 8,
    justifyContent: "space-between",
    minHeight: 30,
    padding: "3px 8px",
    width: "100%",
    textAlign: "left",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  nodeActive: { backgroundColor: "var(--kx-primary-soft)" },
  nodeLabel: { alignItems: "baseline", display: "flex", gap: 8, minWidth: 0 },
  nodeName: { fontWeight: 500, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "pre" },
  nodeCode: {
    color: "var(--kx-fg-muted)",
    fontFamily: "var(--kx-font-mono)",
    fontSize: 11.5,
    whiteSpace: "pre",
  },
  nodeDisabled: { opacity: 0.55 },
  nodeOps: { alignItems: "center", display: "flex", flexShrink: 0, gap: 4 },
  disabledHint: { color: "var(--kx-fg-muted)", fontSize: 11.5 },
  note: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    lineHeight: 1.5,
    marginTop: 10,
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
    lineHeight: 1.6,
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

/** 来源筛选（D34 内置资产可视化）：命中面 = source 匹配节点 ∪ 其祖先链（AABBCC 定长码两级回退，
 *  父码缺位会使树断链——原仓 filterBySource 同构迁移） */
function filterBySource(all: WoType[], source: SourceFilter): WoType[] {
  if (source === "") return all;
  const visible = new Set<string>();
  for (const node of all) {
    if ((node.source ?? "CUSTOM") !== source) continue;
    let cursor = node.typeCode;
    while (cursor.length === 6 && !visible.has(cursor)) {
      visible.add(cursor);
      const parent = cursor.endsWith("00")
        ? cursor.slice(0, 2) + "0000"
        : cursor.slice(0, 4) + "00";
      if (parent === cursor) break;
      cursor = parent;
    }
  }
  return all.filter((node) => visible.has(node.typeCode));
}

export function WoTypesPane() {
  const { t } = useTranslation();
  const [selectedCode, setSelectedCode] = useState<string | null>(null);
  const [createOpen, setCreateOpen] = useState(false);
  const [sourceFilter, setSourceFilter] = useState<SourceFilter>("");

  const treeQuery = useWoTypeTree();
  const nodes = useMemo(
    () => filterBySource(treeQuery.data ?? [], sourceFilter),
    [treeQuery.data, sourceFilter],
  );
  const current: WoType | null =
    nodes.find((node) => node.typeCode === selectedCode) ?? nodes[0] ?? null;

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
    <div {...stylex.props(styles.pane)}>
      <Split
        asideWidth={340}
        asideSide="left"
        aside={<TreeAside />}
        main={
          current !== null ? (
            <DetailPanel
              key={current.typeCode}
              type={current}
              onToggle={() => void toggleStatus(current)}
              togglePending={changeStatus.isPending}
            />
          ) : (
            <Panel>
              <span {...stylex.props(styles.empty)}>{t("adminMeta.wotypes.emptyDetail")}</span>
            </Panel>
          )
        }
      />
      {createOpen && <WoTypeCreateDialog onClose={() => setCreateOpen(false)} />}
    </div>
  );

  /** 左栏：source 筛选 + 三级树（行内启停）+ 编码规则说明 */
  function TreeAside(): ReactNode {
    return (
      <Panel
        title={t("adminMeta.wotypes.treeTitle")}
        hint={t("adminMeta.wotypes.codeImmutable")}
        actions={
          <Button size="sm" variant="primary" onClick={() => setCreateOpen(true)}>
            {t("adminMeta.wotypes.addType")}
          </Button>
        }
      >
        <div {...stylex.props(styles.filter)}>
          <Segmented
            value={sourceFilter}
            onChange={(next) => setSourceFilter(next as SourceFilter)}
            size="sm"
            ariaLabel={t("adminMeta.wotypes.sourceFilter")}
            options={[
              { value: "", label: t("adminMeta.wotypes.sourceAll") },
              { value: "BUILTIN", label: t("adminMeta.wotypes.sourceBuiltin") },
              { value: "CUSTOM", label: t("adminMeta.wotypes.sourceCustom") },
            ]}
          />
        </div>
        {treeQuery.isLoading ? (
          <span {...stylex.props(styles.empty)}>{t("adminMeta.common.loading")}</span>
        ) : (
          <div {...stylex.props(styles.tree)}>
            {renderTree(nodes, 0, "", renderNode)}
            {nodes.length === 0 && (
              <span {...stylex.props(styles.empty)}>{t("adminMeta.wotypes.emptyTree")}</span>
            )}
          </div>
        )}
        <div {...stylex.props(styles.note)}>{t("adminMeta.wotypes.codeRuleNote")}</div>
      </Panel>
    );
  }

  function renderNode(node: WoType, depth: number): ReactNode {
    const disabled = node.status === "DISABLED";
    return (
      <button
        key={node.typeCode}
        type="button"
        {...stylex.props(styles.node, current?.typeCode === node.typeCode && styles.nodeActive)}
        style={{ paddingLeft: 8 + depth * 20 }}
        onClick={() => setSelectedCode(node.typeCode)}
      >
        <span {...stylex.props(styles.nodeLabel, disabled && styles.nodeDisabled)}>
          <span {...stylex.props(styles.nodeName)}>{node.name}</span>
          {(node.source ?? "CUSTOM") === "BUILTIN" && (
            <Tag tone="violet">{t("adminMeta.wotypes.sourceBuiltin")}</Tag>
          )}
          <span {...stylex.props(styles.nodeCode)}>
            {node.typeCode}
            {node.prefix !== null && node.prefix !== undefined ? ` · ${node.prefix}` : ""}
          </span>
        </span>
        <span {...stylex.props(styles.nodeOps)} onClick={(e) => e.stopPropagation()}>
          {disabled && (
            <span {...stylex.props(styles.disabledHint)}>
              {t("adminMeta.wotypes.disabledHint")}
            </span>
          )}
          <Button
            size="sm"
            variant="ghost"
            disabled={changeStatus.isPending}
            onClick={() => void toggleStatus(node)}
          >
            {t(disabled ? "adminMeta.common.enable" : "adminMeta.common.disable")}
          </Button>
          <Tag tone={disabled ? "muted" : "success"} dot>
            {t(disabled ? "adminMeta.common.disabled" : "adminMeta.common.enabled")}
          </Tag>
        </span>
      </button>
    );
  }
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

/** TREE 递归组装（parentCode 前端组树 + 同级 sortNo→code 排序） */
function renderTree(
  nodes: WoType[],
  depth: number,
  parentCode: string,
  render: (node: WoType, depth: number) => ReactNode,
): ReactNode[] {
  const children = nodes
    .filter((node) => node.parentCode === parentCode)
    .sort((a, b) => a.sortNo - b.sortNo || a.typeCode.localeCompare(b.typeCode));
  const out: ReactNode[] = [];
  for (const child of children) {
    out.push(render(child, depth));
    out.push(...renderTree(nodes, depth + 1, child.typeCode, render));
  }
  return out;
}
