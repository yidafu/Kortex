package dev.yidafu.kortex.sla.policy.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.policy.domain.repository.SlaPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.table.SlaPolicyRow
import java.sql.SQLException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 策略资产服务（SlaPolicyService.kt:34-269 行为锚）：CRUD + 启停（PUT enabled 携带，
 * 先读后 CAS）、乐观锁 CAS（0 行 40994）、键冲突 40993（服务层先查 + UQ 兜底）、口径校验
 * SlaSpecValidator 分侧值域、resolveEnabled 停用/缺位 = null 无 SLA 退化。
 * 内容变更实时生效（不进版本三元组）；删除 = 物理删（在途绑定退化为无 SLA 行为，引用不回溯改写）。
 */
@Service
class SlaPolicyService(
    private val repository: SlaPolicyRepository,
) {
    @Transactional(rollbackFor = [Exception::class])
    fun create(cmd: SlaPolicyUpsertCommand): SlaPolicyRow {
        val normalized = SlaSpecValidator.normalized(cmd)
        if (repository.findByKey(normalized.slaKey) != null) {
            throw KortexException(SlaErrorCodes.SLA_POLICY_KEY_CONFLICT, "sla_key 已存在：${normalized.slaKey}")
        }
        return insertOf(normalized)
    }

    @Transactional(rollbackFor = [Exception::class])
    fun get(slaKey: String): SlaPolicyRow =
        repository.findByKey(slaKey)
            ?: throw KortexException(SlaErrorCodes.SLA_POLICY_NOT_FOUND, "SLA 策略不存在：$slaKey")

    @Transactional(rollbackFor = [Exception::class])
    fun listAll(): List<SlaPolicyRow> = repository.findAll()

    /** 停用/缺位 = null 无 SLA 退化（宽容退化面——绑定引用侧由发布校验负责键存在性）*/
    @Transactional(rollbackFor = [Exception::class])
    fun resolveEnabled(slaKey: String): SlaPolicyRow? = repository.findByKey(slaKey)?.takeIf { it.enabled }

    @Transactional(rollbackFor = [Exception::class])
    fun update(
        pathSlaKey: String,
        cmd: SlaPolicyUpsertCommand,
    ): SlaPolicyRow {
        if (cmd.slaKey != pathSlaKey) {
            throw KortexException(UNPROCESSABLE, "载荷 slaKey 与路径不一致（sla_key 创建后不可改）")
        }
        val expectedVersion =
            cmd.version
                ?: throw KortexException(UNPROCESSABLE, "更新须携带乐观锁 version")
        val normalized = SlaSpecValidator.normalized(cmd)
        val existing = get(normalized.slaKey)
        val updated =
            repository.update(
                id = existing.id,
                expectedVersion = expectedVersion,
                name = normalized.name,
                enabled = normalized.enabled,
                tto = normalized.tto,
                ttr = normalized.ttr,
                calendarKey = normalized.calendarKey,
                pause = normalized.pause,
                ttoBreachAction = normalized.ttoBreachAction,
                escalationKey = normalized.escalationKey,
                description = normalized.description,
                actor = actorKey(),
            )
        return updated ?: throw KortexException(SlaErrorCodes.SLA_POLICY_VERSION_CONFLICT, "策略已被他人修改，请刷新重试")
    }

    @Transactional(rollbackFor = [Exception::class])
    fun delete(
        slaKey: String,
        version: Long,
    ): SlaPolicyRow {
        val existing = get(slaKey)
        val deleted = repository.delete(existing.id, version)
        if (deleted == 0) {
            throw KortexException(SlaErrorCodes.SLA_POLICY_VERSION_CONFLICT, "策略已被他人修改，删除未生效")
        }
        return existing
    }

    /** 插入 + UQ 兜底（并发同键二建：服务层先查与插入间隙由 uk_sla_policy_key 收口 → 40993） */
    private fun insertOf(normalized: SlaPolicyUpsertCommand): SlaPolicyRow =
        try {
            repository.insert(
                slaKey = normalized.slaKey,
                name = normalized.name,
                enabled = normalized.enabled,
                tto = normalized.tto,
                ttr = normalized.ttr,
                calendarKey = normalized.calendarKey,
                pause = normalized.pause,
                ttoBreachAction = normalized.ttoBreachAction,
                escalationKey = normalized.escalationKey,
                description = normalized.description,
                actor = actorKey(),
            )
            repository.findByKey(normalized.slaKey)
                ?: error("策略行插入后回读缺失：${normalized.slaKey}")
        } catch (ex: SQLException) {
            throw rethrowPolicyKeyConflict(normalized.slaKey, ex)
        }

    private fun actorKey(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY

    companion object {
        private val UNPROCESSABLE = ErrorCodes.VALIDATION_FAILED
    }
}

/** UQ 兜底收口双臂纯函数（服务层先查与插入间隙的并发同键 → 23505 映射 40993；其余原样穿透） */
internal fun rethrowPolicyKeyConflict(
    slaKey: String,
    original: SQLException,
): Exception =
    if (original.sqlState == UNIQUE_VIOLATION) {
        KortexException(SlaErrorCodes.SLA_POLICY_KEY_CONFLICT, "sla_key 已存在：$slaKey")
    } else {
        original
    }

private const val UNIQUE_VIOLATION = "23505"
