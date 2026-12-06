// 属性轨状态条（表单设计器核心设计 §2-10 面板三段第三段——属性轨 footer，flex-shrink:0）：
// 语义标记 / 定稿 / 就绪三卡收进可展开条，默认一行摘要（就绪 · 绑定 n/m · 定稿态——
// 13 稿状态条形态）；展开后三卡纵向呈现，max-height 40vh 内滚（保存/发布动作全程可见，
// 三卡不再常驻挤压属性卡区）。展开态本地持有（会话态，不持久化——折叠记忆只属分节）。
import { ListRow } from "@kortex/ui";
import { bindingCompleteness, leafFields, type FieldBinding } from "@kortex/form-designer";
import type { FormFieldDef } from "@kortex/form-runtime";
import * as stylex from "@stylexjs/stylex";
import { useMemo, useState, type ReactNode } from "react";
import { FinalizeCard } from "./finalize-card";
import { ReadinessCard } from "./readiness-card";
import { SemanticMarksCard } from "./semantic-marks-card";

const styles = stylex.create({
  strip: { flexShrink: 0, minWidth: 0 },
  chevron: { color: "var(--kx-fg-muted)", flex: "none", fontSize: 10 },
  summary: {
    color: "var(--kx-fg-muted)",
    flex: "1 1 0%",
    minWidth: 0,
    overflow: "hidden",
    textOverflow: "ellipsis",
    whiteSpace: "nowrap",
  },
  /** 展开体：三卡纵向 + max-height 40vh 内滚（§2-10 状态条展开口径） */
  body: {
    display: "flex",
    flexDirection: "column",
    gap: 12,
    marginTop: 12,
    maxHeight: "40vh",
    minWidth: 0,
    overflowY: "auto",
    overscrollBehavior: "contain",
  },
});

export interface RailStatusStripProps {
  fields: readonly FormFieldDef[];
  bindings: readonly FieldBinding[];
  schemaReady: boolean;
  fieldsFinalized: boolean;
  emptyCount: number;
  onFinalize: () => void;
}

export function RailStatusStrip({
  fields,
  bindings,
  schemaReady,
  fieldsFinalized,
  emptyCount,
  onFinalize,
}: RailStatusStripProps): ReactNode {
  const [open, setOpen] = useState(false);
  const completeness = useMemo(() => bindingCompleteness(fields, bindings), [fields, bindings]);
  const leafTotal = useMemo(() => leafFields(fields).length, [fields]);
  const bound = leafTotal - completeness.unbound.length;
  const summary = `${schemaReady ? "就绪" : "未就绪"} · 绑定 ${bound}/${leafTotal} · ${
    fieldsFinalized ? "已定稿" : "未定稿"
  }`;
  return (
    <div {...stylex.props(styles.strip)}>
      <ListRow
        variant="card"
        aria-expanded={open}
        aria-label={`状态条：${summary}`}
        style={{ fontSize: 12, gap: 6, minHeight: 32, padding: "0 10px" }}
        onClick={() => {
          setOpen((prev) => !prev);
        }}
      >
        <span aria-hidden="true" {...stylex.props(styles.chevron)}>
          {open ? "▾" : "▸"}
        </span>
        <span {...stylex.props(styles.summary)}>{summary}</span>
      </ListRow>
      {open && (
        <div {...stylex.props(styles.body)}>
          <SemanticMarksCard fields={fields} />
          <FinalizeCard
            fieldsFinalized={fieldsFinalized}
            emptyCount={emptyCount}
            onFinalize={onFinalize}
          />
          <ReadinessCard fields={fields} bindings={bindings} schemaReady={schemaReady} />
        </div>
      )}
    </div>
  );
}
