// 校验 docs/design/ui/ 设计稿符合《UI风格与布局规范.md》（§9 对照义务的纪律门禁）：
//   1) token 块逐值对照 §1 值表（稿面前缀只改名不改值；缺 token / 值漂移即红）
//   2) 字号阶封闭（§1.4：11 仅限稿面注记，逐行列出供人工核；<11 或阶外即红）
//   3) 圆角四档封闭（§1.6：4 仅限 mono 胶囊；7/8 等中间档即红）
//   4) fr 轨道一律 minmax 包裹、双 fr 比例 ∈ {1:1, 7:5}（§5 约束 2）
//   5) 断点仅 {1279, 1023} 两档（§10）；<1024 须有桌面端整页提示
//   6) token 定义外零裸色（§0 值单源：禁 hex/rgb 字面量，派生走 color-mix）
//   7) AppShell 标记在场（§3：三分区导航 + 面包屑 + 原型注记 + 状态栏 + html[data-theme] 主题钮 §2）
// 用法：node scripts/check-design-ui.mjs（docs:dev / docs:build 前置）
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const siteRoot = dirname(dirname(fileURLToPath(import.meta.url)));
const uiRoot = join(siteRoot, '..', 'docs', 'design', 'ui');

// §1 值表（suffix → 期望值；稿面 token = 前缀 + suffix，值须逐一相等）
const TOKEN_TABLE = {
  bg: 'light-dark(#f2f4f8, #13161c)',
  surface: 'light-dark(#ffffff, #1d222b)',
  surface2: 'light-dark(#f7f8fb, #242a36)',
  border: 'light-dark(#e2e6ee, #2e3644)',
  border2: 'light-dark(#c9d1e0, #3c4557)',
  text: 'light-dark(#1d2434, #e8ecf4)',
  muted: 'light-dark(#5f6b80, #98a3b8)',
  primary: 'light-dark(#2e6be6, #5f8dff)',
  'primary-fg': '#ffffff',
  'primary-soft': 'light-dark(#e9f0fe, #223252)',
  'primary-deep': 'light-dark(#1f56c2, #7da1ff)',
  green: 'light-dark(#178a4c, #3ecf8e)',
  'green-soft': 'light-dark(#e4f6ec, #16342a)',
  red: 'light-dark(#c73c3c, #ef6f66)',
  'red-soft': 'light-dark(#fdecec, #3c2224)',
  amber: 'light-dark(#a96a08, #e0a84f)',
  'amber-soft': 'light-dark(#fcf3e2, #3a2f1c)',
  violet: 'light-dark(#6b4fd8, #a795f0)',
  'violet-soft': 'light-dark(#efecfd, #2b2745)',
  cyan: 'light-dark(#0d7a8c, #4cc4d8)',
  'shadow-card': 'light-dark(0 1px 2px rgba(16, 24, 40, 0.03), 0 1px 2px rgba(0, 0, 0, 0.25))',
  'shadow-pop': 'light-dark(0 10px 28px rgba(15, 23, 42, 0.12), 0 10px 28px rgba(0, 0, 0, 0.5))',
};
const FONT_LADDER = new Set(['11', '12', '12.5', '13', '14', '16', '19']);
const RADIUS_SET = new Set(['4px', '6px', '10px', '12px', '999px', '50%']);
const BREAKPOINTS = new Set(['1279', '1023']);
const COLOR_LITERAL = /#[0-9a-fA-F]{3,8}\b|rgba?\(|hsla?\(/;
const norm = (s) => s.replace(/\s+/g, ' ').trim().replace(/\s*,\s*/g, ', ');
// token 值对照专用：oxfmt 会折行/插空白/展开前导零，按去空白语义比对（§9 值对照非字面对照）
const tokenNorm = (s) => s.replace(/\s+/g, '').replace(/([(,])\./g, '$10.');

function collectHtml(dir) {
  const out = [];
  for (const name of readdirSync(dir).sort()) {
    if (name.startsWith('_')) continue;
    const full = join(dir, name);
    if (statSync(full).isDirectory()) out.push(...collectHtml(full));
    else if (name.endsWith('.html')) out.push(full);
  }
  return out;
}

// 全部待检声明 = <style> 块 CSS 声明 + 行内 style 属性声明（文本正文中的 #hex 是任务号等数据，不检）
function declarations(src) {
  const decls = [];
  for (const m of src.matchAll(/<style[^>]*>([\s\S]*?)<\/style>/g)) {
    for (const d of m[1].matchAll(/(--[\w-]+|[-\w]+)\s*:\s*([^;{}]+);/g)) {
      decls.push({ prop: d[1], value: d[2] });
    }
  }
  for (const m of src.matchAll(/style="([^"]*)"/g)) {
    for (const d of m[1].split(';')) {
      const i = d.indexOf(':');
      if (i > 0) decls.push({ prop: d.slice(0, i).trim(), value: d.slice(i + 1) });
    }
  }
  return decls;
}

const errors = [];
const notes = [];
let checked = 0;

for (const file of collectHtml(uiRoot)) {
  checked++;
  const rel = file.slice(uiRoot.length + 1);
  const src = readFileSync(file, 'utf8');
  const decls = declarations(src);
  const err = (msg) => errors.push(`${rel}：${msg}`);

  // ① token 块对照（前缀取自首个 `--xx-bg:` 定义）
  const prefix = src.match(/--([\w-]+)-bg\s*:/)?.[1];
  if (!prefix) {
    err('未找到 token 块（--<前缀>-bg 定义缺失）');
  } else {
    const found = {};
    for (const d of decls) {
      if (!d.prop.startsWith(`--${prefix}-`)) continue;
      const suffix = d.prop.slice(`--${prefix}-`.length);
      if (suffix) found[suffix] = tokenNorm(d.value);
    }
    for (const [suffix, want] of Object.entries(TOKEN_TABLE)) {
      if (!(suffix in found)) err(`缺 token --${prefix}-${suffix}`);
      else if (found[suffix] !== tokenNorm(want))
        err(`token --${prefix}-${suffix} 值漂移：${found[suffix]} ≠ ${tokenNorm(want)}`);
    }
  }

  // ② 字号阶 / ③ 圆角档 / ④ fr 轨道 / ⑥ 裸色
  for (const d of decls) {
    if (d.prop === 'font-size') {
      const v = norm(d.value).replace(/!(important)?/, '').trim();
      if (!v.endsWith('px')) continue;
      const size = v.slice(0, -2);
      if (!FONT_LADDER.has(size)) err(`font-size ${v} 不在字号阶 {12,12.5,13,14,16,19}（11 仅限稿面注记）`);
    }
    if (d.prop === 'border-radius') {
      for (const v of norm(d.value).split(' ')) {
        if (v && !RADIUS_SET.has(v)) err(`border-radius ${v} 不在四档 {6,10,12,999}（4 仅限 mono 胶囊）`);
      }
    }
    if (d.prop === 'grid-template-columns') {
      const val = d.value;
      const frs = [...val.matchAll(/(\d*\.?\d+)fr\b/g)].map((m) => parseFloat(m[1]));
      if (frs.length >= 2) {
        const ratio = Math.round((frs[0] / frs[1]) * 1000) / 1000;
        if (ratio !== 1 && ratio !== 1.4)
          err(`grid 比例 ${frs.join(':')} 不在封闭集 {1:1, 7:5}（§5 约束 2）`);
      }
      const bare = val.replace(/minmax\([^)]*\)/g, '');
      if (/fr/.test(bare)) err(`grid 弹性轨 ${norm(val)} 存在未 minmax(0,…) 包裹的 fr（§5 约束 2）`);
    }
    if (!d.prop.startsWith('--') && COLOR_LITERAL.test(d.value) && !d.value.includes('color-mix(')) {
      err(`声明 ${d.prop}: ${norm(d.value)} 含裸色字面量（token 定义外禁 hex/rgb，派生走 color-mix）`);
    }
  }

  // 11px 逐行列出（稿面注记豁免档，人工核：仅限底部状态栏 / 面包屑设施位 / 角色切换钮）
  src.split('\n').forEach((line, i) => {
    if (/font-size:\s*11px/.test(line)) notes.push(`${rel}:${i + 1}`);
  });

  // ⑤ 断点两档 + 桌面端提示
  for (const m of src.matchAll(/@media[^{]*\((?:max-|min-)(?:width)\s*:\s*(\d+)px/g)) {
    if (!BREAKPOINTS.has(m[1])) err(`@media 断点 ${m[1]}px 不在两档 {1279, 1023}（§10）`);
  }
  if (!/请使用桌面端/.test(src)) err('缺 <1024 「请使用桌面端」整页提示（§10）');

  // ⑦ AppShell / 主题机制标记
  for (const part of ['exec', 'design', 'admin']) {
    if (!src.includes(`data-part="${part}"`)) err(`缺 AppShell 全局导航分区 data-part="${part}"（§3）`);
  }
  if (!src.includes('data-navgroup')) err('缺分区分组下拉面板 data-navgroup（§3）');
  for (const t of ['light', 'dark']) {
    if (!src.includes(`html[data-theme="${t}"]`)) err(`缺主题覆写位规则 html[data-theme="${t}"]（§2）`);
  }
  if (!src.includes('dataset.theme')) err('缺主题切换钮逻辑 dataset.theme（§2 预留位同机制）');
  if (!/data-crumb=/.test(src)) err('缺面包屑联动 data-crumb（§3）');
  if (!/data-proto=/.test(src)) err('缺原型·布局型注记 data-proto（§4/§5 逐页登记）');
  if (!/<footer/.test(src)) err('缺底部状态栏 <footer>（§9 稿面注记归位）');
  if (!src.includes('lucide@1.17.0')) err('lucide CDN 未钉 1.17.0（稿面工程体系）');
  if (/prefers-color-scheme|style\.colorScheme/.test(src)) err('禁用 prefers-color-scheme / style.colorScheme（§2 组件层禁主题分支）');
}

if (errors.length) {
  for (const e of errors) console.error(`check-design-ui ✗ ${e}`);
  process.exit(1);
}
console.log(
  `check-design-ui ok：${checked} 份设计稿全部通过（token 对照/字号阶/圆角档/grid 比例/断点两档/零裸色/AppShell 标记）；11px 注记 ${notes.length} 处待人工核`,
);
if (notes.length) console.log('  11px 行号：' + notes.join(', '));
