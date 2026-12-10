// @vitest-environment node
import { projectFiles } from "archunit";
import { fileURLToPath } from "node:url";
import { describe, expect, it, vi } from "vitest";

// 全量并行跑时 archunit 全仓扫描贴 vitest 默认 5s 超时线：本文件整体放宽到 30s
vi.setConfig({ testTimeout: 30_000 });

/**
 * 前端架构守卫（ArchUnitTS × vitest，承原仓 apps/web/src/architecture.test.ts 口径）：
 * 前端红线与包结构约定的可执行断言，
 * 随 vitest → pnpm test → pnpm gate 链为硬门禁。
 *
 * - radix-ui 只允许 packages/ui 消费（业务代码不直接引用 radix-ui，不引入 Radix Themes）
 * - openapi-fetch 只允许 packages/api-client 消费（api-client 是唯一后端契约访问口）
 * - workspace 包依赖方向白名单：api-client / i18n / test-utils 为叶子；form-runtime 渲染内核
 *   不感知设计器/建模；form-designer 在 form-runtime 之上；bpmn 流程画布只依赖 i18n
 * - apps/web 内部分层：lib/components 不得 import 页面组件（页面是顶层，只允许被 routes 引用；
 *   Kortex 数据访问模块与页面同目录〔pages 页目录下 api.ts 惯例〕，故规则面收窄到页面组件——
 *   v1 原文禁整个 /pages/ 导入面，差异见 isPageComponentSpecifier 注）
 * - packages 与 apps/web 内部均无循环依赖
 * - 基础组件单源（2026-12-06 用户裁定）：裸交互元素（button / input / select / textarea / a）、
 *   裸 table、可点击的静态元素只允许出现在 packages/ui 内部——主题安全（UA 面）+ 交互一致性 +
 *   单点演进；页面与域包一律消费 @kortex/ui 原语（Button / IconButton / LinkButton / ListRow /
 *   Checkbox / RadioGroup / Link / Table 族 / RowActions 等），无存量豁免清单。
 *
 * 实现注记（承原仓）：
 * - archunit 主入口的 import 副作用（extendVitestMatchers）要求 vitest globals:true——
 *   apps/web vitest.config 已开启。
 * - pattern 一律用 RegExp + inPath：字符串 inFolder 默认按 `^<str>$` 全锚定匹配，
 *   匹配不到嵌套目录；path 相对 tsconfig.arch.json 所在目录（仓库根），POSIX 形态。
 * - 断言统一走 check() → 违规数组为空即通过（allowEmptyTests 默认 false，主体为空会显式失败，不会空转）。
 * - 基础组件规则扫描非测试 .tsx（测试夹具里的裸元素不在此限）；v1 原文仅禁裸 button，
 *   K2 扩到交互元素全集 + table + 可点击静态元素（v1 的 ListRow / Tabs 交互收编同构）。
 */

const TS_CONFIG = fileURLToPath(new URL("../../../tsconfig.arch.json", import.meta.url));

const UI_SRC = "packages/ui/src/";
const API_CLIENT_SRC = "packages/api-client/src/";

/** import/动态 import/export-from 的模块说明符（含 @kortex 子路径捕获） */
const RE_KORTEX_IMPORT = /(?:from|import)\s*\(?\s*["']@kortex\/([\w-]+)/g;
const RE_RADIX_IMPORT = /(?:from|import)\s*\(?\s*["'](?:radix-ui|@radix-ui\/[^"']*)["']/;
const RE_OPENAPI_FETCH_IMPORT = /(?:from|import)\s*\(?\s*["']openapi-fetch["']/;

/** 裸交互元素（JSX 开标签；<audio 等前缀同名标签不误伤——标签名后须紧跟空白 / > / / / {） */
const RE_RAW_INTERACTIVE = /<(?:button|input|select|textarea|a)(?=[\s/>{}])/;
/** 裸表格 */
const RE_RAW_TABLE = /<table(?=[\s/>{}])/;

/**
 * 不承载交互的静态元素：挂 onClick / onKeyDown 即违规（键盘不可达 + 无焦点环 + 交互形态各处手搓）。
 * 可点击行 / 可选卡片走 ListRow，表格行走 Table 族 Tr，行内操作包裹走 RowActions。
 */
const STATIC_TAGS = new Set([
  "div",
  "span",
  "p",
  "ul",
  "ol",
  "li",
  "dl",
  "dt",
  "dd",
  "table",
  "thead",
  "tbody",
  "tfoot",
  "tr",
  "td",
  "th",
  "section",
  "article",
  "header",
  "footer",
  "main",
  "aside",
  "nav",
  "label",
  "form",
  "fieldset",
  "legend",
  "h1",
  "h2",
  "h3",
  "h4",
  "h5",
  "h6",
  "strong",
  "em",
  "b",
  "i",
  "small",
  "figure",
  "figcaption",
]);

/**
 * 扫描 JSX 开标签，返回挂了 onClick / onKeyDown 的静态元素所在行号。
 * 开标签终点按花括号深度与引号配平识别（属性值内的 `=>` / `>` / 字符串不截断）。
 */
function staticElementsWithHandlers(content: string): number[] {
  const lines: number[] = [];
  const openTag = /<([a-z][a-z0-9]*)/g;
  let match: RegExpExecArray | null;
  while ((match = openTag.exec(content)) !== null) {
    const tag = match[1] ?? "";
    if (!STATIC_TAGS.has(tag)) continue;
    let i = openTag.lastIndex;
    let depth = 0;
    let quote: string | null = null;
    let body = "";
    while (i < content.length) {
      const char = content[i] ?? "";
      if (quote !== null) {
        if (char === "\\") {
          i += 2;
          continue;
        }
        if (char === quote) quote = null;
      } else if (char === '"' || char === "'" || char === "`") {
        quote = char;
      } else if (char === "{") {
        depth += 1;
      } else if (char === "}") {
        depth -= 1;
      } else if (char === ">" && depth === 0) {
        break;
      } else if (char === "/" && content[i + 1] === ">" && depth === 0) {
        break;
      }
      body += char;
      i += 1;
    }
    if (/\bon(?:Click|KeyDown)=/.test(body)) {
      lines.push(content.slice(0, match.index).split("\n").length);
    }
  }
  return lines;
}

/**
 * apps/web/src/{lib,components} 不得 import 页面组件。
 * Kortex 惯例：数据/支撑模块与页面同目录（pages 页目录下 api.ts、api-types.ts、jump.ts 等），
 * 上层消费这些模块合法；被禁的是「页面组件」引用面——
 * - 「xxx-page」结尾（页面组件文件命名定式）
 * - 「index」结尾与目录直引 `pages/<dir>`（解析到 index.tsx 路由组件）
 * v1 原文按 `\/pages\//` 一刀切（其数据层在 lib/，pages/ 纯页面），Kortex 按既成惯例收窄。
 */
const RE_PAGES_IMPORT = /(?:from|import)\s*\(?\s*["']([^"']*\/pages\/[^"']*)["']/g;

function isPageComponentSpecifier(specifier: string): boolean {
  const tail = specifier.split("/").pop() ?? "";
  if (tail.endsWith("-page")) return true;
  if (tail === "index") return true;
  // 目录直引（如 "../pages/messages"）解析到该页目录的 index.tsx 路由组件
  return /^pages\/[a-z0-9-]+$/.test(specifier.split("/").slice(-2).join("/"));
}

const WEB_LOWER_LAYER = /apps\/web\/src\/(?:lib|components)\//;

/** 基础组件规则的扫描面：非测试 .tsx（测试夹具与 stories 不在此限） */
const COMPONENT_SOURCES = /\.tsx$/;

function isComponentSource(path: string): boolean {
  return COMPONENT_SOURCES.test(path) && !path.includes(".test.");
}

function notInUi(path: string): boolean {
  return !path.includes(UI_SRC);
}

/**
 * workspace 包依赖方向白名单（package.json workspace 依赖的运行期投射）：
 * 各包 @kortex/* 依赖声明（dependencies）∪ test-utils（测试装桩经 devDependencies，
 * 内容扫描含 *.test.* 文件）。新包必须在此登记，防止白名单外静默逃逸。
 */
const PACKAGE_DEPENDS_ON: Record<string, readonly string[]> = {
  // api-client：契约访问单门（openapi-fetch 唯一消费位），叶子
  "api-client": [],
  // i18n：文案基线，叶子
  i18n: [],
  // test-utils：测试装桩（stubFetch / setup），叶子
  "test-utils": [],
  // ui：视觉基线组件（radix-ui 唯一消费位；基础组件单源 owner）
  ui: ["test-utils"],
  // form-runtime：渲染内核，不感知设计器/建模（渲染器与设计器分层红线）；
  // 2026-12-06 起直接消费 ui 基线组件（基础组件单源裁定，headless 零视觉依赖口径退役）
  "form-runtime": ["api-client", "i18n", "test-utils", "ui"],
  // form-designer：设计器在渲染内核之上
  "form-designer": ["api-client", "form-runtime", "i18n", "ui", "test-utils"],
  // bpmn：流程画布（bpmn-js 只在此包；apps/web 经惰性 chunk 消费，不进首包）
  bpmn: ["i18n", "test-utils"],
  // flow-canvas：流程画布面板 + 属性轨（bpmn 之上、ui 基线下；后端经宿主注入端口，不依赖 api-client/查询缓存）
  "flow-canvas": ["bpmn", "i18n", "ui", "test-utils"],
  // table-designer：建表草稿表单 + DDL 预览（ui/i18n 基线下；宿主注入 TableDesignerApi 端口，
  // 不依赖 api-client / 查询缓存 / 路由）。form-designer 仅 *.test.ts 的保留字锚定，生产不得引用。
  "table-designer": ["form-designer", "i18n", "ui", "test-utils"],
};

function workspacePkgOf(path: string): string | undefined {
  return /packages\/([^/]+)\//.exec(path)?.[1];
}

function formatViolations(violations: readonly unknown[]): string[] {
  return violations.map((v) => {
    const { message, fileInfo } = v as { message?: string; fileInfo?: { path?: string } };
    return message && fileInfo ? `${fileInfo.path}: ${message}` : JSON.stringify(v);
  });
}

describe("前端架构守卫（ArchUnitTS）", () => {
  it("radix-ui 只允许 packages/ui 消费", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/./)
      .should()
      .adhereTo(
        (f) => !RE_RADIX_IMPORT.test(f.content) || f.path.includes(UI_SRC),
        "radix-ui 只允许 packages/ui 消费（业务代码不直接引用 radix-ui，不引入 Radix Themes）",
      )
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("openapi-fetch 只允许 packages/api-client 消费", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/./)
      .should()
      .adhereTo(
        (f) => !RE_OPENAPI_FETCH_IMPORT.test(f.content) || f.path.includes(API_CLIENT_SRC),
        "openapi-fetch 只允许 packages/api-client 消费（api-client 是唯一后端契约访问口）",
      )
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("workspace 包依赖方向符合白名单", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/packages\/[^/]+\/src\//)
      .should()
      .adhereTo((f) => {
        const pkg = workspacePkgOf(f.path);
        const allow = pkg ? PACKAGE_DEPENDS_ON[pkg] : undefined;
        if (!pkg || !allow) return false; // 新包必须登记依赖方向，防止白名单外静默逃逸
        for (const m of f.content.matchAll(RE_KORTEX_IMPORT)) {
          if (!allow.includes(m[1] ?? "")) return false;
        }
        return true;
      }, "跨包依赖方向不在白名单（含未登记的新包）；白名单见 PACKAGE_DEPENDS_ON")
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("apps/web 下层（lib/components）不得 import 页面组件", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(WEB_LOWER_LAYER)
      .should()
      .adhereTo((f) => {
        for (const m of f.content.matchAll(RE_PAGES_IMPORT)) {
          if (isPageComponentSpecifier(m[1] ?? "")) return false;
        }
        return true;
      }, "lib/components 不得 import 页面组件（*-page / index / 目录直引；页面是顶层，只允许被 routes.tsx 引用）；pages/ 下数据与支撑模块（api.ts 等）不在此限")
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("裸交互元素只允许 packages/ui 内部（基础组件单源）", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/./)
      .should()
      .adhereTo(
        (f) =>
          !isComponentSource(f.path) || !notInUi(f.path) || !RE_RAW_INTERACTIVE.test(f.content),
        "裸 <button> / <input> / <select> / <textarea> / <a> 禁止（基础组件统一走 @kortex/ui：Button / IconButton / LinkButton / ListRow / Checkbox / RadioGroup / Input / Textarea / Select / Link；封装内裸元素只允许 packages/ui 内部）",
      )
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("裸 table 只允许 packages/ui 内部（基础组件单源）", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/./)
      .should()
      .adhereTo(
        (f) => !isComponentSource(f.path) || !notInUi(f.path) || !RE_RAW_TABLE.test(f.content),
        "裸 <table> 禁止（表格统一走 @kortex/ui：列驱动用 DataTable，自定义单元格用 Table / THead / TBody / Tr / Th / Td；封装内裸元素只允许 packages/ui 内部）",
      )
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("可点击的静态元素只允许 packages/ui 内部（基础组件单源）", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/./)
      .should()
      .adhereTo(
        (f) =>
          !isComponentSource(f.path) ||
          !notInUi(f.path) ||
          staticElementsWithHandlers(f.content).length === 0,
        "静态元素（div / span / tr / td 等）不得挂 onClick / onKeyDown（键盘不可达 + 无焦点环）：可选行 / 可点卡片走 ListRow，表格行走 Table 族 Tr，行内操作包裹走 RowActions，动作走 Button / IconButton / LinkButton",
      )
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("workspace 包无循环依赖", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/packages\/[^/]+\/src\//)
      .should()
      .haveNoCycles()
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });

  it("apps/web 内部无循环依赖", async () => {
    const violations = await projectFiles(TS_CONFIG)
      .inPath(/apps\/web\/src\//)
      .should()
      .haveNoCycles()
      .check();
    expect(formatViolations(violations)).toEqual([]);
  });
});
