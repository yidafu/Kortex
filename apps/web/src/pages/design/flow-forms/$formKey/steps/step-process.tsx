// 步④ 流程图（R15 §11.3④ 一期档——节点大纲只读 + 创建/绑定流程小表单（PUT /flow-forms/{formKey}/process
// 真端点）+ bpmn 画布占位卡（packages/bpmn 批落位前占位，草稿 XML 通道已通注记）。
import { ApiError } from "@kortex/api-client";
import { Button, Empty, Input, KeyCap, Panel, Switch, Tag, toast } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { useTranslation } from "react-i18next";
import { isNotImplementedError, useProcessLinkMutation, type FlowFormDetail } from "../../api";
import { readinessMap } from "../../session";

const styles = stylex.create({
  banner: {
    borderColor: "var(--kx-warning)",
    borderRadius: 8,
    borderStyle: "solid",
    borderWidth: 1,
    fontSize: 12.5,
    marginBottom: 12,
    padding: "6px 10px",
  },
  errorBanner: { borderColor: "var(--kx-danger)", color: "var(--kx-danger)", marginBottom: 12 },
  layout: { alignItems: "start", display: "flex", gap: 12, minWidth: 0 },
  left: { display: "flex", flex: "1 1 0%", flexDirection: "column", gap: 12, minWidth: 0 },
  right: { flex: "0 0 340px", minWidth: 0 },
  canvas: {
    alignItems: "center",
    borderColor: "var(--kx-border)",
    borderRadius: 10,
    borderStyle: "dashed",
    borderWidth: 1,
    display: "flex",
    flexDirection: "column",
    minHeight: 220,
    justifyContent: "center",
    padding: 16,
  },
  muted: { color: "var(--kx-fg-muted)", fontSize: 12 },
  mono: { fontFamily: "var(--kx-font-mono)", fontSize: 12 },
  nodeRow: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    padding: "6px 4px",
  },
  formCol: { display: "flex", flexDirection: "column", gap: 8 },
  fieldRow: { alignItems: "center", display: "flex", gap: 8 },
  fieldLabel: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

export function StepProcess({ formKey, detail }: { formKey: string; detail: FlowFormDetail }) {
  const { t } = useTranslation();
  const link = useProcessLinkMutation(formKey);
  const [defKey, setDefKey] = useState(detail.summary.processDefKey ?? "");
  const [name, setName] = useState("");
  const [createIfAbsent, setCreateIfAbsent] = useState(true);
  const [linkError, setLinkError] = useState<string | null>(null);
  const readiness = readinessMap(detail.readiness);
  const step4 = readiness["4"];
  const nodes = detail.nodeBindings;

  const doLink = () => {
    setLinkError(null);
    link.mutate(
      {
        processDefKey: defKey.trim(),
        name: name.trim() === "" ? null : name.trim(),
        createIfAbsent,
      },
      {
        onSuccess: () => {
          toast(t("flowForms.s4Linked"), "success");
        },
        onError: (err) => {
          setLinkError(
            isNotImplementedError(err)
              ? t("flowForms.notImplementedBanner")
              : t("flowForms.s4LinkFailed", {
                  message: err instanceof ApiError ? `${err.message}（${err.code}）` : String(err),
                }),
          );
        },
      },
    );
  };

  return (
    <div>
      {!step4.ready && (
        <div {...stylex.props(styles.banner)}>
          {t("flowForms.stepNotReady", { reason: step4.reason })}
        </div>
      )}
      {linkError !== null && <div {...stylex.props(styles.errorBanner)}>{linkError}</div>}
      <div {...stylex.props(styles.layout)}>
        <div {...stylex.props(styles.left)}>
          <div {...stylex.props(styles.canvas)}>
            {detail.processDraft === null || detail.processDraft === undefined ? (
              <span {...stylex.props(styles.muted)}>{t("flowForms.s4CanvasEmpty")}</span>
            ) : (
              <span {...stylex.props(styles.muted)}>
                {t("flowForms.s4CanvasPlaceholder", { chars: detail.processDraft.length })}
              </span>
            )}
          </div>
          <Panel title={t("flowForms.s4NodeOutline")}>
            {nodes.length === 0 ? (
              <div {...stylex.props(styles.muted)}>{t("flowForms.s4NoNodes")}</div>
            ) : (
              nodes.map((node) => (
                <div key={node.nodeKey} {...stylex.props(styles.nodeRow)}>
                  <Tag tone={node.nodeType === "userTask" ? "primary" : "muted"}>
                    {node.nodeType}
                  </Tag>
                  <span {...stylex.props(styles.mono)}>{node.nodeKey}</span>
                  <span>{node.nodeName ?? "—"}</span>
                </div>
              ))
            )}
          </Panel>
        </div>
        <div {...stylex.props(styles.right)}>
          <Panel title={t("flowForms.s4Link")} hint={detail.summary.processDefKey ?? undefined}>
            {detail.summary.processDefKey != null && (
              <div {...stylex.props(styles.fieldRow)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s4NoProcess")}</span>
                <KeyCap tone="violet">{detail.summary.processDefKey}</KeyCap>
              </div>
            )}
            {detail.summary.processDefKey == null && (
              <div {...stylex.props(styles.muted)}>{t("flowForms.s4NoProcess")}</div>
            )}
            <div {...stylex.props(styles.formCol)} style={{ marginTop: 8 }}>
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s4DefKey")}</span>
              <Input value={defKey} onChange={setDefKey} mono ariaLabel={t("flowForms.s4DefKey")} />
              <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s4DefName")}</span>
              <Input value={name} onChange={setName} ariaLabel={t("flowForms.s4DefName")} />
              <div {...stylex.props(styles.fieldRow)}>
                <span {...stylex.props(styles.fieldLabel)}>{t("flowForms.s4CreateIfAbsent")}</span>
                <Switch
                  checked={createIfAbsent}
                  onChange={setCreateIfAbsent}
                  ariaLabel={t("flowForms.s4CreateIfAbsent")}
                />
                <div style={{ flex: 1 }} />
                <Button
                  variant="primary"
                  size="sm"
                  disabled={defKey.trim() === "" || link.isPending}
                  onClick={doLink}
                >
                  {t("flowForms.s4Link")}
                </Button>
              </div>
            </div>
          </Panel>
          {nodes.length === 0 && <Empty text={t("flowForms.s4NoNodes")} />}
        </div>
      </div>
    </div>
  );
}
