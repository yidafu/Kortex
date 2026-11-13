// Schema 导入导出弹框（§2-8：导出 = POST export → 结构化快照 JSON 下载 + 只读回显；
// 导入 = 新 formKey 前端预检 + JSON.parse 原位报错 → POST /forms/import → 跳新 formKey；
// 导入剥离绑定与前缀语义后端既定——绑定不继承、导入后重新绑定）。
import { Button, Dialog, FieldHint, Input, Tabs, Textarea, toast } from "@kortex/ui";
import { useMutation } from "@tanstack/react-query";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "@tanstack/react-router";
import { createKortexClient } from "@kortex/api-client";
import { FIELD_KEY_REGEX } from "@kortex/form-designer";

const client = createKortexClient("/api");

const styles = stylex.create({
  body: { display: "flex", flexDirection: "column", gap: 12 },
  textarea: { minHeight: 220 },
  actions: { alignItems: "center", display: "flex", gap: 8 },
});

export function SchemaIoDialog({ formKey, onClose }: { formKey: string; onClose: () => void }) {
  const { t } = useTranslation();
  void t;
  const navigate = useNavigate();
  const [tab, setTab] = useState("export");
  const [exportText, setExportText] = useState("");
  const [importKey, setImportKey] = useState("");
  const [importText, setImportText] = useState("");
  const [importError, setImportError] = useState<string | null>(null);

  const doExport = useMutation({
    mutationFn: async () => {
      const { data } = await client.POST("/forms/{formKey}/export", {
        params: { path: { formKey } },
      });
      return data as unknown;
    },
    onSuccess: (snapshot) => {
      const text = JSON.stringify(snapshot, null, 2);
      setExportText(text);
      const blob = new Blob([text], { type: "application/json" });
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = url;
      anchor.download = `${formKey}.schema.json`;
      anchor.click();
      URL.revokeObjectURL(url);
    },
    onError: () => {
      toast("导出失败（快照导出随 C6 后端批落地）", "danger");
    },
  });

  const doImport = useMutation({
    mutationFn: async (body: unknown) => {
      const { data } = await client.POST("/forms/import", { body: body as never });
      return data;
    },
    onSuccess: (created) => {
      if (created !== null && created !== undefined && "formKey" in created) {
        toast(`导入成功：${String(created.formKey)}`, "success");
        onClose();
        void navigate({
          to: "/design/forms/$formKey",
          params: { formKey: String(created.formKey) },
        });
      }
    },
    onError: (error) => {
      setImportError(`导入被拒：${error instanceof Error ? error.message : String(error)}`);
    },
  });

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
      title="Schema 导入导出"
      hint={formKey}
      width={720}
    >
      <Tabs
        activeKey={tab}
        onChange={setTab}
        tabs={[
          { key: "export", label: "导出" },
          { key: "import", label: "导入" },
        ]}
      />
      {tab === "export" ? (
        <div {...stylex.props(styles.body)}>
          <div {...stylex.props(styles.actions)}>
            <Button
              size="sm"
              variant="primary"
              onClick={() => doExport.mutate()}
              disabled={doExport.isPending}
            >
              生成快照并下载
            </Button>
            <FieldHint>
              快照固化携带绑定清单 + 每引用表结构版本号（R6）；另存/导入不继承绑定。
            </FieldHint>
          </div>
          <Textarea
            value={exportText}
            onChange={setExportText}
            rows={12}
            mono
            readOnly={false}
            ariaLabel="导出快照"
          />
        </div>
      ) : (
        <div {...stylex.props(styles.body)}>
          <Input
            value={importKey}
            onChange={setImportKey}
            mono
            placeholder="新 formKey（^[a-z][a-z0-9_]{1,63}$）"
            ariaLabel="新 formKey"
          />
          <Textarea
            value={importText}
            onChange={(next) => {
              setImportText(next);
              setImportError(null);
            }}
            rows={12}
            mono
            placeholder="粘贴 schema JSON"
            ariaLabel="导入 JSON"
          />
          {importError !== null && <FieldHint tone="danger">{importError}</FieldHint>}
          <div {...stylex.props(styles.actions)}>
            <Button
              size="sm"
              variant="primary"
              disabled={importKey.trim() === "" || importText.trim() === ""}
              onClick={() => {
                if (!FIELD_KEY_REGEX.test(importKey.trim())) {
                  setImportError("formKey 不合法（^[a-z][a-z0-9_]{1,63}$）");
                  return;
                }
                try {
                  const parsed = JSON.parse(importText) as Record<string, unknown>;
                  // 新 formKey 覆写进载荷（导入 = 新键草稿；快照内原 formKey 仅为溯源——M03 §4.9）
                  doImport.mutate({ ...parsed, formKey: importKey.trim() });
                } catch (error) {
                  setImportError(
                    `JSON 解析失败：${error instanceof Error ? error.message : String(error)}`,
                  );
                }
              }}
            >
              导入为新表单
            </Button>
            <FieldHint>导入后绑定清空需重新绑定；编号前缀随重新绑定类型派生。</FieldHint>
          </div>
        </div>
      )}
    </Dialog>
  );
}
