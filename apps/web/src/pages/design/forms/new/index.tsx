// 新建表单页（P4 表单原型 S=720——路由布局方案 §5.3 模板 C：表单卡 + sticky 底部操作条；
// §6.2：表单键 + 名称 + 描述，创建成功直接进设计器。弹框升页——创建后不可改键）。
import { ApiError, createKortexClient } from "@kortex/api-client";
import { Button, Input, KeyCap, PageHeader, Panel, Textarea, toast } from "@kortex/ui";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { ensureDesignStrings } from "../../strings";

const client = createKortexClient("/api");

// 表单键形态（kebab-case：小写字母开头，字母/数字/连字符，不以连字符收尾——
// 与既有资产形态一致；后端 422 为权威闸，前端同形预检避免必败请求）
const FORM_KEY_REGEX = /^[a-z][a-z0-9]*(-[a-z0-9]+)*$/;

const idemKey = (): string =>
  typeof crypto !== "undefined" && "randomUUID" in crypto ? crypto.randomUUID() : `${Date.now()}`;

const styles = stylex.create({
  wrap: {
    display: "flex",
    flexDirection: "column",
    marginInline: "auto",
    minHeight: 0,
    paddingBottom: 0,
    width: "100%",
    maxWidth: 720,
  },
  stickyBar: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderTop: "1px solid var(--kx-border)",
    borderTopLeftRadius: 10,
    borderTopRightRadius: 10,
    bottom: 0,
    display: "flex",
    gap: 8,
    justifyContent: "flex-end",
    margin: "16px -24px 0",
    padding: "12px 24px",
    position: "sticky",
  },
  field: { display: "flex", flexDirection: "column", gap: 6, marginBottom: 14 },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
  required: { color: "var(--kx-danger)", marginRight: 2 },
  hint: { color: "var(--kx-fg-muted)", fontSize: 12 },
  error: { color: "var(--kx-danger)", fontSize: 12 },
  banner: {
    alignItems: "center",
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    borderRadius: 6,
    borderStyle: "solid",
    borderWidth: 1,
    color: "var(--kx-danger)",
    display: "flex",
    fontSize: 12.5,
    marginBottom: 12,
    padding: "8px 12px",
  },
});

export function FormsCreatePage() {
  ensureDesignStrings();
  const { t } = useTranslation();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [formKey, setFormKey] = useState("");
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const [touchedKey, setTouchedKey] = useState(false);

  const trimmedKey = formKey.trim();
  const keyInvalid = trimmedKey !== "" && !FORM_KEY_REGEX.test(trimmedKey);
  const canSubmit = trimmedKey !== "" && name.trim() !== "" && !keyInvalid;

  const create = useMutation({
    mutationFn: async () => {
      const { data } = await client.POST("/forms", {
        body: {
          formKey: trimmedKey,
          name: name.trim(),
          ...(description.trim() === "" ? {} : { description: description.trim() }),
        },
        params: { header: { "Idempotency-Key": idemKey() } },
      });
      return data;
    },
    onSuccess: (created) => {
      void queryClient.invalidateQueries({ queryKey: ["forms"] });
      toast(t("design.forms.createSuccess"), "success");
      void navigate({
        to: "/design/forms/$formKey",
        params: { formKey: created?.formKey ?? trimmedKey },
      });
    },
    onError: (err) => {
      toast(
        t("design.forms.createFailed", {
          message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
        }),
        "danger",
      );
    },
  });

  return (
    <div {...stylex.props(styles.wrap)}>
      <PageHeader
        title={t("design.forms.createTitle")}
        desc={t("design.forms.createKeyHint")}
        backLabel={t("forms.title")}
        onBack={() => {
          void navigate({ to: "/design/forms" });
        }}
      />
      <Panel title={t("design.forms.createTitle")}>
        {create.isError && (
          <div {...stylex.props(styles.banner)}>
            {t("design.forms.createFailed", {
              message:
                create.error instanceof ApiError
                  ? `${create.error.message}（${create.error.code}）`
                  : String(create.error),
            })}
          </div>
        )}
        <div {...stylex.props(styles.field)}>
          {/* html label htmlFor 关联：label 样式位为 span——以 aria-label 直连控件（表单键 mono 位） */}
          <span {...stylex.props(styles.label)}>
            <span {...stylex.props(styles.required)} aria-hidden="true">
              *
            </span>
            {t("design.forms.createKey")}
          </span>
          <Input
            value={formKey}
            onChange={(value) => {
              setFormKey(value);
              setTouchedKey(true);
            }}
            mono
            placeholder="form_key"
            ariaLabel={t("design.forms.createKey")}
            invalid={touchedKey && keyInvalid}
          />
          {touchedKey && keyInvalid ? (
            <div role="alert" {...stylex.props(styles.error)}>
              {t("design.forms.createKeyInvalid")}
            </div>
          ) : (
            <div {...stylex.props(styles.hint)}>
              <KeyCap tone="muted">device-change-apply</KeyCap>
            </div>
          )}
        </div>
        <div {...stylex.props(styles.field)}>
          <span {...stylex.props(styles.label)}>
            <span {...stylex.props(styles.required)} aria-hidden="true">
              *
            </span>
            {t("design.forms.createName")}
          </span>
          <Input
            value={name}
            onChange={setName}
            ariaLabel={t("design.forms.createName")}
            placeholder={t("forms.colName")}
          />
        </div>
        <div {...stylex.props(styles.field)}>
          <span {...stylex.props(styles.label)}>{t("design.forms.createDesc")}</span>
          <Textarea
            value={description}
            onChange={setDescription}
            ariaLabel={t("design.forms.createDesc")}
            rows={3}
          />
        </div>
      </Panel>
      {/* sticky 底部操作条（模板 C：取消左、保存右——主操作最右） */}
      <div {...stylex.props(styles.stickyBar)}>
        <Button
          variant="secondary"
          onClick={() => {
            void navigate({ to: "/design/forms" });
          }}
        >
          取消
        </Button>
        <Button
          variant="primary"
          disabled={!canSubmit || create.isPending}
          onClick={() => {
            create.mutate();
          }}
        >
          {t("design.forms.createSave")}
        </Button>
      </div>
    </div>
  );
}
