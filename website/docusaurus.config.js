// @ts-check

// Kortex2 设计文档站（Docusaurus 3.x，npm 独立链，不进 pnpm workspace，与前端 gate 互不感知）。
// 内容直连仓库 docs/（../docs），不搬移不复制；分组 = 手写显式分类树（website/sidebars.js，虚拟分组零文件移动）。
// 复刻手册：~/.zcode/workspace/78d0367d-bd7a-494c-b40e-733410848873/DOCUSAURUS-SETUP.md
// 部署地址由 .github/workflows/docs.yml 计算后注入：DOCS_SITE_URL = 协议+域名（不含路径），
// DOCS_BASE_URL = 站点子路径（以 / 开头并以 / 结尾）。本地未设置时回落到占位值，仅用于 dev。

// UI 设计稿直链（pathname:///design-ui/...）构建期补 target=_blank —— 绕开 SPA 同源链接拦截
function k2DesignUiLinkTarget() {
  const walk = (node) => {
    if (!node || typeof node !== 'object') return;
    if (
      node.type === 'link' &&
      typeof node.url === 'string' &&
      node.url.startsWith('pathname:///design-ui/')
    ) {
      node.data = {
        ...(node.data ?? {}),
        hProperties: {
          ...((node.data && node.data.hProperties) ?? {}),
          target: '_blank',
          rel: 'noopener',
        },
      };
    }
    for (const child of node.children ?? []) walk(child);
  };
  return (tree) => walk(tree);
}

const siteUrl = process.env.DOCS_SITE_URL || 'https://example.com';
const baseUrl = process.env.DOCS_BASE_URL || '/';

/** @type {import('@docusaurus/types').Config} */
const config = {
  title: 'Kortex2 设计文档',
  tagline: 'Kortex 表单域全栈重写——域设计权威与重写计划',
  url: siteUrl,
  baseUrl,

  // 中文内容站点：默认语言即中文，无需 i18n 目录
  i18n: { defaultLocale: 'zh-Hans', locales: ['zh-Hans'] },

  onBrokenLinks: 'throw',

  presets: [
    [
      'classic',
      /** @type {import('@docusaurus/preset-classic').Options} */
      ({
        docs: {
          // 内容直连仓库 docs/（站点目录外挂的 monorepo 形态）
          path: '../docs',
          sidebarPath: require.resolve('./sidebars.js'),
          // 默认解析器剥数字前缀（01-xxx → doc id xxx，前缀转 sidebar_position）——
          // 业务流程档前缀是语义载荷（工单类型码 80100 / 编号即序），禁用之使 doc id = 完整文件名
          // stem，与 sidebars.js / check-sidebar 口径一致（2026-11-09 实证；改 config 后须 docusaurus clear）
          numberPrefixParser: false,
          // pathname:///design-ui/ 直链补 target=_blank：Docusaurus SPA 会拦截同源非路由链接的
          // 现页导航（点击无效果，2026-11-09 实证），_blank 硬导航不受拦截，且设计稿预览开新页
          // 不丢文档阅读位；手写 mdast 递归（不引 unist-util-visit，避开 pnpm 严格布局下的幽灵依赖）
          remarkPlugins: [k2DesignUiLinkTarget],
        },
        blog: false,
        // 必须注册，否则 src/css/custom.css 根本不会被打包（不报错、静默失效）
        theme: { customCss: require.resolve('./src/css/custom.css') },
      }),
    ],
  ],

  // .md 按纯 Markdown 解析（不走 MDX），存量文档零改动迁移
  markdown: {
    format: 'detect',
    // ```mermaid 代码块在 .md 直接可用（Markdown 层能力，无需 MDX）——设计文档图面换 mermaid 后启用
    mermaid: true,
    // 3.10 起 onBrokenMarkdownLinks 移到这里（顶层位置已废弃）
    hooks: { onBrokenMarkdownLinks: 'warn' },
  },

  // mermaid 渲染主题（手册 §4.2 按需装配——设计文档图面换 mermaid 后启用）
  themes: ['@docusaurus/theme-mermaid'],
  plugins: [
    // UI 设计稿静态挂载（docs/design/ui/**.html）：dev 经 configureDevServer 直读仓库原位文件（零拷贝），
    // build 经 postBuild 拷入 outDir/design-ui。正文链接走 pathname:///design-ui/...（免 onBrokenLinks
    // 检查，跳转原生 HTML）；设计稿不进文档路由与侧边栏，README.md 索引页仍是唯一入站页。
    function k2DesignUiStatic() {
      const path = require('path');
      const fs = require('fs');
      const mount = '/design-ui';
      const uiDir = path.join(__dirname, '..', 'docs', 'design', 'ui');
      return {
        name: 'k2-design-ui-static',
        configureDevServer({ app }) {
          app.use(mount, (req, res, next) => {
            let rel;
            try {
              rel = decodeURIComponent(req.path);
            } catch {
              return next();
            }
            const abs = path.resolve(uiDir, '.' + path.sep + rel.replace(/^\/+/, ''));
            // 防路径穿越：解析结果必须仍在 uiDir 内
            if (abs !== uiDir && !abs.startsWith(uiDir + path.sep)) return next();
            res.sendFile(abs, (err) => {
              if (err) next();
            });
          });
        },
        postBuild({ outDir }) {
          fs.cpSync(uiDir, path.join(outDir, 'design-ui'), { recursive: true });
        },
      };
    },
  ],

  themeConfig: /** @type {import('@docusaurus/preset-classic').ThemeConfig} */ ({
    announcementBar: {
      id: 'phase',
      // 原生 HTML 不经 Docusaurus Link 的 baseUrl 处理，子路径部署时必须手动带上
      content:
        '当前阶段＝<b>设计阶段</b>：只产出/演进设计文档，域落码随实施里程碑启动。执行序见 <a href="' +
        baseUrl +
        'docs/rewrite-plan">重写计划</a>。',
      backgroundColor: '#312e81',
      textColor: '#e0e7ff',
      isCloseable: false,
    },
    // 导航栏品牌位 + 浏览器标签页图标（static/img/logo.svg 同源双用）
    logo: { alt: 'Kortex2', src: 'img/logo.svg' },
    favicon: 'img/logo.svg',
    navbar: {
      title: 'Kortex2',
      items: [
        { to: '/', label: '首页', position: 'left' },
        // 用路由字符串 to: 而不是 type:'doc'，避免 docId 解析报错
        { to: '/docs/design', label: '设计文档', position: 'left' },
        { to: '/docs/rewrite-plan', label: '重写计划', position: 'left' },
      ],
    },
    footer: {
      style: 'dark',
      links: [
        {
          title: '文档',
          items: [
            { label: '设计文档总览', to: '/docs/design' },
            { label: '重写计划', to: '/docs/rewrite-plan' },
          ],
        },
        {
          title: '架构读序入口',
          items: [
            { label: '表单域', to: '/docs/design/表单域核心设计' },
            { label: '流程域', to: '/docs/design/流程域核心设计' },
            { label: '流程引擎', to: '/docs/design/流程引擎核心设计' },
            { label: '分派域', to: '/docs/design/分派域核心设计' },
          ],
        },
      ],
      copyright: `© ${new Date().getFullYear()} Kortex2`,
    },
  }),
};

module.exports = config;
