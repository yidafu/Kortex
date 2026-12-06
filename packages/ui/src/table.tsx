// 封装表格基线（UI 规范 §7 数据表 + 路由布局方案 §7.8：表头 surface-2 + 12 muted + 上下边框；
// 行分隔 border、hover surface-2；数值/时间右对齐 tabular-nums；关键列 mono；横向溢出表格内滚动）。
// DataTable 与页面内自定义单元格表格（矩阵 / 差异 / 动态列）共用本样式单源——页面不得手写裸 <table>。
// 可点击行（Tr onClick）自带 tabIndex 与 Enter/Space 激活——行导航不退化为鼠标专属。
import {
  createContext,
  useContext,
  type CSSProperties,
  type KeyboardEvent,
  type ReactNode,
} from "react";
import type {
  HTMLAttributes,
  TableHTMLAttributes,
  TdHTMLAttributes,
  ThHTMLAttributes,
} from "react";
import * as stylex from "@stylexjs/stylex";
import { joinClassName } from "./class-name";

type Align = "left" | "right";

const styles = stylex.create({
  scroll: {
    overflowX: "auto",
    width: "100%",
  },
  table: {
    borderCollapse: "collapse",
    fontSize: 12.5,
    width: "100%",
  },
  th: {
    backgroundColor: "var(--kx-surface-2)",
    borderBottom: "1px solid var(--kx-border)",
    borderTop: "1px solid var(--kx-border)",
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    padding: "8px 12px",
    textAlign: "left",
    whiteSpace: "nowrap",
  },
  td: {
    borderBottom: "1px solid var(--kx-border)",
    color: "var(--kx-fg)",
    padding: "9px 12px",
    verticalAlign: "middle",
  },
  right: {
    fontVariantNumeric: "tabular-nums",
    textAlign: "right",
  },
  mono: {
    fontFamily: "var(--kx-font-mono)",
    fontSize: 12,
  },
  rowHover: {
    ":hover": { backgroundColor: "var(--kx-surface-2)" },
  },
  rowClickable: {
    cursor: "pointer",
    ":focusVisible": { outline: "2px solid var(--kx-primary)", outlineOffset: -2 },
  },
  noBottomBorder: {
    borderBottomStyle: "none",
  },
});

/** 行所在区（表头行无 hover；表体行 hover——由 THead / TBody 下发） */
const TableSectionContext = createContext<"head" | "body">("body");

export interface TableProps extends Omit<TableHTMLAttributes<HTMLTableElement>, "style"> {
  children: ReactNode;
  ariaLabel?: string;
  /** 行内尺寸/边距微调 */
  style?: CSSProperties;
  className?: string;
}

export function Table({ children, ariaLabel = "数据表", style, className, ...rest }: TableProps) {
  return (
    <div {...stylex.props(styles.scroll)}>
      <table
        aria-label={ariaLabel}
        {...rest}
        className={joinClassName(stylex.props(styles.table).className, className)}
        style={style}
      >
        {children}
      </table>
    </div>
  );
}

export function THead({ children, ...rest }: HTMLAttributes<HTMLTableSectionElement>) {
  return (
    <thead {...rest}>
      <TableSectionContext.Provider value="head">{children}</TableSectionContext.Provider>
    </thead>
  );
}

export function TBody({ children, ...rest }: HTMLAttributes<HTMLTableSectionElement>) {
  return (
    <tbody {...rest}>
      <TableSectionContext.Provider value="body">{children}</TableSectionContext.Provider>
    </tbody>
  );
}

export interface TrProps extends Omit<HTMLAttributes<HTMLTableRowElement>, "style"> {
  style?: CSSProperties;
  className?: string;
}

export function Tr({ style, className, onClick, onKeyDown, tabIndex, ...rest }: TrProps) {
  const inBody = useContext(TableSectionContext) === "body";
  const clickable = inBody && onClick !== undefined;
  const rowKeyDown = (event: KeyboardEvent<HTMLTableRowElement>) => {
    onKeyDown?.(event);
    // 仅行体自身的按键触发激活：行内操作钮上的 Enter/Space 归按钮自身
    if (!clickable || event.defaultPrevented || event.target !== event.currentTarget) return;
    if (event.key === "Enter" || event.key === " ") {
      event.preventDefault();
      onClick?.(event as unknown as Parameters<NonNullable<typeof onClick>>[0]);
    }
  };
  return (
    <tr
      onClick={onClick}
      onKeyDown={clickable ? rowKeyDown : onKeyDown}
      tabIndex={clickable ? (tabIndex ?? 0) : tabIndex}
      {...rest}
      className={joinClassName(
        stylex.props(inBody && styles.rowHover, clickable && styles.rowClickable).className,
        className,
      )}
      style={style}
    />
  );
}

export interface ThProps extends Omit<ThHTMLAttributes<HTMLTableCellElement>, "style" | "align"> {
  align?: Align;
  /** 缺省 col（列表头）；行头（矩阵首列等）传 row */
  scope?: "col" | "row";
  /** 代码记号列表头（§1.4 mono） */
  mono?: boolean;
  style?: CSSProperties;
  className?: string;
}

export function Th({
  align = "left",
  scope = "col",
  mono = false,
  style,
  className,
  ...rest
}: ThProps) {
  return (
    <th
      scope={scope}
      {...rest}
      className={joinClassName(
        stylex.props(styles.th, align === "right" && styles.right, mono && styles.mono).className,
        className,
      )}
      style={style}
    />
  );
}

export interface TdProps extends Omit<TdHTMLAttributes<HTMLTableCellElement>, "style" | "align"> {
  align?: Align;
  /** 代码记号列（§1.4 mono） */
  mono?: boolean;
  /** 末行去底边（表体最后一行与容器底边不叠线） */
  bottomBorder?: boolean;
  style?: CSSProperties;
  className?: string;
}

export function Td({
  align = "left",
  mono = false,
  bottomBorder = true,
  style,
  className,
  ...rest
}: TdProps) {
  return (
    <td
      {...rest}
      className={joinClassName(
        stylex.props(
          styles.td,
          align === "right" && styles.right,
          mono && styles.mono,
          !bottomBorder && styles.noBottomBorder,
        ).className,
        className,
      )}
      style={style}
    />
  );
}
