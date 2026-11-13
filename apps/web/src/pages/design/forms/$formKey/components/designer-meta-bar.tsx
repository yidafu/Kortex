// 设计器元条（§2-2 三态反映矩阵呈现位：状态/版本/业务前缀只读 + 动作组 + 脏标记）。
import { Button, KeyCap, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";

const styles = stylex.create({
  bar: {
    alignItems: "center",
    backgroundColor: "var(--kx-surface)",
    borderBottom: "1px solid var(--kx-border)",
    display: "flex",
    gap: 12,
    height: 48,
    paddingInline: 16,
  },
  name: { fontSize: 14, fontWeight: 600 },
  meta: { alignItems: "center", display: "flex", gap: 8 },
  spacer: { flex: 1 },
  actions: { alignItems: "center", display: "flex", gap: 8 },
});

export interface DesignerMetaBarProps {
  name: string;
  formKey: string;
  status: string;
  currentVersion: number;
  bizPrefix: string | null;
  dirty: boolean;
  saving: boolean;
  schemaReady: boolean;
  fieldsFinalized: boolean;
  onSave: () => void;
  onPreview: () => void;
  onSchemaIo: () => void;
  onVersions: () => void;
  onSaveAs: () => void;
  onPublish: () => void;
  onFinalize: () => void;
}

export function DesignerMetaBar({
  name,
  formKey,
  status,
  currentVersion,
  bizPrefix,
  dirty,
  saving,
  schemaReady,
  fieldsFinalized,
  onSave,
  onPreview,
  onSchemaIo,
  onVersions,
  onSaveAs,
  onPublish,
  onFinalize,
}: DesignerMetaBarProps) {
  return (
    <div {...stylex.props(styles.bar)}>
      <span {...stylex.props(styles.name)}>{name}</span>
      <KeyCap>{formKey}</KeyCap>
      <div {...stylex.props(styles.meta)}>
        {status === "PUBLISHED" ? (
          <Tag tone="primary" dot>
            已发布 v{currentVersion}
          </Tag>
        ) : status === "DISABLED" ? (
          <Tag tone="muted">已停用</Tag>
        ) : (
          <Tag tone="draft">草稿</Tag>
        )}
        {schemaReady ? (
          <Tag tone="success">表结构就绪</Tag>
        ) : (
          <Tag tone="warning">表结构未就绪</Tag>
        )}
        {fieldsFinalized && <Tag tone="violet">已定稿</Tag>}
        {bizPrefix !== null && <KeyCap tone="muted">{bizPrefix}</KeyCap>}
        {dirty && (
          <Tag tone="warning" dot>
            未保存
          </Tag>
        )}
      </div>
      <span {...stylex.props(styles.spacer)} />
      <div {...stylex.props(styles.actions)}>
        <Button size="sm" variant="primary" disabled={saving} onClick={onSave}>
          保存
        </Button>
        <Button size="sm" onClick={onPreview}>
          预览
        </Button>
        <Button size="sm" onClick={onSchemaIo}>
          导入导出
        </Button>
        <Button size="sm" onClick={onVersions}>
          版本
        </Button>
        <Button size="sm" onClick={onSaveAs}>
          另存
        </Button>
        <Button size="sm" onClick={onFinalize}>
          定稿
        </Button>
        <Button size="sm" variant="primary" onClick={onPublish}>
          发布
        </Button>
      </div>
    </div>
  );
}
