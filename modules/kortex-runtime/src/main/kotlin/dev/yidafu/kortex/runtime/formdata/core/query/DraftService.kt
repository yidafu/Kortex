package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes
import dev.yidafu.kortex.runtime.formdata.domain.repository.DraftSaveCommand
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderDraftRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderDraftRow
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.json.JsonElement
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 草稿写读面（工单工作台读面核心设计 §2-2-1 WB3 行——两步向导 30s 自动暂存载体；发起人本人可见性
 * 「deleted ∨ actor 不符同码 40491」防枚举；PUT version_no CAS 失配 40902；formKey 反查恢复 P2-08）。
 * wire draftId 为 string（kx_wo_draft.draft_id 业务列；id 内部代理键不外露）。
 */

/** 草稿保存命令（wire DraftSaveRequest 同构——POST 忽略 versionNo，PUT 必携） */
data class DraftUpsertCommand(
    val formKey: String,
    val schemaVersion: Int,
    val title: String?,
    val payload: JsonElement,
    val versionNo: Long?,
)

@Service
class DraftService(
    private val draftRepo: WorkOrderDraftRepository,
) {
    /** 创建本人草稿（30s 自动暂存脏态才落——本域不判脏态，调用侧裁决） */
    @Transactional(rollbackFor = [Exception::class])
    fun create(
        actor: String,
        cmd: DraftUpsertCommand,
    ): WorkOrderDraftRow {
        val draftId = newDraftId()
        draftRepo.insert(draftId, toSaveCommand(cmd), actor, OffsetDateTime.now())
        return requireVisible(draftId, actor)
    }

    /** PUT CAS 更新（versionNo 必携；失配 40902） */
    @Transactional(rollbackFor = [Exception::class])
    fun update(
        draftId: String,
        actor: String,
        cmd: DraftUpsertCommand,
    ): WorkOrderDraftRow {
        val expected =
            cmd.versionNo
                ?: throw KortexException(
                    ErrorCodes.VALIDATION_FAILED,
                    "versionNo 必携（PUT CAS）",
                    listOf(FieldIssue("versionNo", "必填")),
                )
        requireVisible(draftId, actor)
        val saved =
            if (draftRepo.casUpdate(draftId, expected, toSaveCommand(cmd), actor, OffsetDateTime.now())) {
                draftRepo.findByDraftId(draftId)
            } else {
                null
            }
        return saved ?: throw KortexException(ErrorCodes.VERSION_CONFLICT, "草稿版本失配（请刷新后重试）：$draftId")
    }

    /** 删除（逻辑删；仅本人——非本人同码 40491 防枚举） */
    @Transactional(rollbackFor = [Exception::class])
    fun delete(
        draftId: String,
        actor: String,
    ) {
        requireVisible(draftId, actor)
        draftRepo.softDelete(draftId, actor, OffsetDateTime.now())
    }

    /** 草稿读（40491 本人可见性——deleted ∨ actor 不符同码不区分） */
    @Transactional(readOnly = true)
    fun get(
        draftId: String,
        actor: String,
    ): WorkOrderDraftRow = requireVisible(draftId, actor)

    /** 清单（本人视角 + formKey 反查；分页钳制 page ≥ 1 / size 1..200） */
    @Transactional(readOnly = true)
    fun list(
        actor: String,
        formKey: String?,
        page: Int,
        size: Int,
    ): Pair<List<WorkOrderDraftRow>, Long> = draftRepo.pageByActor(actor, formKey, page.coerceAtLeast(1), size.coerceIn(1, 200))

    /** 本人可见性收口（deleted ∨ create_by 不符 → 同码 40491——不存在与越权不区分，防枚举） */
    private fun requireVisible(
        draftId: String,
        actor: String,
    ): WorkOrderDraftRow {
        val row = draftRepo.findByDraftId(draftId)
        if (row == null || row.deleted || row.createBy != actor) {
            throw KortexException(RuntimeErrorCodes.WO_DRAFT_NOT_FOUND, "草稿不存在：$draftId")
        }
        return row
    }

    private fun toSaveCommand(cmd: DraftUpsertCommand) = DraftSaveCommand(cmd.formKey, cmd.schemaVersion, cmd.title, cmd.payload)

    /** draftId 生成（UUID 无连字符 32 位 ≤64 列宽——wire string 载体） */
    private fun newDraftId(): String = UUID.randomUUID().toString().replace("-", "")
}
