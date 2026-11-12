package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormVersionRow
import kotlinx.serialization.json.JsonElement
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 版本读面（表单域 §2.7.2 FormVersionQueryService 读面子集；diff/结构投影随 C1，缓存随 C 批）：
 * publishedBy/publishedAt = 版本行 create_by/create_time 投影（原仓同款）。
 */

@Service
class FormVersionQueryService(
    private val defRepo: FormDefRepository,
    private val versionRepo: FormVersionRepository,
) {
    data class VersionSummary(
        val version: Int,
        val publishedBy: String,
        val publishedAt: java.time.OffsetDateTime,
        val fieldCount: Int?,
    )

    @Transactional(readOnly = true)
    fun listVersions(formKey: String): List<VersionSummary> {
        defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        return versionRepo.listByFormKey(formKey).map(::summaryOf)
    }

    /** 快照 JSON（= SnapshotPayload.json——schema 交换形态；A2 直读不缓存，§2.7.4⑦ 随 C 批） */
    @Transactional(readOnly = true)
    fun getVersionSnapshot(
        formKey: String,
        version: String,
    ): JsonElement {
        defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        val versionNo = version.toIntOrNull() ?: throw KortexException(FormErrorCodes.FORM_VERSION_NOT_FOUND, "表单版本不存在：$formKey#$version")
        return requireVersionRow(formKey, versionNo).let { row -> SnapshotAssembler.parse(row.snapshot).json }
    }

    internal fun requireVersionRow(
        formKey: String,
        version: Int,
    ): FormVersionRow =
        versionRepo.findByVersion(formKey, version)
            ?: throw KortexException(FormErrorCodes.FORM_VERSION_NOT_FOUND, "表单版本不存在：$formKey#$version")

    private fun summaryOf(row: FormVersionRow): VersionSummary =
        VersionSummary(
            version = row.version,
            publishedBy = row.createBy,
            publishedAt = row.createTime,
            fieldCount =
                runCatching { SnapshotAssembler.fieldsOf(SnapshotAssembler.parse(row.snapshot)).size }.getOrNull(),
        )
}
