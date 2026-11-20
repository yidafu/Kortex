#!/usr/bin/env bash
# 契约破坏性变更门禁（CI 三道门禁之二，承原仓口径）：oasdiff breaking 对比基线 git ref 与工作区 spec。
# 基线 = 具名 tag「contract-baseline」（git init 首提交即打）；有意收紧导致门禁红时随该变更一并推进
# tag：git tag -f contract-baseline <commit> && git push -f origin contract-baseline，
# 不让红积压在门禁上；CONTRACT_BASE_REF 可临时覆盖为任意 ref。
# --fail-on ERR：响应/参数删除、类型改义等破坏性变更即红；WARN 级（如新增必填）放行由评审裁量。
# oasdiff 走 PATH 二进制（brew install oasdiff / go install github.com/oasdiff/oasdiff@latest）——
# npm 包 oasdiff 已废为 security 占位，禁用。
# 注：变量一律 ${} 花括号——macOS 自带 bash 3.2 在 $VAR 紧邻多字节字符时会把续字节吞进变量名。
set -euo pipefail
if [ -n "${CONTRACT_BASE_REF:-}" ]; then
  BASE="${CONTRACT_BASE_REF}"
elif git cat-file -e "refs/tags/contract-baseline" 2>/dev/null; then
  BASE="contract-baseline"
else
  BASE="main"
fi
command -v oasdiff >/dev/null 2>&1 || {
  echo "oasdiff 未安装：brew install oasdiff（npm 包已废为 security 占位，勿用）" >&2
  exit 1
}
cd "$(dirname "$0")/../../.."
domains=(design common runtime dispatch audit intake workforce sla message)
status=0
for domain in "${domains[@]}"; do
  if ! git cat-file -e "${BASE}:openapi/${domain}.yaml" 2>/dev/null; then
    echo "[${domain}] baseline ${BASE} has no openapi/${domain}.yaml (new file, skip)"
    continue
  fi
  if out="$(oasdiff breaking --fail-on ERR "${BASE}:openapi/${domain}.yaml" "openapi/${domain}.yaml")"; then
    if [ -n "$out" ] && [ "$out" != "No changes detected" ]; then
      echo "[${domain}] non-blocking hints:"
      echo "$out"
    fi
  else
    status=1
    echo "[${domain}] BREAKING changes vs ${BASE}:"
    echo "$out"
  fi
done
if [ "${status}" -ne 0 ]; then
  echo "contract breaking-change gate FAILED (baseline ${BASE})" >&2
  exit 1
fi
echo "contract breaking-change gate passed (baseline ${BASE}, ${#domains[@]} files)"
