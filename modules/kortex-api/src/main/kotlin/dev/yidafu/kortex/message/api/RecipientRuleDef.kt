package dev.yidafu.kortex.message.api

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/*
 * 接收人规则密封族（消息通知域核心设计 §2.5.9 RecipientRuleDef 契约——spec: message.yaml
 * RecipientRule oneOf + discriminator=type；形态同 dispatch.api.ConditionNode / design.api.SchemaPlanChange：
 * spec 供前端类型生成与文档，后端单一密封类贯穿 wire → 领域 → jsonb 边界）。
 *
 * 六类口径（§1.2-4）↔ 七分支：task_assignee / task_candidates 归并「当前任务处理人与候选集」一类。
 *
 * 完整性校验口径（偏离注记）：原仓「构造期 fail-fast = 42220」在 K2 拆两道面——语义完整性
 * （FIXED_USERS 缺 users / DISPATCH_RESULT 缺 roleKey / ORG_ROLE 缺 orgKey·roleKey / EXPRESSION
 * 缺 script）由 RuleService 校验面收口 42220（wire 反序列化先于服务层，构造期 require 会把
 * 该错误前移成 40001「请求体不可读」，与 spec 语义错位）；jsonb 载体结构坏行（非 API 写入的
 * SQL 漂移）由载体解码失败承载——匹配缓存坏行容错装载跳行 + WARN（§2.5.1）。
 */

@OptIn(ExperimentalSerializationApi::class)
@JsonClassDiscriminator("type")
@Serializable
sealed interface RecipientRuleDef {
    /** 判别键（wire type；亦即 jsonb 载体的 discriminator） */
    val type: String

    /** 发起人（payload.initiator，空落 actor 快照兜底） */
    @Serializable
    @SerialName("initiator")
    data object Initiator : RecipientRuleDef {
        override val type: String get() = "initiator"
    }

    /** 固定人员键集（users 非空必携——语义校验 42220 在 RuleService） */
    @Serializable
    @SerialName("fixed_users")
    data class FixedUsers(
        val users: List<String> = emptyList(),
    ) : RecipientRuleDef {
        override val type: String get() = "fixed_users"
    }

    /** 当前任务处理人（payload.assignee——任务面批载荷） */
    @Serializable
    @SerialName("task_assignee")
    data object TaskAssignee : RecipientRuleDef {
        override val type: String get() = "task_assignee"
    }

    /** 当前任务候选集（payload.candidates CSV 展开；group: 前缀候选组键跳过） */
    @Serializable
    @SerialName("task_candidates")
    data object TaskCandidates : RecipientRuleDef {
        override val type: String get() = "task_candidates"
    }

    /** 分派结果角色（取数三序 dispatch.<roleKey> → targets → resolvedApprovers） */
    @Serializable
    @SerialName("dispatch_result")
    data class DispatchResult(
        val roleKey: String = "",
    ) : RecipientRuleDef {
        override val type: String get() = "dispatch_result"
    }

    /** 组织+角色（OrgQueryApi.listSubtree 成员 ∩ PersonProfileApi.listByRoleKey 交集） */
    @Serializable
    @SerialName("org_role")
    data class OrgRole(
        val orgKey: String = "",
        val roleKey: String = "",
    ) : RecipientRuleDef {
        override val type: String get() = "org_role"
    }

    /** 表达式圈人（QuickJS function evaluate(ctx) 返回人员键数组或 CSV 串） */
    @Serializable
    @SerialName("expression")
    data class Expression(
        val script: String = "",
    ) : RecipientRuleDef {
        override val type: String get() = "expression"
    }
}
