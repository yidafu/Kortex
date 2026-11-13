// 就绪卡（R6 换轨 = 绑定完备性 + 字典/类型引用核验——发布前可见、不阻断编辑，发布校验拦截兜底）。
import { KeyCap, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useMemo } from "react";
import { useTranslation } from "react-i18next";
import { bindingCompleteness, referencedDictKeys, type FieldBinding } from "@kortex/form-designer";
import type { FormFieldDef } from "@kortex/form-runtime";

const styles = stylex.create({
  row: {
    alignItems: "center",
    display: "flex",
    fontSize: 12.5,
    gap: 8,
    padding: "3px 0",
    flexWrap: "wrap",
  },
  label: { color: "var(--kx-fg-muted)", fontSize: 12 },
});

export function ReadinessCard({
  fields,
  bindings,
  schemaReady,
}: {
  fields: readonly FormFieldDef[];
  bindings: readonly FieldBinding[];
  schemaReady: boolean;
}) {
  const { t } = useTranslation();
  void t;
  const completeness = useMemo(() => bindingCompleteness(fields, bindings), [fields, bindings]);
  const dictKeys = useMemo(() => referencedDictKeys(fields), [fields]);
  return (
    <Panel title="就绪检查" hint="发布前可见、不阻断编辑">
      <div {...stylex.props(styles.row)}>
        <span {...stylex.props(styles.label)}>绑定完备性</span>
        {completeness.unbound.length === 0 ? (
          <Tag tone="success" dot>
            完备
          </Tag>
        ) : (
          <Tag tone="warning" dot>
            未绑定 {completeness.unbound.length}
          </Tag>
        )}
      </div>
      <div {...stylex.props(styles.row)}>
        <span {...stylex.props(styles.label)}>表结构</span>
        {schemaReady ? (
          <Tag tone="success" dot>
            就绪
          </Tag>
        ) : (
          <Tag tone="warning" dot>
            未就绪（先建表过审）
          </Tag>
        )}
      </div>
      {dictKeys.length > 0 && (
        <div {...stylex.props(styles.row)}>
          <span {...stylex.props(styles.label)}>字典引用</span>
          {dictKeys.map((key) => (
            <KeyCap key={key} tone="violet">
              {key}
            </KeyCap>
          ))}
        </div>
      )}
    </Panel>
  );
}
