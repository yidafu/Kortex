#!/usr/bin/env bash
# 契约类型生成（spec-first 消费方式）：openapi/{design,runtime,dispatch,audit,intake,workforce,sla}.yaml →
# packages/api-client/src/gen/{design,runtime,dispatch}.d.ts（多域，R8 聚合面与运行态/分派域契约增补后扩域）。
# 生成物入库（PR diff 可审，contract:check 为 diff 门禁）；openapi-typescript 内部经
# @redocly/openapi-core validate+bundle，外部 $ref（→ common.yaml）随 bundle 内联——
# 本脚本同时充当 spec 校验门禁（spec 非法即生成失败）。
# --empty-objects-unknown：自由形态对象在 spec 里写裸 `type: object`（不写 additionalProperties: true），
# openapi-typescript 默认把无属性对象出成 Record<string, never>，开此开关出 Record<string, unknown>
# （与 OAS 自由对象语义一致，承原仓口径）。
# 后端侧生成不走本脚本：kortex-api 模块 openApiGenerate* Gradle 任务（openapi-generator，
# 生成物不入库每构建再生成）。
# openapi-typescript 依赖经典 ts.factory API（TS 5.9 口径），与工作区 TS 7 不兼容——
# 根 package.json devDep typescript 钉 5.9.3 供其 peer 解析；各包自持 typescript ^7.0.2（双轨，AGENTS.md）。
set -euo pipefail
cd "$(dirname "$0")/../../.."
OUT=packages/api-client/src/gen
mkdir -p "$OUT"
for domain in design runtime dispatch audit intake workforce sla message; do
  pnpm exec openapi-typescript "openapi/${domain}.yaml" --output "${OUT}/${domain}.d.ts" --empty-objects-unknown
done
