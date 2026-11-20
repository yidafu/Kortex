// 分页条基线（UI 规范 §4 L1 列表页尾部横条 + §7 控件档；服务端分页受控组件——
// 语义对齐 openapi/common.yaml：PageParam page ≥ 1 / SizeParam size ≤ 200（pageSizeOptions
// 由调用方保证不越平台上限），total 由响应 Page 载体带出，本组件只消费。
// 翻页真实请求语义由父层触发：onChange 统一回传 (page, pageSize)，组件不持有页码状态，
// page 越界（> totalPages 或 < 1）由父层归一。形态裁剪：不做完整页码串（总页数 > 7 折叠
// 省略号 1 … c-1 c c+1 … N 形）——服务端分页主链路 = 上一页/下一页 + 页码指示 + 跳转输入，
// 页码串随首个大数据量列表页需求再补。边界：totalPages = max(1, ceil(total/pageSize))；
// total ≤ 0 全禁用；单页仅翻页钮禁用、跳转/条数控件保留。i18n 挂账：文案 zh-CN 直显
// （本包基线口径，无 t() 消费先例；「共 N 条 / 每页 / 第 x / N 页 / 跳至」待 i18n 键面扩展后收编）。
import * as stylex from "@stylexjs/stylex";
import { useState } from "react";
import { Button } from "./button";
import { Select } from "./select";

const DEFAULT_PAGE_SIZE_OPTIONS: readonly number[] = [10, 20, 50];

const styles = stylex.create({
  bar: {
    alignItems: "center",
    boxSizing: "border-box",
    color: "var(--kx-fg-muted)",
    columnGap: 16,
    display: "flex",
    flexWrap: "wrap",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    justifyContent: "space-between",
    rowGap: 8,
    width: "100%",
  },
  group: {
    alignItems: "center",
    display: "flex",
    flexWrap: "wrap",
    gap: 8,
  },
  text: {
    whiteSpace: "nowrap",
  },
  // Select/Input 基线 width:100%——固定宽槽位容器收敛横条内的实际占宽
  sizeSlot: {
    display: "inline-flex",
    width: 72,
  },
  jump: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    boxSizing: "border-box",
    color: "var(--kx-fg)",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 12.5,
    height: 28,
    paddingInline: 6,
    textAlign: "center",
    width: 56,
    ":focus": { outline: "none", borderColor: "var(--kx-border-2)" },
    ":focusVisible": {
      borderColor: "var(--kx-primary)",
      outline: "2px solid var(--kx-primary)",
      outlineOffset: "0px",
    },
  },
  jumpDisabled: {
    backgroundColor: "var(--kx-surface-2)",
    color: "var(--kx-fg-muted)",
    cursor: "default",
  },
});

export interface PaginationProps {
  /** 当前页码（服务端权威值；越界由父层归一，组件按原值展示与判定禁用） */
  page: number;
  /** 每页条数（服务端权威值） */
  pageSize: number;
  /** 总条数（响应 Page 载体带出，组件只消费） */
  total: number;
  /** 翻页/跳转/改条数统一回传 (page, pageSize)，真实请求由父层触发 */
  onChange: (page: number, pageSize: number) => void;
  /** 每页条数候选（缺省 [10, 20, 50]；平台 SizeParam 上限 200 由调用方保证） */
  pageSizeOptions?: readonly number[];
  ariaLabel?: string;
  disabled?: boolean;
}

export function Pagination({
  page,
  pageSize,
  total,
  onChange,
  pageSizeOptions = DEFAULT_PAGE_SIZE_OPTIONS,
  ariaLabel,
  disabled = false,
}: PaginationProps) {
  const totalPages = Math.max(1, Math.ceil(total / Math.max(1, pageSize)));
  const allDisabled = disabled || total <= 0;
  const prevDisabled = allDisabled || totalPages <= 1 || page <= 1;
  const nextDisabled = allDisabled || totalPages <= 1 || page >= totalPages;
  // 当前 pageSize 不在候选集时并入尾部，防原生 select 受控值不匹配任何 option
  const sizes = pageSizeOptions.includes(pageSize)
    ? pageSizeOptions
    : [...pageSizeOptions, pageSize];
  // 跳转输入草稿：null = 非编辑态（跟随受控 page）；提交（回车/失焦）置回 null 派生回显——
  // 非法值（越界/低于 1/非整数/与当前页同值）不回调即自然回弹，无 effect
  const [draft, setDraft] = useState<string | null>(null);
  const jumpValue = draft ?? String(page);

  const submitJump = () => {
    if (draft === null) return;
    setDraft(null);
    const parsed = Number(draft);
    if (!Number.isInteger(parsed) || parsed < 1 || parsed > totalPages || parsed === page) return;
    onChange(parsed, pageSize);
  };

  return (
    <nav aria-label={ariaLabel ?? "分页"} {...stylex.props(styles.bar)}>
      <span {...stylex.props(styles.text)}>共 {total} 条</span>
      <span {...stylex.props(styles.group)}>
        <span {...stylex.props(styles.text)}>每页</span>
        <span {...stylex.props(styles.sizeSlot)}>
          <Select
            value={String(pageSize)}
            onChange={(value) => {
              onChange(1, Number(value));
            }}
            options={sizes.map((size) => ({ value: String(size), label: String(size) }))}
            size="sm"
            disabled={allDisabled}
            ariaLabel="每页条数"
          />
        </span>
        <span {...stylex.props(styles.text)}>条</span>
        <Button
          size="sm"
          variant="secondary"
          disabled={prevDisabled}
          onClick={() => {
            onChange(page - 1, pageSize);
          }}
        >
          上一页
        </Button>
        <span {...stylex.props(styles.text)}>
          第 {page} / {totalPages} 页
        </span>
        <Button
          size="sm"
          variant="secondary"
          disabled={nextDisabled}
          onClick={() => {
            onChange(page + 1, pageSize);
          }}
        >
          下一页
        </Button>
        <span {...stylex.props(styles.text)}>跳至</span>
        <input
          type="number"
          min={1}
          max={totalPages}
          value={jumpValue}
          disabled={allDisabled}
          aria-label="页码跳转"
          onChange={(event) => {
            setDraft(event.target.value);
          }}
          onKeyDown={(event) => {
            if (event.key === "Enter") submitJump();
          }}
          onBlur={submitJump}
          {...stylex.props(styles.jump, allDisabled && styles.jumpDisabled)}
        />
        <span {...stylex.props(styles.text)}>页</span>
      </span>
    </nav>
  );
}
