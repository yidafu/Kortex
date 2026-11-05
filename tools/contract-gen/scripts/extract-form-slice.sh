#!/usr/bin/env bash
# 表单契约一键重提（空脚手架裁定的配套工具）：从原仓 Kortex openapi/design.yaml 提取
# /forms*、/form-widgets* 路径 + schema $ref 闭包切片，覆盖本仓 openapi/{design,common}.yaml。
# 用法：ORIGIN_OPENAPI=/path/to/Kortex/openapi bash tools/contract-gen/scripts/extract-form-slice.sh
# 提取后须人工审阅 diff、跑 pnpm contract:gen + ./gradlew :kortex-api:openApiGenerateDesign 双侧
# 验证，并随提交重钉 contract-baseline tag（提取含真实契约内容的变更对基线是全量替换）。
set -euo pipefail
ORIGIN="${ORIGIN_OPENAPI:-/Users/yidafu/github/Kortex/openapi}"
cd "$(dirname "$0")/../../.."
ruby tools/contract-gen/scripts/extract-form-slice.rb "$ORIGIN" "$PWD/openapi"
pnpm contract:gen
