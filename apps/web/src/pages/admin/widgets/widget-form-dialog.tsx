import { DATA_TYPES, type DataType } from "@kortex/form-runtime";
import { dataTypeLabel } from "@kortex/form-designer";
import { Button, Dialog, FieldHint, Input, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useForm } from "@tanstack/react-form";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { errText, useFormWidgetMutations } from "./api";
import type { FormWidget } from "./api-types";

// 注册/编辑组件弹框（TanStack Form——表单状态机唯一选型，AGENTS 规则 8；照
// pages/design/tables/create-table-form 先例：校验在 onSubmit 内联 + error state 回显）。
// 契约形态裁定（openapi/design.yaml components.schemas.FormWidgetRegister 注释权威）：
// - 请求体不含 source——服务端固定登记 CUSTOM（BUILTIN 不可注册，本弹框无来源选项）；
// - widgetKey 创建后不可改（编辑形态只读呈现）；
// - dataTypes 为封闭集数组字段（单选下拉承载不了数组契约）——以封闭集 checkbox 组呈现，
//   词表 = form-runtime DATA_TYPES（经 satisfies 对契约 components["schemas"]["DataType"]
//   编译期同源，不手造词表），展示文案 = form-designer dataTypeLabel（宿主 i18n 同键覆写）；
// - defaultFor ⊆ dataTypes（前端联动摘除 + 后端 42239 兜底）。
// 编辑可改列按来源收敛（后端权威 40920，前端同步禁控）：CUSTOM 全量 / PLUGIN 仅 sortNo。

const styles = stylex.create({
  field: { display: "flex", flexDirection: "column", gap: 4 },
  fieldGap: { marginTop: 10 },
  label: { fontSize: 13, fontWeight: 500 },
  checkGrid: {
    columnGap: 10,
    display: "flex",
    flexWrap: "wrap",
    rowGap: 4,
  },
  checkItem: {
    alignItems: "center",
    cursor: "pointer",
    display: "inline-flex",
    fontSize: 12.5,
    gap: 4,
  },
  checkItemDisabled: { color: "var(--kx-fg-muted)", cursor: "default" },
  defaultGrid: { display: "flex", flexWrap: "wrap", gap: 4 },
  footer: { display: "flex", gap: 8, justifyContent: "flex-end" },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

const WIDGET_KEY_REGEX = /^[a-z][a-z0-9_]{1,63}$/;

interface WidgetFormValues {
  widgetKey: string;
  name: string;
  category: string;
  sortNo: string;
  dataTypes: DataType[];
  defaultFor: DataType[];
}

export function WidgetFormDialog(props: { widget: FormWidget | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { register, update } = useFormWidgetMutations();
  // widget null = 注册形态；非 null = 编辑形态（可改列随来源收敛，BUILTIN 编辑钮上游已禁）
  const editing = props.widget !== null;
  const source = props.widget?.source ?? "CUSTOM";
  const lockAllButSort = editing && source === "PLUGIN";
  const [error, setError] = useState("");

  const form = useForm({
    defaultValues: {
      widgetKey: props.widget?.widgetKey ?? "",
      name: props.widget?.name ?? "",
      category: props.widget?.category ?? "",
      sortNo: String(props.widget?.sortNo ?? 0),
      dataTypes: props.widget?.dataTypes ?? [],
      defaultFor: props.widget?.defaultFor ?? [],
    } as WidgetFormValues,
    onSubmit: async ({ value }) => {
      setError("");
      if (!editing && !WIDGET_KEY_REGEX.test(value.widgetKey.trim())) {
        setError(t("widgets.form.keyInvalid"));
        return;
      }
      if (!value.name.trim()) {
        setError(t("widgets.form.nameRequired"));
        return;
      }
      if (!lockAllButSort && value.dataTypes.length === 0) {
        setError(t("widgets.form.dataTypesRequired"));
        return;
      }
      const sortNo = Number(value.sortNo) || 0;
      try {
        if (!editing) {
          await register.mutateAsync({
            widgetKey: value.widgetKey.trim(),
            name: value.name.trim(),
            description: null,
            category: value.category.trim() === "" ? null : value.category.trim(),
            sortNo,
            dataTypes: value.dataTypes,
            ...(value.defaultFor.length === 0 ? {} : { defaultFor: value.defaultFor }),
          });
          toast(t("widgets.form.registered"), "success");
        } else {
          // 可改列按来源收敛：PLUGIN 仅 sort_no（其余列不进载荷——越界即 40920，不赌服务端宽容）
          await update.mutateAsync({
            widgetKey: props.widget!.widgetKey,
            body: {
              ...(lockAllButSort
                ? { sortNo }
                : {
                    name: value.name.trim(),
                    description: null,
                    category: value.category.trim() === "" ? null : value.category.trim(),
                    sortNo,
                    dataTypes: value.dataTypes,
                    defaultFor: value.defaultFor,
                  }),
              version: props.widget!.versionNo,
            },
          });
          toast(t("widgets.form.updated"), "success");
        }
        props.onClose();
      } catch (e) {
        setError(errText(e));
      }
    },
  });

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) props.onClose();
      }}
      title={
        editing
          ? t("widgets.form.editTitle", { widgetKey: props.widget!.widgetKey })
          : t("widgets.form.registerTitle")
      }
      hint={
        editing
          ? lockAllButSort
            ? t("widgets.form.pluginOnlySort")
            : t("widgets.form.builtinImmutable")
          : t("widgets.registerHint")
      }
      width={560}
      footer={
        <div {...stylex.props(styles.footer)}>
          <Button variant="secondary" onClick={props.onClose}>
            {t("widgets.form.cancel")}
          </Button>
          <Button
            variant="primary"
            disabled={register.isPending || update.isPending}
            onClick={() => void form.handleSubmit()}
          >
            {editing ? t("widgets.form.submitUpdate") : t("widgets.form.submitRegister")}
          </Button>
        </div>
      }
    >
      {!editing && (
        <form.Field name="widgetKey">
          {(field) => (
            <div {...stylex.props(styles.field)}>
              <span {...stylex.props(styles.label)}>{t("widgets.form.widgetKey")}</span>
              <Input
                value={field.state.value}
                onChange={(next) => {
                  void field.handleChange(next);
                }}
                placeholder="rich_text"
                mono
              />
              <FieldHint>{t("widgets.form.widgetKeyHint")}</FieldHint>
            </div>
          )}
        </form.Field>
      )}
      <form.Field name="name">
        {(field) => (
          <div {...stylex.props(styles.field, styles.fieldGap)}>
            <span {...stylex.props(styles.label)}>{t("widgets.form.nameLabel")}</span>
            <Input
              value={field.state.value}
              onChange={(next) => {
                void field.handleChange(next);
              }}
              ariaLabel={t("widgets.form.nameLabel")}
              disabled={lockAllButSort}
            />
          </div>
        )}
      </form.Field>
      <form.Field name="category">
        {(field) => (
          <div {...stylex.props(styles.field, styles.fieldGap)}>
            <span {...stylex.props(styles.label)}>{t("widgets.form.category")}</span>
            <Input
              value={field.state.value}
              onChange={(next) => {
                void field.handleChange(next);
              }}
              placeholder="基础控件"
              disabled={lockAllButSort}
            />
          </div>
        )}
      </form.Field>
      <form.Field name="sortNo">
        {(field) => (
          <div {...stylex.props(styles.field, styles.fieldGap)}>
            <span {...stylex.props(styles.label)}>{t("widgets.form.sortNo")}</span>
            <Input
              value={field.state.value}
              onChange={(next) => {
                void field.handleChange(next);
              }}
              type="number"
            />
          </div>
        )}
      </form.Field>
      <form.Field name="dataTypes">
        {(field) => (
          <div {...stylex.props(styles.field, styles.fieldGap)}>
            <span {...stylex.props(styles.label)}>{t("widgets.form.dataTypes")}</span>
            <div {...stylex.props(styles.checkGrid)}>
              {DATA_TYPES.map((dt) => (
                <label
                  key={dt}
                  {...stylex.props(styles.checkItem, lockAllButSort && styles.checkItemDisabled)}
                >
                  <input
                    type="checkbox"
                    checked={field.state.value.includes(dt)}
                    disabled={lockAllButSort}
                    onChange={(event) => {
                      if (event.target.checked) {
                        void field.handleChange([...field.state.value, dt]);
                      } else {
                        // 默认位 ⊆ 兼容集：摘除兼容项时同步摘除默认位声明
                        void field.handleChange(field.state.value.filter((item) => item !== dt));
                        void form.setFieldValue(
                          "defaultFor",
                          form.getFieldValue("defaultFor").filter((item) => item !== dt),
                        );
                      }
                    }}
                  />
                  {dataTypeLabel(dt)}
                </label>
              ))}
            </div>
            <FieldHint>{t("widgets.form.dataTypesHint")}</FieldHint>
          </div>
        )}
      </form.Field>
      <form.Subscribe selector={(state) => state.values.dataTypes}>
        {(dataTypes) => (
          <form.Field name="defaultFor">
            {(field) => (
              <div {...stylex.props(styles.field, styles.fieldGap)}>
                <span {...stylex.props(styles.label)}>{t("widgets.form.defaultFor")}</span>
                {dataTypes.length === 0 ? (
                  <span {...stylex.props(styles.hint)}>{t("widgets.form.noDefaultFor")}</span>
                ) : (
                  <div {...stylex.props(styles.checkGrid)}>
                    {dataTypes.map((dt) => (
                      <label
                        key={dt}
                        {...stylex.props(
                          styles.checkItem,
                          lockAllButSort && styles.checkItemDisabled,
                        )}
                      >
                        <input
                          type="checkbox"
                          checked={field.state.value.includes(dt)}
                          disabled={lockAllButSort}
                          onChange={(event) => {
                            void field.handleChange(
                              event.target.checked
                                ? [...field.state.value, dt]
                                : field.state.value.filter((item) => item !== dt),
                            );
                          }}
                        />
                        {dataTypeLabel(dt)} · {t("widgets.defaultForBadge")}
                      </label>
                    ))}
                  </div>
                )}
                <FieldHint>{t("widgets.form.defaultForHint")}</FieldHint>
              </div>
            )}
          </form.Field>
        )}
      </form.Subscribe>
      {error !== "" && <div {...stylex.props(styles.error)}>{error}</div>}
    </Dialog>
  );
}
