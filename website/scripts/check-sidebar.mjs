// 校验 docs/ 内容树与 website/sidebars.js 显式登记一致（虚拟分组模式的纪律门禁）：
// 漏登记（docs 有文件而侧边栏无条目）与死条目（侧边栏 id 无对应文件）均非零退出。
// 用法：node scripts/check-sidebar.mjs（docs:dev / docs:build 前置）
import { readdirSync, statSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const siteRoot = dirname(dirname(fileURLToPath(import.meta.url)));
const docsRoot = join(siteRoot, '..', 'docs');

// docs 树全部 md → doc id（目录内 README.md = 分类索引，doc id 保留 README stem——路由 slug 由 Docusaurus 剥离）
// `_` 前缀文件/目录（_src、_模板与口径 等）Docusaurus 自身忽略、永不可成为 doc id，此处同步跳过——
// 口径必须与站点一致，否则门禁会要求登记根本登记不上的 id（2026-11-09 实证）
// design/archive/（裁定归档）：2026-11-09 用户裁定退出侧边栏导航——页面仍在站内生成（README/正文指针
// 链接可达），但不再要求登记侧边栏，与「全登记」口径的偏差在此显式登记
function collectFiles(dir, prefix = '') {
  if (prefix === 'design/archive') return [];
  const out = [];
  for (const name of readdirSync(dir).sort()) {
    if (name.startsWith('_')) continue;
    const full = join(dir, name);
    if (statSync(full).isDirectory()) {
      out.push(...collectFiles(full, prefix ? `${prefix}/${name}` : name));
    } else if (name.endsWith('.md')) {
      out.push(name === 'README.md' ? (prefix ? `${prefix}/README` : 'README') : prefix ? `${prefix}/${name.slice(0, -3)}` : name.slice(0, -3));
    }
  }
  return out;
}

function collectIds(items, acc = new Set()) {
  for (const item of items ?? []) {
    if (item.type === 'doc') acc.add(item.id);
    if (item.link?.type === 'doc') acc.add(item.link.id);
    if (item.items) collectIds(item.items, acc);
  }
  return acc;
}

const files = collectFiles(docsRoot);
const sidebar = createRequire(import.meta.url)(join(siteRoot, 'sidebars.js'));
const ids = collectIds(Object.values(sidebar).flat(2));

const missing = files.filter((f) => !ids.has(f));
const dead = [...ids].filter((id) => !files.includes(id));

if (missing.length || dead.length) {
  for (const f of missing) console.error(`漏登记：docs/${f}.md 不在 sidebars.js —— 新增文档须同步登记分组`);
  for (const d of dead) console.error(`死条目：sidebars.js doc id "${d}" 无对应文件`);
  process.exit(1);
}
console.log(`check-sidebar ok：${files.length} 个文档全部登记，无死条目`);
