// 筛选卡基线（路由布局方案 §5.1 模板 A：筛选字段 ≤5 个（超出收「更多筛选」为页面职责），
// 查询与重置固定行尾；筛选值进 URL 由页面负责。grid 4 列，<1280 降 2 列——§10 响应式）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { Button } from "./button";

const styles = stylex.create({
  card: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderRadius: 10,
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-card)",
    marginBottom: 12,
    padding: 14,
  },
  grid: {
    display: "grid",
    gap: "10px 12px",
    gridTemplateColumns: "repeat(4, minmax(0, 1fr))",
    "@media (max-width: 1279px)": {
      gridTemplateColumns: "repeat(2, minmax(0, 1fr))",
    },
  },
  fieldLabel: {
    color: "var(--kx-fg-muted)",
    display: "block",
    fontSize: 12,
    marginBottom: 4,
  },
  actions: {
    alignItems: "flex-end",
    display: "flex",
    gap: 8,
    gridColumn: "4",
    justifyContent: "flex-end",
    "@media (max-width: 1279px)": {
      gridColumn: "1 / -1",
    },
  },
});

export interface FilterBarProps {
  /** 筛选字段（FilterField 2–5 个） */
  children: ReactNode;
  onQuery: () => void;
  onReset: () => void;
  queryLabel?: string;
  resetLabel?: string;
}

export function FilterBar({
  children,
  onQuery,
  onReset,
  queryLabel = "查询",
  resetLabel = "重置",
}: FilterBarProps) {
  return (
    <section aria-label="筛选" {...stylex.props(styles.card)}>
      <div {...stylex.props(styles.grid)}>
        {children}
        <div {...stylex.props(styles.actions)}>
          <Button variant="secondary" onClick={onReset}>
            {resetLabel}
          </Button>
          <Button variant="primary" onClick={onQuery}>
            {queryLabel}
          </Button>
        </div>
      </div>
    </section>
  );
}

export function FilterField({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div>
      <label {...stylex.props(styles.fieldLabel)}>{label}</label>
      {children}
    </div>
  );
}
