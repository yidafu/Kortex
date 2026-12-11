package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.FormReleaseArtifact
import dev.yidafu.kortex.design.api.FormReleasePort
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.publish.PublishIssueValue
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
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
 * FormReleasePort 生产适配器（R15-4 ——kortex-design 供给、kortex-flow 联合发布单事务内
 * 直调；MANDATORY 语义 = 零自开事务零自提交，发布管线 REQUIRED 加入调用方事务，失败抛 42271 全群
 * 回滚）。
 *
 * 校验口径：发布校验链在发布事务内**两臂都跑**——脏稿判定只比 publishConfig 与字段指纹，块目录 /
 * 表组 / 节点绑定 / 节点分派的改动都不在其判据内（改这些时脏的是流程草稿，表单侧「干净」），
 * 复用臂不跑链 = 「校验后改稿」窗口整段放行。脏稿判定只决定要不要写新版本行，不决定要不要校验。
 * 脏稿臂的链在 publish() 内部跑（同一管线单源），复用臂显式走 validate() 只读面。
 * manifest 拷贝段（tableVersions/tableGroup/blocks）自本次锁定版本行快照读回——同事务行不消失，
 * 段形态 = FormSnapshot 序列化原文（tableGroup/blocks 为数组段，wire 投影归消费侧 mapper）。
 *
 * 独占定案点：两臂校验通过后在本事务内 CAS 锁表组 owner（[TableGroupOwnerLocker]）——已提交的他族
 * 占用由 #16 校验先拦（42271 携明细），并发抢先由 CAS 拦（42249 全群回滚）。表组生成器直插的绑定行
 * 不占锁、字段绑定写面的先占声明只是早期告警，**联合发布是独占的唯一权威落点**：绑定行可被删可被换，
 * 只认绑定期的话，两张从未落锁的表单可以双双发布到同一张物理表上。
 */

@Component
class FormReleasePortAdapter(
    private val publishService: FormPublishService,
    private val defRepo: FormDefRepository,
    private val versionRepo: FormVersionRepository,
    private val ownerLocker: TableGroupOwnerLocker,
) : FormReleasePort {
    /** 绑定声明读面（publishConfig.approvalKey 单值权威——发布后台账未落行时的校验锚；查无表单 = null）*/
    override fun boundProcessDefKey(formKey: String): String? = defRepo.findByKey(formKey)?.publishConfig?.approvalKey

    override fun publishForRelease(
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): FormReleaseArtifact {
        val def =
            defRepo.lockForDispatch(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        if (!publishService.hasDraftChanges(formKey)) {
            // 无脏稿 = 复用最新 form_version（组合快照口径）；v0 恒判脏稿（无前版可比对），
            // 复用臂可达时 currentVersion ≥ 1 成立——无需 <1 防御臂（引擎批死臂摘除同款）
            // 复用臂同事务重跑整条链（#16–#19 判据源在表单草稿判据之外——见头注）
            val (blocking, warns) = publishService.validate(formKey).partition { it.level != PublishIssueValue.LEVEL_WARN }
            if (blocking.isNotEmpty()) {
                throw KortexException(
                    FormErrorCodes.RELEASE_VALIDATION,
                    // 检查号进文案：复用臂拦下的到底是哪几闸，运维与前端都只读这一行就能定位（明细同在 issues）
                    "联合发布复用臂校验未通过（${blocking.size} 项 · 闸 ${blocking.joinToString("/") { it.checkId }}）：$formKey",
                    blocking.map { FieldIssue(it.checkId, it.message) },
                )
            }
            ownerLocker.lockOwners(formKey, actor, now)
            return artifactOf(def, def.currentVersion, reused = true, warnings = warns.map { it.message })
        }
        // 有脏稿 = 发布管线（校验链 #1–#20 内部重跑——防「校验后改稿」窗口；issues 携 42271 全群回滚）
        val result = publishService.publish(formKey)
        if (!result.published) {
            throw KortexException(
                FormErrorCodes.RELEASE_VALIDATION,
                "表单发布校验未通过（${result.issues.size} 项 · 闸 ${result.issues.joinToString("/") { it.checkId }}）：$formKey",
                result.issues.map { FieldIssue(it.checkId, it.message) },
            )
        }
        ownerLocker.lockOwners(formKey, actor, now)
        return artifactOf(
            def,
            // published=true 时 version 恒非空（写段已落版本行）——JDK 内在断言零 kover 合成分支
            // （FormPublishService L102 同款口径）
            Objects.requireNonNull<Int>(result.version),
            reused = false,
            warnings = result.issues.filter { it.level == PublishIssueValue.LEVEL_WARN }.map { it.message },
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
