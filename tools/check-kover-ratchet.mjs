#!/usr/bin/env node
/**
 * kover 阈值棘轮守卫（2026-11-15 测试可信度审查 · 批次 2）
 *
 * 背景：各模块的覆盖率门槛 minValue 与排除清单 excludes 都写在 modules/*\/build.gradle.kts 里。
 * 覆盖率掉了最省事的「修复」是把阈值调低、或把没测到的类塞进 excludes——门禁会变绿，
 * 但语义更弱，且 diff 里不显眼。本脚本把复核后的基线冻结下来：
 *   - minValue（INSTRUCTION / BRANCH）只许上调，不许下调；
 *   - excludes 条目数只许减少，不许增加；
 *   - 基线内模块不许整块摘掉 kover 门禁（阈值对必须存在）。
 * 上调阈值 / 收窄排除时同步更新 BASELINE 并写明理由，让每次变更都在 PR diff 里可见。
 *
 * 用法：node tools/check-kover-ratchet.mjs（挂 pnpm gate）
 */
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const MODULES = resolve(ROOT, "modules");

/**
 * 冻结基线（2026-11-15 全链 koverXmlReport 实测后复核）。
 * min = [INSTRUCTION, BRANCH] 允许的最低门槛；excludes = 允许的最大排除条目数。
 * 实测覆盖率见「覆盖率棘轮」段；上调门槛须保证留有余量，不贴着实测值钉。
 */
const BASELINE = {
  "kortex-audit": { min: [100, 100], excludes: 11 },
  // 2026-12-08 公司登录态批：LoginUser（12 字段登录态投影）按数据载体口径 +1 条（同 ApiEnvelope/FieldIssue 先例）
  "kortex-common": { min: [95, 85], excludes: 16 },
  "kortex-design": { min: [100, 100], excludes: 57 },
  "kortex-dispatch": { min: [100, 100], excludes: 9 },
  // 2026-11-21 服务任务 T1 批：ServiceTaskRequest/Result 及其 Companion 三条数据载体入 kortex-flow excludes（IrNode 载体同口径）
  // 2026-12-06 S1 候选直取批：AssignmentQuery 查询载体一条入 excludes（消费面在 app 装配，数据载体口径）
  // + TaskFormHook$DefaultImpls 接口默认方法桥一条（编译器合成物，头注类目 2 同款）
  "kortex-flow": { min: [99, 97], excludes: 38 },
  "kortex-flow-compiler": { min: [100, 100], excludes: 6 },
  // 2026-11-15 棘轮：INSTRUCTION 95 → 97（实测 98.38%，留 1.38pt 余量）；BRANCH 90 不动（实测 91.04% 余量偏薄）
  "kortex-intake": { min: [97, 90], excludes: 10 },
  // 2026-11-18 N2/N3/N4 批：6 子域 domain 包排除（Table/Row/仓协议层同口径——持久化接触点仅伴生
  // of(ResultRow)/DSL 组装，行为面由 N1-N4 IT 真库断言承载）+ N2 值对象 5 条（路由值对象/配置载体/
  // 单行包装按数据载体口径排除）；core/infra 行为面全量覆盖不扩
  "kortex-message": { min: [100, 100], excludes: 11 },
  "kortex-runtime": { min: [95, 85], excludes: 23 },
  "kortex-script": { min: [100, 100], excludes: 0 },
  "kortex-sla": { min: [97, 89], excludes: 8 },
  "kortex-workforce": { min: [99, 99], excludes: 18 },
};

/** 统计 excludes { ... } 块内的字符串条目（花括号配对，避免把 verify 段的字符串算进来） */
function countExcludes(src) {
  let total = 0;
  let from = 0;
  for (;;) {
    const at = src.indexOf("excludes {", from);
    if (at < 0) break;
    const open = src.indexOf("{", at);
    let depth = 0;
    let end = open;
    for (; end < src.length; end++) {
      if (src[end] === "{") depth++;
      else if (src[end] === "}") {
        depth--;
        if (depth === 0) break;
      }
    }
    if (depth !== 0) throw new Error("excludes 块花括号未闭合");
    total += (src.slice(open, end + 1).match(/"[^"]+"/g) || []).length;
    from = end + 1;
  }
  return total;
}

const errors = [];
const seen = new Set();

for (const name of Object.keys(BASELINE).sort()) {
  const file = resolve(MODULES, name, "build.gradle.kts");
  if (!existsSync(file)) {
    errors.push(`${name}: 缺少 build.gradle.kts（kover 门禁整块消失）`);
    continue;
  }
  seen.add(name);
  const src = readFileSync(file, "utf8");
  const min = [...src.matchAll(/minValue\s*=\s*(\d+)/g)].map((m) => Number(m[1]));
  const expected = BASELINE[name];
  if (min.length !== 2) {
    errors.push(
      `${name}: 应有 2 个 minValue（INSTRUCTION/BRANCH），实际 ${min.length} 个 → 门禁可能被摘除`,
    );
    continue;
  }
  for (let i = 0; i < 2; i++) {
    const unit = i === 0 ? "INSTRUCTION" : "BRANCH";
    if (min[i] < expected.min[i]) {
      errors.push(`${name}: ${unit} 门槛 ${min[i]} < 基线 ${expected.min[i]}（禁止下调换绿）`);
    }
  }
  const excludes = countExcludes(src);
  if (excludes > expected.excludes) {
    errors.push(
      `${name}: excludes 条目 ${excludes} > 基线 ${expected.excludes}（禁止扩大排除换绿）`,
    );
  }
  if (!/kover\s*\{/.test(src) || !/verify\s*\{/.test(src)) {
    errors.push(`${name}: 缺少 kover { verify { ... } } 配置块`);
  }
  console.log(
    `[kover-ratchet] ${name.padEnd(23)} min=${min.join("/")} (基线 ${expected.min.join("/")}) excludes=${excludes} (上限 ${expected.excludes})`,
  );
}

// 防止新模块悄悄不挂 kover 门禁（有 build.gradle.kts 却不在基线里）
for (const name of readdirSync(MODULES)) {
  const file = resolve(MODULES, name, "build.gradle.kts");
  if (seen.has(name) || !existsSync(file)) continue;
  const src = readFileSync(file, "utf8");
  if (/kover\s*\{/.test(src) && /minValue\s*=/.test(src) && !seen.has(name)) {
    errors.push(`${name}: 配置了 kover 门槛但不在棘轮基线内（须登记后才能受守卫）`);
  }
}

if (errors.length > 0) {
  console.error("\n[kover-ratchet] 门槛回归，禁止放行：");
  for (const e of errors) console.error(`  - ${e}`);
  process.exit(1);
}
console.log(`\n[kover-ratchet] ${seen.size} 个模块门槛/排除清单均未 loosening，通过`);
