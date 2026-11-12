import { DropdownMenu } from "radix-ui";
// 下拉行为原语 = Radix DropdownMenu（统一包具名导出）；视觉层全走 StyleX + token 覆写
// （UI 规范 §8——不引入组件库自带视觉）。
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";

const styles = stylex.create({
  nav: {
    alignItems: "stretch",
    alignSelf: "stretch",
    display: "flex",
    position: "relative",
  },
  part: {
    alignItems: "center",
    backgroundColor: "transparent",
    borderStyle: "none",
    color: "var(--kx-fg-muted)",
    cursor: "pointer",
    display: "inline-flex",
    fontFamily: "var(--kx-font-sans)",
    fontSize: 13,
    gap: 6,
    paddingInline: 14,
    position: "relative",
  },
  partCurrent: {
    color: "var(--kx-primary)",
    fontWeight: 500,
  },
  partDivider: {
    borderLeft: "1px solid var(--kx-border)",
  },
  partCurrentBar: {
    "::after": {
      backgroundColor: "var(--kx-primary)",
      bottom: 0,
      content: "",
      height: 2,
      left: 14,
      position: "absolute",
      right: 14,
    },
  },
  content: {
    backgroundColor: "var(--kx-surface)",
    borderColor: "var(--kx-border)",
    borderRadius: 12,
    borderStyle: "solid",
    borderWidth: 1,
    boxShadow: "var(--kx-shadow-pop)",
    minWidth: 224,
    padding: 6,
    zIndex: 30,
  },
  groupTitle: {
    color: "var(--kx-fg-muted)",
    fontSize: 12,
    fontWeight: 400,
    margin: "4px 8px",
  },
  item: {
    alignItems: "center",
    borderRadius: 6,
    color: "var(--kx-fg)",
    cursor: "pointer",
    display: "flex",
    fontSize: 13,
    gap: 8,
    outline: "none",
    padding: "6px 8px",
    textAlign: "left",
    width: "100%",
  },
  itemDisabled: {
    color: "var(--kx-fg-muted)",
    cursor: "default",
    opacity: 0.7,
  },
});

export interface TopNavItem {
  /** 导航目标（disabled 占位项可不填——随批次启用） */
  to?: string;
  label: ReactNode;
  disabled?: boolean;
}

export interface TopNavSection {
  key: "exec" | "design" | "admin";
  label: string;
  current?: boolean;
  groupTitle?: string;
  items: TopNavItem[];
}

/** AppShell 顶栏三分区导航（UI 规范 §3：分区竖线 + 分组下拉面板；壳级组件落 @kortex/ui） */
export function TopNav({
  sections,
  onNavigate,
}: {
  sections: TopNavSection[];
  onNavigate?: (to: string) => void;
}) {
  return (
    <nav {...stylex.props(styles.nav)} aria-label="全局导航">
      {sections.map((section, index) => (
        <DropdownMenu.Root key={section.key}>
          <DropdownMenu.Trigger
            {...stylex.props(
              styles.part,
              section.current === true && styles.partCurrent,
              section.current === true && styles.partCurrentBar,
              index > 0 && styles.partDivider,
            )}
            asChild
          >
            <button type="button">{section.label}</button>
          </DropdownMenu.Trigger>
          <DropdownMenu.Portal>
            <DropdownMenu.Content {...stylex.props(styles.content)} sideOffset={4} align="start">
              {section.groupTitle !== undefined && (
                <DropdownMenu.Label {...stylex.props(styles.groupTitle)}>
                  {section.groupTitle}
                </DropdownMenu.Label>
              )}
              {section.items.map((item) => (
                <DropdownMenu.Item
                  key={String(item.label)}
                  {...stylex.props(styles.item, item.disabled === true && styles.itemDisabled)}
                  disabled={item.disabled === true}
                  onSelect={() => {
                    if (item.to !== undefined && item.disabled !== true) {
                      onNavigate?.(item.to);
                    }
                  }}
                >
                  {item.label}
                </DropdownMenu.Item>
              ))}
            </DropdownMenu.Content>
          </DropdownMenu.Portal>
        </DropdownMenu.Root>
      ))}
    </nav>
  );
}
