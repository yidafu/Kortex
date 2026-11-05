import i18next from "i18next";
import { initReactI18next } from "react-i18next";

// 文案资源（承原仓 @kortex/i18n 口径：zh-CN 直显语言，en 字典懒加载挂账——脚手架仅 zh-CN 基线；
// 域文案随落码在各消费位置或本包扩充）
const zhCN = {
  translation: {
    app: {
      title: "Kortex2 表单平台",
    },
  },
};

/** 语言初始化（render 前调用；装载完成才渲染首帧，失败也 resolve 不阻塞启动——承原仓口径） */
export async function initLocale(): Promise<void> {
  await i18next.use(initReactI18next).init({
    lng: "zh-CN",
    fallbackLng: "zh-CN",
    defaultNS: "translation",
    resources: { "zh-CN": zhCN },
    interpolation: { escapeValue: false },
    react: { useSuspense: false },
  });
}

export { i18next };
export const APP_TITLE = "app.title" as const;
