package dev.yidafu.kortex.message.delivery.web

import dev.yidafu.kortex.message.api.model.DeadLetterPage
import dev.yidafu.kortex.message.api.rest.MessageDeadLettersApi
import dev.yidafu.kortex.message.delivery.core.DeadLetterService
import dev.yidafu.kortex.message.delivery.domain.table.HandleStatus
import dev.yidafu.kortex.message.delivery.web.mapper.toKxInstant
import dev.yidafu.kortex.message.delivery.web.mapper.toWireDeadLetterPage
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 死信管理端点（消息通知域核心设计 §2.6.1 #18-21——resend 前置 DEAD ∧ UNHANDLED 40973 收口
 * 服务层；导出 text/csv 非信封直下载（UTF-8 BOM Excel 兼容 + 上限 10000 行如实截断），
 * Content-Disposition attachment 承载前端下载语义）。
 */
@RestController
class DeadLetterController(
    private val service: DeadLetterService,
) : MessageDeadLettersApi {
    override fun listDeadLetters(
        page: Int,
        size: Int,
        handleStatus: String?,
    ): ResponseEntity<DeadLetterPage> =
        ResponseEntity.ok(
            service
                .page(handleStatusOrNull(handleStatus), page, size)
                .toWireDeadLetterPage(page),
        )

    override fun exportDeadLetters(handleStatus: String?): ResponseEntity<String> {
        val rows = service.exportRows(handleStatusOrNull(handleStatus))
        val csv =
            buildString {
                append('\uFEFF')
                append(
                    "id,messageId,uniqueId,eventId,businessKey,ruleKey,channelKey,recipientId,title,failReason,retryCount,deadAt,handleStatus,handledBy,handleTime,createTime",
                )
                append('\n')
                rows.forEach { row ->
                    append(
                        listOf(
                            row.id.toString(),
                            row.messageId.toString(),
                            row.uniqueId,
                            row.eventId,
                            row.businessKey.orEmpty(),
                            row.ruleKey,
                            row.channelKey,
                            row.recipientId,
                            row.title,
                            row.failReason,
                            row.retryCount.toString(),
                            row.deadAt.toKxInstant().toString(),
                            row.handleStatus,
                            row.handledBy.orEmpty(),
                            row.handleTime
                                ?.toKxInstant()
                                ?.toString()
                                .orEmpty(),
                            row.createTime.toKxInstant().toString(),
                        ).joinToString(",") { csvEscape(it) },
                    )
                    append('\n')
                }
            }
        return ResponseEntity
            .ok()
            .contentType(MediaType("text", "csv", Charsets.UTF_8))
            .header("Content-Disposition", "attachment; filename=dead-letters.csv")
            .body(csv)
    }

    override fun resendDeadLetter(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<Long> = ResponseEntity.ok(service.resend(id))

    override fun discardDeadLetter(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<Boolean> {
        service.discard(id)
        return ResponseEntity.ok(true)
    }

    // ------------------------------------------------------------------ internals

    private fun handleStatusOrNull(wire: String?): HandleStatus? = wire?.let { HandleStatus.fromWire(it) }

    private companion object {
        /** CSV 转义触发字符集（逗号/引号/换行——RFC 4180 双引号包裹口径） */
        private const val CSV_SPECIAL = ",\"\n\r"
    }

    /** CSV 单字段转义（含逗号/引号/换行字段双引号包裹 + 引号翻倍——Excel 兼容口径） */
    private fun csvEscape(field: String): String =
        if (field.any { it in CSV_SPECIAL }) {
            "\"${field.replace("\"", "\"\"")}\""
        } else {
            field
        }
}
