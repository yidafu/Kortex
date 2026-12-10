// 设计器元条（三态反映矩阵呈现位：状态/版本/业务前缀只读 + 动作组 + 脏标记）。
// P3 工具条承载左右栏折叠钮（折叠钮内嵌工具条两端；本条左端
// 组件面板折叠切换，属性轨折叠挂账）。工单类型绑定内联位（R10 单值绑定——绑定/换绑唯一
// 入口在表单侧，kx_form_def.wo_type_code；绑定节点限二级/三级且启用，后端守卫同口径）。
import { Button, IconButton, KeyCap, Select, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { designerActionMatrix } from "../action-matrix";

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
  woTypeBind: { alignItems: "center", display: "flex", gap: 6 },
  woTypeLabel: { color: "var(--kx-fg-muted)", fontSize: 12, flexShrink: 0 },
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
  /** 停用（PUBLISHED 态呈现；DISABLED 只读态不呈现） */
  onDisable?: () => void;
  /** 启用（DISABLED 态唯一写动作） */
  onEnable?: () => void;
  /** 工单类型绑定现值（null = 未绑定；随宿主 form 读面刷新） */
  woTypeCode?: string | null;
  /** 绑定候选（level≥2 且启用——宿主过滤；缺省不渲染绑定位——建模会话 mount 未接时） */
  woTypeOptions?: readonly { value: string; label: string }[];
  /** 绑定/换绑回传（"" = 解绑——仅草稿态放行，已发布 40927 由后端拒） */
  onWoTypeChange?: (code: string) => void;
  /** 左栏组件面板折叠切换（P3 工具条左端钮；缺省不渲染——建模会话 mount 未接三栏折叠时） */
  widgetPanelCollapsed?: boolean;
  onToggleWidgetPanel?: () => void;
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
  onDisable,
  onEnable,
  woTypeCode,
  woTypeOptions,
  onWoTypeChange,
  widgetPanelCollapsed = false,
  onToggleWidgetPanel,
}: DesignerMetaBarProps) {
  const actions = designerActionMatrix(status, fieldsFinalized);
  return (
    <div {...stylex.props(styles.bar)}>
      {onToggleWidgetPanel !== undefined && (
        <IconButton
          variant="secondary"
          size="md"
          aria-label={widgetPanelCollapsed ? "展开组件面板" : "收起组件面板"}
          aria-pressed={widgetPanelCollapsed}
          title={widgetPanelCollapsed ? "展开组件面板" : "收起组件面板"}
          style={{ flexShrink: 0 }}
          onClick={onToggleWidgetPanel}
        >
          {widgetPanelCollapsed ? "»" : "«"}
        </IconButton>
      )}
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
        {woTypeOptions !== undefined && onWoTypeChange !== undefined && (
          <div {...stylex.props(styles.woTypeBind)}>
            <span {...stylex.props(styles.woTypeLabel)}>工单类型</span>
            <Select
              value={woTypeCode ?? ""}
              onChange={onWoTypeChange}
              size="sm"
              width={260}
              ariaLabel="绑定工单类型"
              placeholder="未绑定"
              disabled={actions.readOnly}
              options={woTypeOptions}
            />
          </div>
        )}
      </div>
      <span {...stylex.props(styles.spacer)} />
      <div {...stylex.props(styles.actions)}>
        <Button size="sm" variant="primary" disabled={saving || !actions.canSave} onClick={onSave}>
          保存
        </Button>
        <Button size="sm" disabled={!actions.canPreview} onClick={onPreview}>
          预览
        </Button>
        <Button size="sm" disabled={!actions.canSchemaIo} onClick={onSchemaIo}>
          导入导出
        </Button>
        <Button size="sm" disabled={!actions.canVersions} onClick={onVersions}>
          版本
        </Button>
        <Button size="sm" disabled={!actions.canSaveAs} onClick={onSaveAs}>
          另存
        </Button>
        <Button size="sm" disabled={!actions.canFinalize} onClick={onFinalize}>
          定稿
        </Button>
        <Button size="sm" variant="primary" disabled={!actions.canPublish} onClick={onPublish}>
          发布
        </Button>
        {actions.canDisable && onDisable !== undefined && (
          <Button size="sm" variant="danger" onClick={onDisable}>
            停用
          </Button>
        )}
        {actions.canEnable && onEnable !== undefined && (
          <Button size="sm" variant="primary" onClick={onEnable}>
            启用
          </Button>
        )}
      </div>
    </div>
  );
}
