// mermaid 语法门禁：扫描 ../docs/**/*.md 全部 ```mermaid 围栏块，逐块 mermaid.parse。
// 与 check-sidebar 同纪律：漏配即非零退出（门禁是退出码语义）。docs:dev / docs:build 前置运行。
// 无头解析 = jsdom 供 DOM 全局（Node ≥21 自带 navigator getter，须 defineProperty 覆盖）。

import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { JSDOM } from 'jsdom';

const docsRoot = join(fileURLToPath(new URL('.', import.meta.url)), '..', '..', 'docs');

const dom = new JSDOM('<!DOCTYPE html><html><body></body></html>');
globalThis.window = dom.window;
globalThis.document = dom.window.document;
Object.defineProperty(globalThis, 'navigator', {
  value: dom.window.navigator,
  configurable: true,
});

const { default: mermaid } = await import('mermaid');
mermaid.initialize({ startOnLoad: false });

function* walkMarkdown(dir) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, entry.name);
    if (entry.isDirectory()) yield* walkMarkdown(p);
    else if (entry.name.endsWith('.md')) yield p;
  }
}

const failures = [];
let blockCount = 0;

for (const file of walkMarkdown(docsRoot)) {
  const lines = readFileSync(file, 'utf8').split('\n');
  let inBlock = false;
  let start = 0;
  let buf = [];
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].startsWith('```')) {
      if (inBlock) {
        inBlock = false;
        blockCount++;
        const code = buf.join('\n');
        const rel = relative(docsRoot, file);
        try {
          await mermaid.parse(code);
        } catch (e) {
          failures.push(`${rel}:mermaid@L${start} — ${String(e.message ?? e).split('\n')[0]}`);
        }
        buf = [];
      } else if (lines[i].trim() === '```mermaid') {
        inBlock = true;
        start = i + 2; // 围栏行是第 i+1 行，内容从 i+2 行起
        buf = [];
      }
      continue;
    }
    if (inBlock) buf.push(lines[i]);
  }
  if (inBlock) failures.push(`${relative(docsRoot, file)}:L${start} — mermaid 围栏未闭合`);
}

if (failures.length > 0) {
  console.error(`check-mermaid：${failures.length}/${blockCount} 块解析失败`);
  for (const f of failures) console.error(`  ✗ ${f}`);
  process.exit(1);
}
console.log(`check-mermaid：${blockCount} 块全部解析通过`);
