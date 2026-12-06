import { useParams } from "@tanstack/react-router";
import { Empty, Link } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useWoTypeBoundForm, useWoTypeTree } from "./api";
import { WoTypeDetailScaffold } from "./wotype-scaffold";
import { AdminCard, DescItem, adminStyles } from "../kit";

// 工单类型详情·表单绑定页签（/admin/wo-types/$typeCode/form——R10 单值绑定只读呈现；
// 绑定/换绑唯一入口在表单侧（kx_form_def.wo_type_code），本页只读 + 深链表单设计器）。

export function WoTypeFormTab() {
  const params = useParams({ strict: false }) as { typeCode?: string };
  const typeCode = params.typeCode ?? "";
  const { t } = useTranslation();
  const treeQuery = useWoTypeTree();
  const current = (treeQuery.data ?? []).find((node) => node.typeCode === typeCode) ?? null;
  const boundForm = useWoTypeBoundForm(current?.typeCode ?? null);
  const bound = boundForm.data ?? null;

  return (
    <WoTypeDetailScaffold typeCode={typeCode} activeKey="form">
      <AdminCard ariaLabel={t("page.admin.woTypeForm")}>
        {bound !== null ? (
          <div {...stylex.props(adminStyles.descGrid)}>
            <DescItem label={t("adminMeta.wotypes.boundFormOf")} mono>
              <Link href={`/design/forms/${bound.formKey}`} mono style={{ fontSize: 12.5 }}>
                {bound.formKey}
              </Link>
              {bound.name !== "" ? `（${bound.name}）` : ""}
            </DescItem>
          </div>
        ) : (
          <Empty text={t("adminMeta.wotypes.unboundForm")} />
        )}
        <div {...stylex.props(adminStyles.note)}>
          {t("adminMeta.wotypes.boundFormTitle")} · {t("adminMeta.wotypes.boundFormNote")}
        </div>
      </AdminCard>
    </WoTypeDetailScaffold>
  );
}
