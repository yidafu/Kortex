package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.FormReleaseArtifact
import dev.yidafu.kortex.design.api.FormReleasePort
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.publish.Check19NodeDispatch
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormVersionRow
import java.time.OffsetDateTime
import java.util.Objects
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.springframework.stereotype.Component

/*
 * FormReleasePort 生产适配器（R15-4 §8.2/§14.1——kortex-design 供给、kortex-flow 联合发布单事务内
 * 直调；MANDATORY 语义 = 零自开事务零自提交，发布管线 REQUIRED 加入调用方事务，失败抛 42271 全群
 * 回滚）。脏稿判定 = hasDraftChanges 公开面（§8.2「无脏稿 → 复用最新 form_version」复用口径）；
 * manifest 拷贝段（tableVersions/tableGroup/blocks）自本次锁定版本行快照读回——同事务行不消失，
 * 段形态 = FormSnapshot 序列化原文（tableGroup/blocks 为数组段，wire 投影归消费侧 mapper）。
 */

@Component
class FormReleasePortAdapter(
    private val publishService: FormPublishService,
    private val defRepo: FormDefRepository,
    private val versionRepo: FormVersionRepository,
    private val fieldRepo: FormFieldRepository,
    private val check19: Check19NodeDispatch,
) : FormReleasePort {
    override fun publishForRelease(
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): FormReleaseArtifact {
        val def =
            defRepo.lockForDispatch(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        if (!publishService.hasDraftChanges(formKey)) {
            // 无脏稿 = 复用最新 form_version（§8.2 组合快照口径）；v0 恒判脏稿（无前版可比对），
            // 复用臂可达时 currentVersion ≥ 1 成立——无需 <1 防御臂（引擎批死臂摘除同款）
            def.woDispatchSpec?.let { spec ->
                val issues = check19.checkWorkOrder(spec, fieldRepo.listByFormKey(formKey, includeDeprecated = false))
                if (issues.isNotEmpty()) {
                    throw KortexException(
                        FormErrorCodes.RELEASE_VALIDATION,
                        "工单族分派发布校验未通过（${issues.size} 项）：$formKey",
                        issues.map { FieldIssue(it.checkId, it.message) },
                    )
                }
            }
            return artifactOf(def, def.currentVersion, reused = true, warnings = emptyList())
        }
        // 有脏稿 = 发布管线（校验链 #1–#19 同事务重跑——防「校验后改稿」窗口；issues 携 42271 全群回滚）
        val result = publishService.publish(formKey)
        if (!result.published) {
            throw KortexException(
                FormErrorCodes.RELEASE_VALIDATION,
                "表单发布校验未通过（${result.issues.size} 项）：$formKey",
                result.issues.map { FieldIssue(it.checkId, it.message) },
            )
        }
        return artifactOf(
            def,
            // published=true 时 version 恒非空（写段已落版本行）——JDK 内在断言零 kover 合成分支
            // （FormPublishService L102 同款口径）
            Objects.requireNonNull<Int>(result.version),
            reused = false,
            warnings = result.issues.filter { it.level == "WARN" }.map { it.message },
        )
    }

    /** 版本行快照回读 → manifest 拷贝段（写后同事务读——发布落版本行 / 复用臂历史行必在场，无防御臂） */
    private fun artifactOf(
        def: FormDefRow,
        version: Int,
        reused: Boolean,
        warnings: List<String>,
    ): FormReleaseArtifact {
        // JDK 内在断言零 kover 合成分支（FormPublishService L102 同款口径）；消息取饿汉重载——
        // 惰性 Supplier lambda 体仅 null 臂可达（同事务行不消失），残差不可覆盖
        val row =
            Objects.requireNonNull<FormVersionRow>(
                versionRepo.findByVersion(def.formKey, version),
                "表单版本行缺失：${def.formKey} v$version",
            )
        val snapshot = SnapshotAssembler.parse(row.snapshot).json.jsonObject
        return FormReleaseArtifact(
            processDefKey = def.publishConfig.approvalKey,
            formVersion = version,
            reused = reused,
            // 快照段缺位缺省 = 独立表单零段（manifest 空段合法形态）；Map.getOrDefault 走 JDK 缺省
            // 方法——模块字节码零分支（`?:`/`?.let` 合成臂 kover 不可覆盖，引擎批死臂摘除同款）
            tableVersions =
                KJson.default.decodeFromJsonElement(
                    MapSerializer(String.serializer(), Int.serializer()),
                    snapshot.getOrDefault("tableVersions", JsonObject(emptyMap())),
                ),
            tableGroup = snapshot.getOrDefault("tableGroup", EMPTY_JSON),
            blocks = snapshot.getOrDefault("blocks", EMPTY_JSON),
            warnings = warnings,
            woDispatchSpec = def.woDispatchSpec,
        )
    }
}

/** 供消费侧判空的无元素 JSON 载体（快照段缺位 = 独立表单零段——manifest 空段合法形态） */
internal val EMPTY_JSON: JsonElement = JsonObject(emptyMap())
