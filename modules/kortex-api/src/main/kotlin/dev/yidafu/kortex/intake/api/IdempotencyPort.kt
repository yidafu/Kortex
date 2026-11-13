package dev.yidafu.kortex.intake.api

import dev.yidafu.kortex.common.crypto.CryptoBox

/*
 * 幂等底座端口契约（接入集成域核心设计 §2-4-3 契约全文——kortex-api 手写契约包 intake.api；
 * 实现落 kortex-intake core/idempotency/IdempotencyPortImpl，表单域创建/更新步序经此消费——
 * 模块解耦裁定跨域走契约接口）。
 *
 * 切片 A 承载偏离注记（表单域核心设计 §2-4）：底座先行批曾暂承载 kortex-common
 * （common.idempotency.IdempotencyPort + IdempotencyService）——本包为 I2 收编后的域内契约
 * 正身；common 旧包的物理迁移由集线批统一执行，迁移前两契约并存、物理表同源（kx_idempotency_record）。
 */

/** 幂等键作用域 = 操作类别（值域换轨 R1：原 PROCESS_START/TASK_SUBMIT → DOCUMENT_CREATE/DOCUMENT_UPDATE；scope 用于必填强制判定与治理统计） */
enum class IdempotencyScope { DOCUMENT_CREATE, DOCUMENT_UPDATE, GENERIC }

/** begin 判定三结果型（§2-4-2 判定语义） */
sealed interface IdempotencyBegin {
    /** 首次执行：调用方完成业务后必须 complete 回写快照（业务回滚 abandon 放行重试） */
    data class FirstTime(
        val recordId: String,
    ) : IdempotencyBegin

    /** 同键同 actor 命中：直接返回首次响应快照原文 + httpStatus，业务动作不重入（消费方按自身返回型反序列化；损坏 = 50001） */
    data class Replay(
        val responseSnapshot: String,
        val httpStatus: Int,
    ) : IdempotencyBegin

    /** 同键同 actor 但请求摘要不同（或 PROCESSING 5s 轮询超时）→ 40903 */
    data object Conflict : IdempotencyBegin
}

/**
 * 幂等底座端口（(idem_key, actor_id) 复合唯一——幂等命中绑定操作人，同键跨 actor 不回放他人快照）：
 * begin/complete/abandon 三短事务一律独立于业务事务（实现侧 REQUIRES_NEW——begin 撞唯一约束走
 * 冲突支路时外层业务事务不得被失败 INSERT 中止，§2-4-2 事务口径）。
 */
interface IdempotencyPort {
    /** 幂等开始：INSERT PROCESSING → FirstTime；唯一冲突 → 判定支路（异摘要 Conflict / DONE 回放 Replay / PROCESSING 短轮询超时 Conflict / 行消失重插 FirstTime） */
    fun begin(
        idemKey: String,
        actorId: String,
        scope: IdempotencyScope,
        requestHash: String,
    ): IdempotencyBegin

    /** 业务事务提交后回写首次响应快照（DONE + httpStatus） */
    fun complete(
        recordId: String,
        responseSnapshot: String,
        httpStatus: Int,
    )

    /** 业务失败：放弃本次记录（删行放行同键重试）；自身失败仅 warn 不回滚调用方 */
    fun abandon(recordId: String)

    companion object {
        /**
         * 请求摘要：SHA-256(method + "\n" + path + "\n" + canonicalBody)。
         *
         * canonicalBody 两层口径（§2-4-2）：HTTP 面 = 全 body 流式 SHA-256 hex（摘要过滤器
         * HashingRequestWrapper 逐字节喂哈希——摘要相等蕴含整个 body 相等）；服务/管道面 =
         * 自构造规范化串（method/path 为语义标记串，canonicalBody = 提交集 KJson 规范化序列化）。
         */
        fun requestHash(
            method: String,
            path: String,
            canonicalBody: String,
        ): String = CryptoBox.sha256Hex("$method\n$path\n$canonicalBody".toByteArray(Charsets.UTF_8))
    }
}

/**
 * 幂等切面标注（§2-4-3 消费矩阵——凭证管理端点族 GENERIC 建议携带；/open/form-data 与
 * /intake/push 的创建幂等不挂切面：判定单点在表单域步序）。切面实现在 kortex-intake
 * core/idempotency/IdempotencyAspect（order = HIGHEST_PRECEDENCE + 10，位于事务拦截器之外）。
 */
@MustBeDocumented
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Idempotent(
    val scope: IdempotencyScope,
)
