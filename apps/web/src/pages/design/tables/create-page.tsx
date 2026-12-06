import { PageHeader } from "@kortex/ui";
import { useNavigate } from "@tanstack/react-router";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { ensureDesignStrings } from "../strings";
import { CreateTableForm } from "./create-table-form";

// 新建表页（/design/tables/new——路由布局方案 §5.3 模板 C：统一页头 + 表单卡族 + sticky 操作条）：
// 创建的是结构草稿，成功后跳该表的结构页继续「生成方案 → 审核 → 执行」。

const styles = stylex.create({
  page: {
    display: "flex",
    flexDirection: "column",
    minWidth: 0,
    width: "100%",
  },
});

export function TableCreatePage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  return (
    <div {...stylex.props(styles.page)}>
      <PageHeader
        title={t("tables.btnCreate")}
        desc={t("design.tables.create.desc")}
        backLabel={t("tables.backToList")}
        onBack={() => {
          void navigate({ to: "/design/tables" });
        }}
      />
      <CreateTableForm
        onCreated={(tableName) => {
          void navigate({ to: "/design/tables/$tableKey", params: { tableKey: tableName } });
        }}
      />
    </div>
  );
}
