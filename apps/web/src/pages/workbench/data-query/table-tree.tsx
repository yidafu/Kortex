// 表族树（§2-6-1 表清单来源——/tables 清单读面；MAIN 根 + 从表 / 关联 / 自管分组挂载，
// 原仓 buildTableTree 形态承接。parentTable 精确挂载挂账：TableEntry 无 parent 列，
// 一期 role 分组最小形态，schema 端点 parentTable 数据回路后随 WB4 IT 校准）。
import type { components } from "@kortex/api-client";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { buildTableTree, type TableTreeModel } from "./data-queries";

type TableEntry = components["schemas"]["TableEntry"];

const styles = stylex.create({
  wrap: { display: "flex", flexDirection: "column", gap: 10 },
  groupTitle: { color: "var(--kx-fg-muted)", fontSize: 12, fontWeight: 600, margin: 0 },
  item: {
    backgroundColor: "transparent",
    borderColor: "transparent",
    borderStyle: "solid",
    borderRadius: 6,
    borderWidth: 1,
    color: "var(--kx-fg)",
    cursor: "pointer",
    fontSize: 12.5,
    padding: "4px 8px",
    textAlign: "left",
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
  },
  itemActive: {
    backgroundColor: "var(--kx-primary-soft)",
    color: "var(--kx-primary)",
    fontWeight: 600,
  },
  child: { paddingLeft: 16 },
});

function TableButton(props: {
  entry: TableEntry;
  active: boolean;
  onSelect: (tableName: string) => void;
  indent?: boolean;
}) {
  const { entry, active, onSelect, indent } = props;
  const { t } = useTranslation();
  return (
    <button
      type="button"
      {...stylex.props(styles.item, active && styles.itemActive, indent === true && styles.child)}
      onClick={() => onSelect(entry.tableName)}
      title={entry.tableName}
    >
      {entry.displayName ?? entry.tableName}
      {entry.platform === true ? ` · ${t("workbench.dataQuery.groupMain")}` : ""}
    </button>
  );
}

export function TableTree(props: {
  entries: readonly TableEntry[];
  selected: string | null;
  onSelect: (tableName: string) => void;
}) {
  const { entries, selected, onSelect } = props;
  const { t } = useTranslation();
  const model: TableTreeModel = buildTableTree(entries);
  return (
    <div {...stylex.props(styles.wrap)}>
      <h5 {...stylex.props(styles.groupTitle)}>{t("workbench.dataQuery.groupMain")}</h5>
      {model.mains.map((entry) => (
        <TableButton
          key={entry.tableName}
          entry={entry}
          active={entry.tableName === selected}
          onSelect={onSelect}
        />
      ))}
      {model.children.length > 0 ? (
        <>
          <h5 {...stylex.props(styles.groupTitle)}>{t("workbench.dataQuery.groupChild")}</h5>
          {model.children.map((entry) => (
            <TableButton
              key={entry.tableName}
              entry={entry}
              active={entry.tableName === selected}
              onSelect={onSelect}
              indent
            />
          ))}
        </>
      ) : null}
    </div>
  );
}
