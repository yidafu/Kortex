import { useNavigate, useParams } from "@tanstack/react-router";
import { Button, DataTable, Empty, LinkButton, PageHeader, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";
import { useFormWidgetDetail } from "./api";
import type { WidgetReference } from "./api-types";
import { AdminCard, DescItem, adminStyles } from "../kit";
import { ensureAdminStrings } from "../strings";

// 组件详情页（/admin/widgets/$widgetKey——GET /form-widgets/{widgetKey}：详情端点独有
// config_schema 与 references 面。含引用清单 → 引用表单卡（独立路由页签随路由批接线）；BUILTIN 只读态
// （编辑入口在清单页弹框且 BUILTIN 禁用，本页零编辑钮）。

const styles = stylex.create({
  schema: {
    backgroundColor: "var(--kx-surface-2)",
    borderRadius: 6,
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
    marginTop: 10,
    maxHeight: 260,
    overflow: "auto",
    padding: "8px 10px",
    whiteSpace: "pre-wrap",
  },
});

function sourceTone(source: "BUILTIN" | "CUSTOM" | "PLUGIN"): "violet" | "primary" | "warning" {
  if (source === "BUILTIN") return "violet";
  if (source === "PLUGIN") return "warning";
  return "primary";
}

export function WidgetDetailPage() {
  ensureAdminStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const { widgetKey } = useParams({ strict: false }) as { widgetKey: string };
  const detailQuery = useFormWidgetDetail(widgetKey);
  const detail = detailQuery.data ?? null;

  const hasReferences = (detail?.references ?? []).length > 0;

  const backLabel = t("admin.widgets.backToList");
  const onBack = () => void navigate({ to: "/admin/widgets" });

  if (detailQuery.isPending) {
    return (
      <div {...stylex.props(adminStyles.page)}>
        <PageHeader
          title={t("page.admin.widgetDetail")}
          badge={widgetKey}
          backLabel={backLabel}
          onBack={onBack}
        />
        <span {...stylex.props(adminStyles.muted)}>{t("widgets.loading")}</span>
      </div>
    );
  }
  if (detail === null) {
    return (
      <div {...stylex.props(adminStyles.page)}>
        <PageHeader
          title={t("page.admin.widgetDetail")}
          badge={widgetKey}
          backLabel={backLabel}
          onBack={onBack}
        />
        <Empty
          text={t("admin.common.notFound")}
          action={
            <Button size="sm" variant="secondary" onClick={onBack}>
              {backLabel}
            </Button>
          }
        />
      </div>
    );
  }

  const infoCard = (
    <AdminCard ariaLabel={t("admin.common.tabBasic")}>
      <div {...stylex.props(adminStyles.descGrid)}>
        <DescItem label={t("widgets.colWidgetKey")} mono>
          {detail.widgetKey}
        </DescItem>
        <DescItem label={t("widgets.colName")}>{detail.name}</DescItem>
        <DescItem label={t("widgets.colSource")}>
          <Tag tone={sourceTone(detail.source)}>
            {detail.source === "BUILTIN"
              ? t("widgets.sourceBuiltin")
              : detail.source === "PLUGIN"
                ? t("widgets.sourcePlugin")
                : t("widgets.sourceCustom")}
          </Tag>
        </DescItem>
        <DescItem label={t("widgets.colStatus")}>
          <Tag dot tone={detail.status === "ENABLED" ? "success" : "muted"}>
            {t(detail.status === "ENABLED" ? "widgets.statusEnabled" : "widgets.statusDisabled")}
          </Tag>
        </DescItem>
        <DescItem label={t("widgets.colCategory")}>{detail.category ?? "—"}</DescItem>
        <DescItem label={t("widgets.colDataTypes")} mono>
          {detail.dataTypes.join(" · ")}
        </DescItem>
        <DescItem label={t("widgets.colDefaultFor")} mono>
          {(detail.defaultFor ?? []).length > 0 ? (detail.defaultFor ?? []).join(" · ") : "—"}
        </DescItem>
        <DescItem label={t("admin.widgets.fieldDictStructure")}>
          {detail.dictStructure !== null && detail.dictStructure !== undefined
            ? detail.dictStructure === "TREE"
              ? t("adminMeta.dicts.structureTree")
              : t("adminMeta.dicts.structureFlat")
            : "—"}
        </DescItem>
        <DescItem label={t("admin.widgets.fieldRenderer")}>{detail.renderer ?? "—"}</DescItem>
        <DescItem label={t("admin.widgets.fieldSortNo")}>{detail.sortNo ?? "—"}</DescItem>
        <DescItem label={t("admin.widgets.fieldPlugin")} mono>
          {detail.pluginId ?? "—"}
        </DescItem>
        <DescItem label={t("admin.widgets.fieldVersion")}>{detail.versionNo}</DescItem>
      </div>
      {detail.source === "BUILTIN" && (
        <div {...stylex.props(adminStyles.note)}>{t("widgets.editDisabledHint")}</div>
      )}
      {detail.description !== null && detail.description !== undefined && (
        <div
          {...stylex.props(adminStyles.note)}
        >{`${t("admin.widgets.fieldDescription")}：${detail.description}`}</div>
      )}
      <div {...stylex.props(adminStyles.note)}>{t("widgets.note")}</div>
    </AdminCard>
  );

  const referencesCard = (
    <AdminCard ariaLabel={t("admin.widgets.tabReferences")}>
      <DataTable<WidgetReference>
        ariaLabel={t("admin.widgets.tabReferences")}
        loading={false}
        rows={detail.references}
        rowKey={(ref) => `${ref.formKey}-${ref.fieldKey}`}
        empty={t("admin.widgets.refsEmpty")}
        columns={[
          {
            key: "formKey",
            label: t("widgets.refColForm"),
            render: (ref) => (
              <LinkButton
                mono
                underline
                title={`/design/forms/${ref.formKey}`}
                onClick={() =>
                  void navigate({
                    to: "/design/forms/$formKey",
                    params: { formKey: ref.formKey },
                  })
                }
              >
                {ref.formName ?? ref.formKey}
              </LinkButton>
            ),
          },
          { key: "fieldKey", label: t("widgets.refColField"), mono: true },
          { key: "state", label: t("widgets.refColState") },
        ]}
      />
      <div {...stylex.props(adminStyles.note)}>
        {t("admin.widgets.refsCount", { count: detail.referenceCount })}
      </div>
    </AdminCard>
  );

  return (
    <div {...stylex.props(adminStyles.page)}>
      <PageHeader
        title={t("page.admin.widgetDetail")}
        badge={detail.widgetKey}
        status={{
          label: t(
            detail.status === "ENABLED" ? "widgets.statusEnabled" : "widgets.statusDisabled",
          ),
          tone: detail.status === "ENABLED" ? "success" : "muted",
          dot: true,
        }}
        backLabel={backLabel}
        onBack={onBack}
      />
      <div {...stylex.props(adminStyles.content)}>
        {/* 引用面随详情端点整包携带——引用清单独立路由位（$widgetKey/references）随路由批再分页签，
            本期同页两卡呈现（页签 = 子路由纪律不让位于伪页签） */}
        {infoCard}
        <div style={{ height: 12 }} />
        {hasReferences ? (
          referencesCard
        ) : (
          <AdminCard ariaLabel={t("admin.widgets.configSchemaTitle")}>
            <div {...stylex.props(adminStyles.descLabel)}>
              {t("admin.widgets.configSchemaTitle")}
            </div>
            {detail.configSchema !== null && detail.configSchema !== undefined ? (
              <pre {...stylex.props(styles.schema)}>
                {JSON.stringify(detail.configSchema, null, 2)}
              </pre>
            ) : (
              <div {...stylex.props(adminStyles.muted)} style={{ marginTop: 6 }}>
                {t("admin.widgets.configSchemaEmpty")}
              </div>
            )}
          </AdminCard>
        )}
      </div>
    </div>
  );
}
