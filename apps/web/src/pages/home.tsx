import { APP_TITLE } from "@kortex/i18n";
import * as stylex from "@stylexjs/stylex";
import { useTranslation } from "react-i18next";

const styles = stylex.create({
  root: {
    display: "grid",
    gap: 12,
    paddingBlock: 24,
  },
  title: {
    fontSize: 20,
    fontWeight: 600,
    margin: 0,
  },
  desc: {
    color: "var(--kx-fg-muted)",
    fontSize: 14,
    lineHeight: 1.6,
    margin: 0,
  },
});

/** 首页占位（空脚手架：页面随域落码逐个替换） */
export function HomePage() {
  const { t } = useTranslation();
  return (
    <section {...stylex.props(styles.root)}>
      <h1 {...stylex.props(styles.title)}>{t(APP_TITLE)}</h1>
      <p {...stylex.props(styles.desc)}>
        前后端脚手架就绪：契约管线（spec-first 双端生成 + oasdiff 门禁）、后端
        Boot 4.1 + Kotlin 2.4 + Exposed 1.6 + Exposed Migrations + kotlinx.serialization、前端
        Vite 8 + React 19 + React Compiler + StyleX + TanStack。域实现待落码。
      </p>
    </section>
  );
}
