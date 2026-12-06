#!/usr/bin/env bash
# codopsy-ts 全工作区质量评估（承原仓 tools/codopsy/analyze.sh 口径，2026-12-06 引入）：
# 评估用、不拦 check——pnpm codopsy 逐包 analyze，圈复杂度/规则/热点原始 JSON 落
# build/reports/codopsy/（gitignored）。工具无 exclude 配置且 packages/api-client/src/gen
# 为入库生成物——剔除放在聚合侧（读 JSON 按 /gen/ 路径过滤），不改 .gitignore 也不手删报告
set -euo pipefail
repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
out_dir="$repo_root/build/reports/codopsy"
mkdir -p "$out_dir"

targets=(
  apps/web/src
  packages/api-client/src
  packages/bpmn/src
  packages/form-designer/src
  packages/form-runtime/src
  packages/i18n/src
  packages/ui/src
)

for target in "${targets[@]}"; do
  [ -d "$repo_root/$target" ] || continue
  name="${target//\//-}"
  echo "== codopsy-ts: $target =="
  (cd "$repo_root" && pnpm exec codopsy-ts analyze "$target" -f json -q -o "$out_dir/$name.json")
done

echo "reports -> $out_dir"
