import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, Table, TBody, Td, Th, THead, Tr } from "@kortex/ui";
import { usePlanMutations, useTable } from "./api";
import { TableDetailScaffold } from "./$tableKey/detail-scaffold";

// 建模画布页（/design/tables/$tableKey = 表详情「结构」页签——统一详情页头 + 页签脚手架）。
// L1 纵向堆叠块：列定义 / 索引定义 / 表组拓扑；操作行 = 生成方案（成功跳方案与审核页签）。

const styles = stylex.create({
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
    width: "100%",
    gap: 12,
  },
  block: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    overflowX: "auto",
    padding: 12,
  },
  blockTitle: {
    borderBottomColor: "var(--kx-border)",
    borderBottomStyle: "solid",
    borderBottomWidth: 1,
    display: "flex",
    fontSize: 14,
    fontWeight: 600,
    gap: 7,
    marginBottom: 10,
    paddingBottom: 8,
  },
  muted: {
    color: "var(--kx-fg-muted)",
  },
  toolrow: {
    alignItems: "center",
    display: "flex",
    gap: 8,
  },
  note: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    marginTop: 8,
    padding: "6px 8px",
  },
});

export function TableModelingPage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { tableKey } = useParams({ from: "/design/tables/$tableKey" });
  const { data: def, isPending, isError } = useTable(tableKey);
  const { generate } = usePlanMutations();
  const [msg, setMsg] = useState<string | null>(null);

  return (
    <TableDetailScaffold tableKey={tableKey} active="structure">
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.block)}>
          <div {...stylex.props(styles.blockTitle)}>
            列定义 · {tableKey}（v{def?.currentStructureVersion ?? 0}）
          </div>
          {isPending ? (
            <span {...stylex.props(styles.muted)}>加载中…</span>
          ) : isError || def === null ? (
            <span {...stylex.props(styles.muted)}>{t("tables.modelNotFound")}</span>
          ) : (
            <Table ariaLabel="列定义">
              <THead>
                <Tr>
                  <Th>列名</Th>
                  <Th>类型</Th>
                  <Th>可空</Th>
                  <Th>注释</Th>
                </Tr>
              </THead>
              <TBody>
                {def.columns.map((col) => (
                  <Tr key={col.columnName}>
                    <Td mono>{col.columnName}</Td>
                    <Td mono>
                      {col.columnType}
                      {col.length !== undefined && col.length !== null ? `(${col.length})` : ""}
                      {col.columnType === "decimal"
                        ? `(${col.precision ?? ""},${col.scale ?? ""})`
                        : ""}
                    </Td>
                    <Td>{col.nullable ? "是" : "否"}</Td>
                    <Td style={{ color: "var(--kx-fg-muted)" }}>{col.comment ?? "—"}</Td>
                  </Tr>
                ))}
              </TBody>
            </Table>
          )}
          <div {...stylex.props(styles.note)}>{t("tables.hintWhitelist")}</div>
        </div>
        <div {...stylex.props(styles.block)}>
          <div {...stylex.props(styles.blockTitle)}>索引定义</div>
          {(def?.indexes ?? []).length === 0 ? (
            <span {...stylex.props(styles.muted)}>—</span>
          ) : (
            (def?.indexes ?? []).map((idx) => (
              <div key={idx.indexName} {...stylex.props(styles.muted)}>
                {idx.indexName} · {idx.unique ? "UNIQUE" : "BTREE"} · {idx.columns.join(", ")}
              </div>
            ))
          )}
        </div>
        <div {...stylex.props(styles.block)}>
          <div {...stylex.props(styles.blockTitle)}>表组拓扑</div>
          <div {...stylex.props(styles.muted)}>ORDER 根 = kx_work_order（平台资产，不可绑定）</div>
          <div {...stylex.props(styles.muted)}>本表角色 = {def?.role ?? "—"}</div>
          <div {...stylex.props(styles.note)}>
            类型相容矩阵（compatMatrix）唯一出处 =
            modeling.table——绑定编辑器与发布校验同源消费（绑定面随表单子域批次启用）。
          </div>
        </div>
        <div {...stylex.props(styles.toolrow)}>
          <Button
            variant="primary"
            size="sm"
            disabled={generate.isPending}
            onClick={() => {
              void generate
                .mutateAsync(tableKey)
                .then(() => {
                  void navigate({
                    to: "/design/tables/$tableKey/plans",
                    params: { tableKey },
                  });
                })
                .catch((e: unknown) => {
                  setMsg(e instanceof Error ? e.message : String(e));
                });
            }}
          >
            {t("tables.btnGenerate")}
          </Button>
          {msg !== null && <span {...stylex.props(styles.note)}>{msg}</span>}
        </div>
      </div>
    </TableDetailScaffold>
  );
}
