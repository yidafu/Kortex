package dev.yidafu.kortex.sla.policy.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.policy.domain.repository.EscalationPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.table.EscalationPolicyRow
import java.sql.SQLException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 升级链资产服务（§1.2-5 资产面 / D27）：CRUD + 启停、乐观锁 CAS（0 行 40955）、键冲突 40954、
 * 档位校验 ≤20（42278，EscalationSpecCodec）；停用 = 链不装载（listEnabled 过滤，S4 扫描侧）。
 * 引用关系（策略绑定 / 表单组级声明）不落本表——引用随发布配置锁定；删除后引用退化为不执行升级链。
 */
@Service
class EscalationPolicyService(
    private val repository: EscalationPolicyRepository,
) {
    @Transactional(rollbackFor = [Exception::class])
    fun create(cmd: EscalationPolicyUpsertCommand): EscalationPolicyRow {
        val normalized = normalizedOf(cmd)
        if (repository.findByKey(normalized.escalationKey) != null) {
            throw KortexException(SlaErrorCodes.ESCALATION_POLICY_KEY_CONFLICT, "escalation_key 已存在：${normalized.escalationKey}")
        }
        return insertOf(normalized)
    }

    @Transactional(rollbackFor = [Exception::class])
    fun get(escalationKey: String): EscalationPolicyRow =
        repository.findByKey(escalationKey)
            ?: throw KortexException(SlaErrorCodes.ESCALATION_POLICY_NOT_FOUND, "升级链不存在：$escalationKey")

    @Transactional(rollbackFor = [Exception::class])
    fun listAll(): List<EscalationPolicyRow> = repository.findAll()

    @Transactional(rollbackFor = [Exception::class])
    fun update(
        pathEscalationKey: String,
        cmd: EscalationPolicyUpsertCommand,
    ): EscalationPolicyRow {
        if (cmd.escalationKey != pathEscalationKey) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "载荷 escalationKey 与路径不一致（escalation_key 创建后不可改）")
        }
        val expectedVersion =
            cmd.version
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "更新须携带乐观锁 version")
        val normalized = normalizedOf(cmd)
        val existing = get(normalized.escalationKey)
        val updated =
            repository.update(
                id = existing.id,
                expectedVersion = expectedVersion,
                name = normalized.name,
                enabled = normalized.enabled,
                tiers = normalized.tiers,
                minGapMinutes = normalized.minGapMinutes,
                repeatIntervalMinutes = normalized.repeatIntervalMinutes,
                description = normalized.description,
                actor = actorKey(),
            )
        return updated ?: throw KortexException(SlaErrorCodes.ESCALATION_POLICY_VERSION_CONFLICT, "升级链已被他人修改，请刷新重试")
    }

    @Transactional(rollbackFor = [Exception::class])
    fun delete(
        escalationKey: String,
        version: Long,
    ): EscalationPolicyRow {
        val existing = get(escalationKey)
        val deleted = repository.delete(existing.id, version)
        if (deleted == 0) {
            throw KortexException(SlaErrorCodes.ESCALATION_POLICY_VERSION_CONFLICT, "升级链已被他人修改，删除未生效")
        }
        return existing
    }

    private fun normalizedOf(cmd: EscalationPolicyUpsertCommand): EscalationPolicyUpsertCommand {
        if (!KEY_REGEX.matches(cmd.escalationKey)) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "escalation_key 格式非法：${cmd.escalationKey}")
        }
        if (cmd.name.isBlank()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "升级链显示名不可为空")
        }
        EscalationSpecCodec.validate(cmd.tiers)
        return cmd
    }

    private fun insertOf(normalized: EscalationPolicyUpsertCommand): EscalationPolicyRow =
        try {
            repository.insert(
                escalationKey = normalized.escalationKey,
                name = normalized.name,
                enabled = normalized.enabled,
                tiers = normalized.tiers,
                minGapMinutes = normalized.minGapMinutes,
                repeatIntervalMinutes = normalized.repeatIntervalMinutes,
                description = normalized.description,
                actor = actorKey(),
            )
            repository.findByKey(normalized.escalationKey)
                ?: error("升级链行插入后回读缺失：${normalized.escalationKey}")
        } catch (ex: SQLException) {
            throw rethrowEscalationKeyConflict(normalized.escalationKey, ex)
        }

    private fun actorKey(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY

    companion object {
        private val KEY_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    }
}

/** UQ 兜底收口双臂纯函数（并发同键二建 → 23505 映射 40954；其余原样穿透） */
internal fun rethrowEscalationKeyConflict(
    escalationKey: String,
    original: SQLException,
): Exception =
    if (original.sqlState == UNIQUE_VIOLATION) {
        KortexException(SlaErrorCodes.ESCALATION_POLICY_KEY_CONFLICT, "escalation_key 已存在：$escalationKey")
    } else {
        original
    }

private const val UNIQUE_VIOLATION = "23505"
