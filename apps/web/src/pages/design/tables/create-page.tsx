import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { TABLES_TITLE } from "@kortex/i18n";
import { CreateTableForm } from "./create-table-form";

// 新建表独立页面（列表页「新建表」跳转目标——成表单为常驻主内容，不再走弹框；
// 成功后跳该表的建模画布继续列绑定）。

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
  crumbLink: {
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-primary)",
    cursor: "pointer",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12,
    padding: 0,
    textDecoration: "underline",
  },
  crumb: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
  },
  crumbCurrent: {
    color: "var(--kx-fg)",
    fontWeight: 500,
  },
  panel: {
    display: "flex",
    flexDirection: "column",
    flex: 1,
    minWidth: 0,
    padding: "16px 24px 8px",
  },
  p1: {
    display: "flex",
    flexDirection: "column",
    maxWidth: 1560,
    margin: "0 auto",
    width: "100%",
  },
});

export function TableCreatePage() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  return (
    <div {...stylex.props(styles.page)}>
      <div {...stylex.props(styles.crumbbar)}>
        <button
          type="button"
          {...stylex.props(styles.crumbLink)}
          onClick={() => void navigate({ to: "/design/tables" })}
        >
          {t(TABLES_TITLE)}
        </button>
        <span {...stylex.props(styles.crumb)}>/</span>
        <span {...stylex.props(styles.crumbCurrent)}>{t("tables.btnCreate")}</span>
      </div>
      <div {...stylex.props(styles.panel)}>
        <div {...stylex.props(styles.p1)}>
          <CreateTableForm
            onCreated={(tableName) => {
              void navigate({ to: "/design/tables/$tableKey", params: { tableKey: tableName } });
            }}
          />
        </div>
      </div>
    </div>
  );
}
