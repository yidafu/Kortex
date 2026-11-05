package dev.yidafu.kortex.common.json

import kotlinx.serialization.json.Json

/**
 * 全仓统一 JSON 单例（2026-11-05 裁定）：HTTP 入口与 JSONB 列解码共用同一配置。
 * - `ignoreUnknownKeys=true` 必开：kotlinx 默认未知键**抛错**（与 Jackson 宽松默认方向相反），
 *   spec 演进容错依赖此开关——缺了会在加字段变更后运行时炸（AGENTS.md 环境坑）
 * - `explicitNulls=false`：nullable 字段 null 不落线格式，对齐 OpenAPI optional 语义
 * - `encodeDefaults=false`（kotlinx 默认显式声明）：DTO 默认值 ↔ OpenAPI optional 的语义映射
 *   进契约样例回归，oasdiff 放行的加字段变更不得在运行时炸
 */
object KJson {
    val default: Json =
        Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = false
        }
}
