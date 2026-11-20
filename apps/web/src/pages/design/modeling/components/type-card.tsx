// 类型卡（R14-b 会话锚摘要呈现 + 深链——树位 / 前缀 / 启用态 / 绑定表单；
// 字典与类型管理深链随管理页落地转真，流程画布随 packages/bpmn 批转真页签锚）。
import { KeyCap, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";

const styles = stylex.create({
  grid: {
    display: "grid",
    gridTemplateColumns: "minmax(0, 1fr) minmax(0, 1fr)",
    gap: `${12}px ${16}px`,
  },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
  value: { fontSize: 13, marginTop: 2 },
  crumb: { color: "var(--kx-fg-muted)", fontSize: 12.5 },
  links: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 12,
    marginTop: 12,
  },
});

export interface TypeCardProps {
  typeCode: string;
  typeName: string;
  /** 树位面包屑（祖先名链） */
  crumb: string;
  prefix?: string | null;
  status: string;
  boundForm: { formKey: string; name: string } | null;
  onOpenDesigner: () => void;
  /** 流程画布页签锚（packages/bpmn 批——深链文本转页签切换） */
  onOpenFlow?: () => void;
}

export function TypeCard({
  typeCode,
  typeName,
  crumb,
  prefix,
  status,
  boundForm,
  onOpenDesigner,
  onOpenFlow,
}: TypeCardProps) {
  const { t } = useTranslation();
  void t;
  return (
    <Panel title={t("modeling.cardTitle")} hint={<KeyCap>{typeCode}</KeyCap>}>
      <div {...stylex.props(styles.grid)}>
        <div>
          <div {...stylex.props(styles.label)}>{t("modeling.title")}</div>
          <div {...stylex.props(styles.value)}>
            <span {...stylex.props(styles.crumb)}>{crumb} / </span>
            {typeName}
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.label)}>{t("modeling.cardPrefix")}</div>
          <div {...stylex.props(styles.value)}>
            {prefix !== null ? <KeyCap tone="muted">{prefix}</KeyCap> : "—"}
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.label)}>{t("modeling.cardStatus")}</div>
          <div {...stylex.props(styles.value)}>
            {status === "ENABLED" ? (
              <Tag tone="success" dot>
                启用
              </Tag>
            ) : (
              <Tag tone="muted">停用</Tag>
            )}
          </div>
        </div>
        <div>
          <div {...stylex.props(styles.label)}>{t("modeling.cardForm")}</div>
          <div {...stylex.props(styles.value)}>
            {boundForm !== null ? (
              <button
                type="button"
                onClick={onOpenDesigner}
                style={{
                  backgroundColor: "transparent",
                  borderStyle: "none",
                  color: "var(--kx-primary)",
                  cursor: "pointer",
                  fontFamily: "var(--kx-font-sans)",
                  fontSize: 13,
                  padding: 0,
                  textDecoration: "underline",
                }}
              >
                {boundForm.name}
              </button>
            ) : (
              <span style={{ color: "var(--kx-fg-muted)" }}>{t("modeling.cardNoForm")}</span>
            )}
          </div>
        </div>
      </div>
      <div {...stylex.props(styles.links)}>
        <a href="/design/tables?from=modeling" style={linkStyle}>
          {t("modeling.deepTables")}
        </a>
        <a href="/admin/dicts?from=modeling" style={linkStyle}>
          {t("modeling.deepDicts")}
        </a>
        {onOpenFlow !== undefined ? (
          <button
            type="button"
            onClick={onOpenFlow}
            style={{
              ...linkStyle,
              backgroundColor: "transparent",
              borderStyle: "none",
              cursor: "pointer",
              fontFamily: "var(--kx-font-sans)",
              padding: 0,
              textDecoration: "underline",
            }}
          >
            {t("modeling.deepFlow")}
          </button>
        ) : (
          <span style={{ color: "var(--kx-fg-muted)", fontSize: 12.5 }}>
            {t("modeling.deepFlow")}
          </span>
        )}
      </div>
    </Panel>
  );
}

const linkStyle = {
  color: "var(--kx-primary)",
  fontSize: 12.5,
} as const;
