package dev.yidafu.kortex.intake.api

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 接入集成域错误码（核心设计 §2-8 段位纪律）：4014x 验签段 + 41302 + 40445/40944 凭证段 =
 * 原仓 extension 段位原值承接（ExtensionErrorCodes.kt:45-56——数值与 messageKey 不变，保对接方
 * 错误处理兼容）；**本域零新增码值**，全部既有段位映射（错误码占用表 2026-11-13 已逐行核对一致）。
 *
 * common 段复用（不在本对象重复声明，直接消费 [dev.yidafu.kortex.common.api.ErrorCodes]）：
 * - 40903 IDEMPOTENCY_DIGEST_MISMATCH（幂等键冲突——同键异摘要 / PROCESSING 5s 超时）
 * - 42202 IDEMPOTENCY_KEY_MISSING（缺幂等键——DOCUMENT_CREATE/DOCUMENT_UPDATE 必填面）
 * - 42201 VALIDATION_FAILED（签发校验 / 防爬过滤全缺 / 映射失败）
 * - 40401 NOT_FOUND（表单域透传——formKey 无已发布快照 / businessKey 无单）
 * - 50001 INTERNAL_ERROR（验签链未预期异常兜底 / 幂等快照损坏）
 *
 * 承载偏离注记：common ErrorCodes 同值 AK_* 常量（40140-40143/41302 暂收平台段）为切片 A 先行批
 * 遗留，随 common 旧 idempotency 包物理迁移的集线批一并退役——退役前以本对象为域内单源。
 */

/** 接入集成域段位（验签 4014x + 载荷 413x + 凭证 404/409 段；零新增码值） */
object IntakeErrorCodes {
    /** AK 鉴权头缺失（X-Kortex-Access-Key / X-Kortex-Timestamp / X-Kortex-Signature 任一缺或 blank）——验签判定序① */
    val AK_HEADER_MISSING = ErrorCode(40140, "OPEN_AUTH_HEADER_MISSING")

    /** AK 无效或已失效（不存在 / DISABLED / REVOKED 三态同码不区分——不给探测面喂信息）——判定序④⑤ */
    val AK_KEY_INVALID = ErrorCode(40141, "OPEN_AUTH_KEY_INVALID")

    /** AK 签名不匹配（HMAC-SHA256 重算常数时间比对失败；客户端大写签名同判——不归一大小写）——判定序⑥ */
    val AK_SIGNATURE_INVALID = ErrorCode(40142, "OPEN_AUTH_SIGNATURE_INVALID")

    /** AK 时间戳非数值或超防重放漂移窗（缺省 ±300s 双侧对称）——判定序②③ */
    val AK_TIMESTAMP_DRIFT = ErrorCode(40143, "OPEN_AUTH_TIMESTAMP_EXPIRED")

    /** 请求体超大小上限（验签前读体双闸：Content-Length 头预检 + 累计字节截断；缺省 2MB） */
    val AK_PAYLOAD_TOO_LARGE = ErrorCode(41302, "OPEN_AUTH_PAYLOAD_TOO_LARGE")

    /** 凭证不存在（管理面 40445） */
    val CREDENTIAL_NOT_FOUND = ErrorCode(40445, "OPEN_CREDENTIAL_NOT_FOUND")

    /** 凭证状态机不允许该迁移（REVOKED 终态零出边；CAS 竞态 0 行同码 40944） */
    val CREDENTIAL_STATE_CONFLICT = ErrorCode(40944, "OPEN_CREDENTIAL_STATE_CONFLICT")
}
