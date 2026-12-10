package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.state.FormEvent
import dev.yidafu.kortex.design.modeling.form.core.state.FormStateMachine
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 布局服务（表单域：读 readOnly / 写事务 + 节点数上限 + DISABLED 拒）：
 * 一表单一行草稿现态（uk form_key）；空载体回空对象（原仓 layoutObjectOf 口径）。
 * 节点数上限 = 防滥用护栏（K2 设计要求校验；原仓无显式值，取宽裕上界 2000）。
 * 块目录形态守卫（R13，C7 P6.3）：layoutTree 含 blocks 键时按 LayoutBlocks.shapeIssues 聚检
 * （对象数组 / blockKey·title 非空 / sortNo 整数可缺省 / 去重 / ≤32）——草稿拦一次，发布 Check13 兜底存量。
 */

@Service
class FormLayoutService(
    private val defRepo: FormDefRepository,
    private val layoutRepo: FormLayoutRepository,
    private val audit: AuditRecorder,
) {
    private val maxNodes = 2000

    @Transactional(readOnly = true)
    fun getLayout(formKey: String): JsonElement {
        defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        return layoutRepo.findByKey(formKey)?.layoutTree ?: JsonObject(emptyMap())
    }

    @Transactional
    fun saveLayout(
        formKey: String,
        layoutTree: JsonElement,
    ) {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.EDIT_DRAFT)
        validateLayout(layoutTree)
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        requireCas(
            defRepo.casDraftWrite(def.id, def.versionNo, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试（version=${def.versionNo}）",
        )
        applyLayout(formKey, layoutTree, actor, now)
    }

    /** 布局形态/节点数校验（草稿单事务保存复用；不写行、不推版本） */
    internal fun validateLayout(layoutTree: JsonElement) {
        val shapeIssues = LayoutBlocks.shapeIssues(layoutTree)
        if (shapeIssues.isNotEmpty()) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "布局块目录校验未通过（${shapeIssues.size} 项）",
                shapeIssues,
            )
        }
        val nodeCount = countNodes(layoutTree)
        if (nodeCount > maxNodes) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "布局节点数超上限（$nodeCount > $maxNodes）",
                listOf(FieldIssue("layout", "布局节点数超上限 $maxNodes")),
            )
        }
    }

    /** 布局行写入段（草稿单事务保存复用；调用方已持有事务与主锁）：update → 0 行则 insert + 审计 */
    internal fun applyLayout(
        formKey: String,
        layoutTree: JsonElement,
        actor: String,
        now: OffsetDateTime,
    ) {
        if (layoutRepo.update(formKey, layoutTree, actor, now) == 0) {
            layoutRepo.insert(formKey, layoutTree, actor, now)
        }
        audit.record(
            AuditEntry(
                "FORM_LAYOUT_UPDATE",
                formKey,
                actor,
                buildJsonObject { put("nodeCount", countNodes(layoutTree)) },
            ),
        )
    }
}

/** 布局树节点总数（对象/数组递归展开，标量计 1——不依赖布局 schema 形态的复杂度摘要；单测直调） */
internal fun countNodes(element: JsonElement): Int =
    when (element) {
        is JsonObject -> 1 + element.values.sumOf { countNodes(it) }
        is JsonArray -> 1 + element.sumOf { countNodes(it) }
        is JsonPrimitive -> 1
    }
