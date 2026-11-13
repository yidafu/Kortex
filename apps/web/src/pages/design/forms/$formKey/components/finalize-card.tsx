// 定稿卡（字段冻结语义——触发链已切除 R6；空容器闸 A-P2-05 由页动作编排持有，此处呈现态）。
import { Button, Panel, Tag } from "@kortex/ui";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";

const styles = stylex.create({
  hint: { color: "var(--kx-fg-muted)", fontSize: 12.5, lineHeight: 1.55 },
});

export function FinalizeCard({
  fieldsFinalized,
  emptyCount,
  onFinalize,
}: {
  fieldsFinalized: boolean;
  emptyCount: number;
  onFinalize: () => void;
}) {
  const { t } = useTranslation();
  void t;
  return (
    <Panel
      title="定稿"
      actions={
        <Button size="sm" variant="primary" disabled={fieldsFinalized} onClick={onFinalize}>
          定稿字段
        </Button>
      }
    >
      <div {...stylex.props(styles.hint)}>
        定稿 = 字段冻结语义（键/dataType 进锁定域——再保存重置标记；触发链已切除）。
      </div>
      {emptyCount > 0 && (
        <div style={{ marginTop: 8 }}>
          <Tag tone="danger" dot>
            {emptyCount} 个无列子表容器——先添加列再定稿
          </Tag>
        </div>
      )}
      {fieldsFinalized && (
        <div style={{ marginTop: 8 }}>
          <Tag tone="violet" dot>
            已定稿
          </Tag>
        </div>
      )}
    </Panel>
  );
}
