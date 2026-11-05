import { APP_TITLE } from "@kortex/i18n";
import * as stylex from "@stylexjs/stylex";
import type { ReactNode } from "react";
import { useTranslation } from "react-i18next";

const styles = stylex.create({
  header: {
    alignItems: "center",
    borderBottom: "1px solid var(--kx-border)",
    backgroundColor: "var(--kx-bg)",
    display: "flex",
    height: 48,
    paddingInline: 16,
  },
  title: {
    fontSize: 16,
    fontWeight: 600,
  },
  main: {
    margin: "0 auto",
    maxWidth: 960,
    padding: 16,
  },
});

/** 应用骨架（顶导航 + 主区；导航与完整布局随 UI 层落码） */
export function AppShell({ children }: { children: ReactNode }) {
  const { t } = useTranslation();
  return (
    <div>
      <header {...stylex.props(styles.header)}>
        <span {...stylex.props(styles.title)}>{t(APP_TITLE)}</span>
      </header>
      <main {...stylex.props(styles.main)}>{children}</main>
    </div>
  );
}
